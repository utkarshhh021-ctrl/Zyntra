package com.zyntra.mesh.hardware

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import com.zyntra.mesh.protocol.MeshConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

data class RecordedAudioResult(
    val file: File,
    val durationMs: Long,
    val sizeBytes: Int
)

/**
 * Handles ultra-compact offline media encoding for BLE chunk streaming:
 * - Opus voice recording at 8 kbps (~25-30 KB per 30s) on Android 10+, with AAC fallback on Android 8-9
 * - WebP image compression capped at max 720px, quality 55, <= 1 MiB
 */
class MediaCodecHelper(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordingStartMs: Long = 0L

    private var player: MediaPlayer? = null
    private val _playingPath = MutableStateFlow<String?>(null)
    val playingPath: StateFlow<String?> = _playingPath.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    fun startVoiceRecording(mediaDir: File): Boolean {
        if (_isRecording.value) return false
        val isOpusSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val ext = if (isOpusSupported) "ogg" else "m4a"
        val outFile = File(mediaDir, "voice_${System.currentTimeMillis()}.$ext")

        return runCatching {
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (isOpusSupported) {
                rec.setOutputFormat(MediaRecorder.OutputFormat.OGG)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                rec.setAudioSamplingRate(16_000)
                rec.setAudioEncodingBitRate(8_000) // 6-8 kbps Opus (~25-30 KB per 30s)
            } else {
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioSamplingRate(16_000)
                rec.setAudioEncodingBitRate(12_000)
            }
            rec.setAudioChannels(1)
            rec.setMaxDuration(45_000)
            rec.setOutputFile(outFile.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec
            recordingFile = outFile
            recordingStartMs = System.currentTimeMillis()
            _isRecording.value = true
            true
        }.getOrElse {
            cleanupRecorder()
            outFile.delete()
            false
        }
    }

    fun stopVoiceRecording(): RecordedAudioResult? {
        if (!_isRecording.value) return null
        val file = recordingFile
        val duration = (System.currentTimeMillis() - recordingStartMs).coerceAtLeast(300L)
        return try {
            recorder?.stop()
            cleanupRecorder()
            if (file != null && file.exists() && file.length() > 0L) {
                RecordedAudioResult(file = file, durationMs = duration, sizeBytes = file.length().toInt())
            } else {
                file?.delete()
                null
            }
        } catch (_: Exception) {
            cleanupRecorder()
            file?.delete()
            null
        }
    }

    fun cancelVoiceRecording() {
        runCatching { recorder?.stop() }
        cleanupRecorder()
        recordingFile?.delete()
        recordingFile = null
    }

    private fun cleanupRecorder() {
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        recorder = null
        _isRecording.value = false
    }

    fun toggleVoicePlayback(filePath: String) {
        if (_playingPath.value == filePath) {
            stopPlayback()
            return
        }
        stopPlayback()
        val file = File(filePath)
        if (!file.exists()) return
        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stopPlayback() }
                prepare()
                start()
            }
            player = mp
            _playingPath.value = filePath
        }.onFailure {
            stopPlayback()
        }
    }

    fun stopPlayback() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        _playingPath.value = null
    }

    /**
     * Compresses an Android Photo Picker image URI into WebP (max 720px, quality 55, <= 1 MiB).
     */
    fun compressImageToWebP(uri: Uri, mediaDir: File): File? {
        return runCatching {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            var sampleSize = 1
            while (max(srcW / sampleSize, srcH / sampleSize) > 1440) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

            val maxDim = max(decoded.width, decoded.height)
            val scaled = if (maxDim > 720) {
                val scale = 720f / maxDim.toFloat()
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true
                ).also { if (it != decoded) decoded.recycle() }
            } else {
                decoded
            }

            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }

            var quality = 55
            val baos = ByteArrayOutputStream()
            scaled.compress(format, quality, baos)
            while (baos.size() > MeshConstants.MAX_IMAGE_BYTES && quality > 20) {
                quality -= 10
                baos.reset()
                scaled.compress(format, quality, baos)
            }
            scaled.recycle()

            val outFile = File(mediaDir, "img_${System.currentTimeMillis()}.webp")
            FileOutputStream(outFile).use { fos -> fos.write(baos.toByteArray()) }
            outFile
        }.getOrNull()
    }
}
