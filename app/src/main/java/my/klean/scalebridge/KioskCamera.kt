package my.klean.scalebridge

import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** What the kiosk page needs from a camera, whichever camera it is (USB overhead or the tablet's rear camera). */
interface KioskCamera {
    val connected: Boolean
    fun statusJson(): JSONObject
    fun showPreview(x: Double, y: Double, w: Double, h: Double)
    fun hidePreview()
    fun capture(requestId: String, stamp: JSONObject? = null)
}

/** Builds the 'klean-camera-photo' result the dashboard expects, the same for every camera. */
object CameraResult {

    fun photo(requestId: String, bytes: ByteArray, takenDate: Date, cameraName: String, stamp: JSONObject?): JSONObject {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val result = JSONObject()
            .put("requestId", requestId)
            .put("ok", true)
            .put("mime", "image/jpeg")
            .put("dataBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .put("width", bounds.outWidth)
            .put("height", bounds.outHeight)
            .put("takenAt", iso(takenDate))
            .put("sha256", sha256(bytes))
            .put("cameraName", cameraName)
        if (stamp != null) {
            try {
                val stamped = PhotoStamp.stamp(bytes, stamp, takenDate)
                val sb = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(stamped, 0, stamped.size, sb)
                result.put("stampedBase64", Base64.encodeToString(stamped, Base64.NO_WRAP))
                    .put("stampedSha256", sha256(stamped))
                    .put("stampedWidth", sb.outWidth)
                    .put("stampedHeight", sb.outHeight)
            } catch (e: Exception) {
                result.put("stampError", e.message ?: "stamp failed")
            }
        }
        return result
    }

    fun error(requestId: String, message: String): JSONObject = JSONObject()
        .put("requestId", requestId)
        .put("ok", false)
        .put("error", message)

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun iso(d: Date): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(d)
}
