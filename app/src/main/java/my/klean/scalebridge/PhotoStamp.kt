package my.klean.scalebridge

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Draws the evidence strip under a bag photo: time, centre, collector, weight and material,
 * plus ONE verification QR pointing at the bag's public check page.
 * The original photo is never changed; this makes a second, stamped copy.
 *
 * stamp JSON (from the kiosk): centreCode, centreName, collectorId, weightKg, material,
 * bagRef, verifyUrl. Missing fields are simply left out.
 */
object PhotoStamp {

    fun stamp(original: ByteArray, s: JSONObject, takenAt: Date): ByteArray {
        val src = BitmapFactory.decodeByteArray(original, 0, original.size)
            ?: throw IllegalArgumentException("photo could not be read")
        val w = src.width
        val band = (w * 0.20f).toInt().coerceAtLeast(160)       // strip height
        val out = Bitmap.createBitmap(w, src.height + band, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(src, 0f, 0f, null)
        src.recycle()

        val top = src.height.toFloat()
        val bg = Paint().apply { color = Color.parseColor("#066839") }
        c.drawRect(0f, top, w.toFloat(), top + band, bg)

        // QR on the right, on a white square
        val pad = band * 0.08f
        val qrSize = (band - 2 * pad).toInt()
        val url = s.optString("verifyUrl", "")
        if (url.isNotEmpty()) {
            val qr = qrBitmap(url, qrSize)
            val qx = w - pad - qrSize
            c.drawRect(qx - pad / 3, top + pad - pad / 3, qx + qrSize + pad / 3, top + pad + qrSize + pad / 3,
                Paint().apply { color = Color.WHITE })
            c.drawBitmap(qr, qx, top + pad, null)
            qr.recycle()
        }

        // Text on the left
        val textRight = if (url.isNotEmpty()) w - 2 * pad - qrSize else w - pad
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textSize = band * 0.19f
        }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E3F1E8"); typeface = Typeface.DEFAULT; textSize = band * 0.13f
        }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'GMT'XXX", Locale.US).format(takenAt)
        val weight = s.optString("weightKg", "").let { if (it.isNotEmpty()) "$it kg" else "" }
        val line1 = listOf(weight, s.optString("material", "")).filter { it.isNotEmpty() }.joinToString(" · ")
        val line2 = time
        val line3 = listOf(
            listOf(s.optString("centreCode", ""), s.optString("centreName", "")).filter { it.isNotEmpty() }.joinToString(" "),
            s.optString("collectorId", "")
        ).filter { it.isNotEmpty() }.joinToString(" · ")
        val line4 = listOf(
            s.optString("bagRef", "").let { if (it.isNotEmpty()) "Ref $it" else "" },
            "Wira Kitar by Klean"
        ).filter { it.isNotEmpty() }.joinToString(" · ")

        val maxW = textRight - pad * 1.5f
        var y = top + pad + big.textSize
        c.drawText(fit(line1, big, maxW), pad * 1.5f, y, big)
        y += small.textSize * 1.45f
        c.drawText(fit(line2, small, maxW), pad * 1.5f, y, small)
        y += small.textSize * 1.35f
        c.drawText(fit(line3, small, maxW), pad * 1.5f, y, small)
        y += small.textSize * 1.35f
        c.drawText(fit(line4, small, maxW), pad * 1.5f, y, small)

        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 88, bos)
        out.recycle()
        return bos.toByteArray()
    }

    private fun fit(t: String, p: Paint, maxW: Float): String {
        if (p.measureText(t) <= maxW) return t
        var s = t
        while (s.length > 1 && p.measureText("$s…") > maxW) s = s.dropLast(1)
        return "$s…"
    }

    private fun qrBitmap(text: String, size: Int): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}
