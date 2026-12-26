package my.klean.scalebridge

import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

/**
 * Chooses the camera for bag photos:
 *   auto  – the USB overhead camera if one is plugged in, otherwise the tablet's rear camera
 *   rear  – always the tablet's rear camera
 *   usb   – always the USB overhead camera
 * The page sees one camera through window.KleanCamera, whichever is in use.
 */
class CameraHub(
    activity: AppCompatActivity,
    root: FrameLayout,
    private val listener: UsbCamera.Listener
) : KioskCamera, UsbCamera.Listener {

    private val usb = UsbCamera(activity, root, this)
    private val rear = RearCamera(activity, root, this)
    private var mode = "auto"
    private var started = false
    private var shown: KioskCamera? = null

    fun setMode(m: String) {
        val newMode = if (m == "rear" || m == "usb") m else "auto"
        if (newMode == mode) return
        mode = newMode
        shown?.hidePreview()
        shown = null
        if (started) startCameras()
        listener.onCameraStatus(statusJson())
    }

    fun start() {
        started = true
        startCameras()
    }

    private fun startCameras() {
        if (mode != "rear") usb.start()
        if (mode != "usb") rear.start()
    }

    fun scanExisting() {
        if (mode != "rear") usb.scanExisting()
    }

    /** Frees the rear camera for the page's own camera use (QR scanning). True if it had to close it. */
    fun freeForPage(): Boolean {
        shown = null
        return rear.closeNow()
    }

    fun release() {
        usb.release()
        rear.release()
    }

    private fun active(): KioskCamera = when (mode) {
        "usb" -> usb
        "rear" -> rear
        else -> if (usb.connected) usb else rear
    }

    override val connected: Boolean get() = active().connected

    override fun statusJson(): JSONObject = active().statusJson()
        .put("source", if (active() === usb) "usb" else "rear")
        .put("mode", mode)

    override fun showPreview(x: Double, y: Double, w: Double, h: Double) {
        val cam = active()
        if (shown != null && shown !== cam) shown?.hidePreview()
        shown = cam
        cam.showPreview(x, y, w, h)
    }

    override fun hidePreview() {
        shown?.hidePreview()
        shown = null
    }

    override fun capture(requestId: String, stamp: JSONObject?) = active().capture(requestId, stamp)

    // Either camera reporting in: tell the page about the camera that is now in use.
    override fun onCameraStatus(status: JSONObject) = listener.onCameraStatus(statusJson())

    override fun onCameraPhoto(result: JSONObject) = listener.onCameraPhoto(result)
}
