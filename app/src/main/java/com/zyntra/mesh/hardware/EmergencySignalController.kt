package com.zyntra.mesh.hardware

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * Hardware emergency signaling:
 * - Flashlight SOS Morse Code (... --- ...) via CameraManager.setTorchMode
 * - High-visibility sweeping Rescue Siren synthesized in real time via AudioTrack
 */
class EmergencySignalController(
    context: Context,
    private val scope: CoroutineScope
) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val torchCameraId: String? = runCatching {
        cameraManager?.cameraIdList?.firstOrNull { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val backFacing = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            hasFlash && backFacing
        } ?: cameraManager?.cameraIdList?.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }.getOrNull()

    private val _isFlashlightSosActive = MutableStateFlow(false)
    val isFlashlightSosActive: StateFlow<Boolean> = _isFlashlightSosActive.asStateFlow()

    private val _isSirenActive = MutableStateFlow(false)
    val isSirenActive: StateFlow<Boolean> = _isSirenActive.asStateFlow()

    private var morseJob: Job? = null
    private var sirenJob: Job? = null

    fun toggleFlashlightSos(): Boolean {
        if (_isFlashlightSosActive.value) {
            stopFlashlightSos()
            return false
        }
        startFlashlightSos()
        return _isFlashlightSosActive.value
    }

    fun startFlashlightSos() {
        val camId = torchCameraId ?: return
        morseJob?.cancel()
        _isFlashlightSosActive.value = true
        val unitMs = 180L
        // SOS pattern: ... --- ...
        val pattern = listOf(
            // S: 3 dots
            true to unitMs, false to unitMs,
            true to unitMs, false to unitMs,
            true to unitMs, false to (unitMs * 3),
            // O: 3 dashes
            true to (unitMs * 3), false to unitMs,
            true to (unitMs * 3), false to unitMs,
            true to (unitMs * 3), false to (unitMs * 3),
            // S: 3 dots
            true to unitMs, false to unitMs,
            true to unitMs, false to unitMs,
            true to unitMs, false to (unitMs * 7)
        )

        morseJob = scope.launch(Dispatchers.Default) {
            try {
                while (isActive) {
                    for ((on, duration) in pattern) {
                        if (!isActive) break
                        runCatching { cameraManager?.setTorchMode(camId, on) }
                        delay(duration)
                    }
                }
            } finally {
                runCatching { cameraManager?.setTorchMode(camId, false) }
                _isFlashlightSosActive.value = false
            }
        }
    }

    fun stopFlashlightSos() {
        morseJob?.cancel()
        morseJob = null
        torchCameraId?.let { runCatching { cameraManager?.setTorchMode(it, false) } }
        _isFlashlightSosActive.value = false
    }

    fun toggleSiren(): Boolean {
        if (_isSirenActive.value) {
            stopSiren()
            return false
        }
        startSiren()
        return _isSirenActive.value
    }

    fun startSiren() {
        sirenJob?.cancel()
        _isSirenActive.value = true
        sirenJob = scope.launch(Dispatchers.Default) {
            val sampleRate = 22_050
            val chunkSamples = sampleRate / 10 // 100ms chunks
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(chunkSamples * 2)

            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(minBuf)
                    .build()
            }.getOrNull()

            if (track == null) {
                _isSirenActive.value = false
                return@launch
            }

            try {
                track.play()
                val buffer = ShortArray(chunkSamples)
                var phase = 0.0
                var sweepPos = 0.0
                while (isActive) {
                    for (i in buffer.indices) {
                        // Sweeping rescue siren between 820 Hz and 1680 Hz
                        val sweep = 0.5 * (1.0 + sin(2.0 * PI * 0.9 * sweepPos))
                        val freq = 820.0 + sweep * 860.0
                        phase += 2.0 * PI * freq / sampleRate
                        if (phase > 2.0 * PI) phase -= 2.0 * PI
                        buffer[i] = (sin(phase) * Short.MAX_VALUE * 0.85).toInt().toShort()
                        sweepPos += 1.0 / sampleRate
                    }
                    track.write(buffer, 0, buffer.size)
                }
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
                _isSirenActive.value = false
            }
        }
    }

    fun stopSiren() {
        sirenJob?.cancel()
        sirenJob = null
        _isSirenActive.value = false
    }

    fun stopAll() {
        stopFlashlightSos()
        stopSiren()
    }
}
