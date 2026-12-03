package com.evenly.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.BarcodeFormat
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.UUID

/** QR payload handling is intentionally independent of the user's session or the network. */
object InviteQr {
    const val host = "evenly-expenses.onrender.com"
    const val scanRequest = 6101
    const val resultCode = "com.evenly.app.INVITE_CODE"
    const val resultPaste = "com.evenly.app.INVITE_PASTE"
    const val directory = "private-invite-qr"
    private val uuid = Regex("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}")
    private val filePattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}\\.png")

    fun parse(raw: String, linkOnly: Boolean = false): String? =
        parsePayload(raw, linkOnly, legacy = true)

    /** External app links may target only the dedicated, verified invitation route. */
    fun parseAppLink(raw: String): String? = parsePayload(raw, linkOnly = true, legacy = false)

    private fun parsePayload(raw: String, linkOnly: Boolean, legacy: Boolean): String? {
        if (raw.length > 320) return null
        val value = if (legacy) raw.trim() else raw
        if (!linkOnly && uuid.matches(value)) return value.lowercase(Locale.ROOT)
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        // Do not open arbitrary QR URLs. Reject extra parameters, encoded paths, credentials,
        // fragments, nonstandard ports and host suffixes instead of normalizing them.
        if (uri.scheme != "https" || uri.rawAuthority != host || uri.rawUserInfo != null ||
            uri.port != -1 || uri.rawFragment != null) return null
        val path = uri.rawPath
        if (path != "/join" && path != "/join/" && !(legacy && (path == "" || path == "/"))) return null
        val query = uri.rawQuery ?: return null
        if (!query.startsWith("join=")) return null
        return query.removePrefix("join=").takeIf(uuid::matches)?.lowercase(Locale.ROOT)
    }

    fun link(code: String): String = "https://$host/join/?join=" +
        requireNotNull(code.takeIf(uuid::matches)?.lowercase(Locale.ROOT))

    internal fun encode(code: String, width: Int): com.google.zxing.common.BitMatrix =
        QRCodeWriter().encode(
            link(code), BarcodeFormat.QR_CODE, width, width,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4)
        )

    fun bitmap(code: String, width: Int = 720): Bitmap {
        val matrix = encode(code, width)
        val pixels = IntArray(width * width)
        for (y in 0 until width) for (x in 0 until width) {
            pixels[y * width + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, width, width, Bitmap.Config.ARGB_8888)
    }

    /** Reads luminance only; no camera frame is uploaded or persisted. */
    fun decode(luma: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || width.toLong() * height != luma.size.toLong()) return null
        val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        return runCatching {
            QRCodeReader().decode(
                BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true)
            ).text
        }.getOrNull()
    }

    internal fun fileNameAllowed(value: String): Boolean = filePattern.matches(value)

    fun openShareImage(context: Context, code: String, picture: Bitmap) {
        val dir = File(context.cacheDir, directory)
        if (!dir.exists()) check(dir.mkdirs()) { "Couldn't prepare the invite image." }
        val now = System.currentTimeMillis()
        dir.listFiles()?.filter { fileNameAllowed(it.name) && now - it.lastModified() > 86_400_000L }?.forEach(File::delete)
        val file = File(dir, UUID.randomUUID().toString() + ".png")
        file.outputStream().use {
            check(picture.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Couldn't save the invite image." }
        }
        val uri = Uri.Builder().scheme("content").authority(context.packageName + ".inviteqr")
            .appendPath(file.name).build()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, link(code))
            clipData = ClipData.newRawUri("Evenly group invite", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share Evenly invite QR"))
    }
}
