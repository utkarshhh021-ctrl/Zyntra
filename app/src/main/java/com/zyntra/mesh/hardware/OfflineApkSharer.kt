package com.zyntra.mesh.hardware

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File

/**
 * Shares the installed Zyntra APK completely offline via FileProvider so nearby survivors
 * can receive the app over Bluetooth/Nearby Share with zero internet access.
 */
object OfflineApkSharer {

    fun shareInstalledApk(context: Context): Boolean {
        return runCatching {
            val sourceApk = File(context.applicationInfo.sourceDir)
            if (!sourceApk.exists()) return false
            val shareDir = File(context.cacheDir, "shared_apk").apply { mkdirs() }
            val outApk = File(shareDir, "Zyntra-Offline.apk")
            sourceApk.copyTo(outApk, overwrite = true)

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outApk
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Zyntra Offline BLE Mesh APK")
                putExtra(Intent.EXTRA_TEXT, "Install Zyntra for offline Bluetooth Low Energy mesh communication and emergency rescue.")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Share Zyntra APK Offline").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            true
        }.getOrDefault(false)
    }
}

/**
 * Generates crisp offline QR code bitmaps for Identity Verification Cards using ZXing Core.
 */
object QrCodeGenerator {

    fun generateQrBitmap(content: String, sizePx: Int = 512): ImageBitmap? {
        return runCatching {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            for (y in 0 until sizePx) {
                for (x in 0 until sizePx) {
                    bmp.setPixel(x, y, if (matrix[x, y]) Color.parseColor("#0B0F17") else Color.WHITE)
                }
            }
            bmp.asImageBitmap()
        }.getOrNull()
    }
}
