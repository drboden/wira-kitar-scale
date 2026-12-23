package my.klean.scalebridge

import android.app.Activity
import android.graphics.BitmapFactory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.util.Base64
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.herohan.uvcapp.IImageCapture
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The overhead USB (UVC) camera above the scale.
 *
 * The dashboard drives it through window.KleanCamera (see MainActivity.CameraBridge):
 *   showPreview(x, y, w, h)  live view as a native layer over the page, in CSS pixels
 *   hidePreview()
 *   capture(requestId)       still photo -> window event 'klean-camera-photo'
 * and receives 'klean-camera-status' when the camera is plugged in or out.
 *
 * The scale's USB-serial adapter is ignored here: only devices with a video interface are opened.
 */
class UsbCamera(
    private val activity: Activity,
    private val root: FrameLayout,
    private val listener: Listener
) : KioskCamera {
    interface Listener {
        fun onCameraStatus(status: JSONObject)
        fun onCameraPhoto(result: JSONObject)
    }

    private var helper: ICameraHelper? = null
    private var device: UsbDevice? = null
    private var opened = false
    private var width = 0
    private var height = 0

    private val preview = SurfaceView(activity).apply { visibility = View.GONE }
    private var surfaceReady = false
    private var surfaceAdded = false

    init {
        root.addView(preview, FrameLayout.LayoutParams(1, 1))
        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                attachSurface()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                detachSurface()
            }
        })
    }

    override val connected: Boolean get() = opened

    fun start() {
        if (helper != null) return
        note("start")
        helper = CameraHelper().also { it.setStateCallback(callback) }
        // A camera that was already plugged in may not announce itself: look for it after a moment.
        root.postDelayed({ scanExisting() }, 2500)
    }

    /** Pick up a video device that is connected but was never announced to us. */
    fun scanExisting() {
        val h = helper ?: return
        val list = try { h.deviceList ?: emptyList() } catch (e: Exception) { note("deviceList failed: ${e.message}"); emptyList() }
        note("library sees ${list.size} USB device(s): " + list.joinToString { "${it.productName ?: it.deviceName} video=${isVideo(it)}" })
        if (device == null) list.firstOrNull { isVideo(it) }?.let { callback.onAttach(it) }
    }

    fun release() {
        detachSurface()
        helper?.release()
        helper = null
        opened = false
        device = null
    }

    override fun statusJson(): JSONObject = JSONObject()
        .put("connected", opened)
        .put("name", device?.productName ?: device?.deviceName ?: JSONObject.NULL)
        .put("width", width)
        .put("height", height)

    /** Position in CSS pixels, relative to the WebView (which fills the screen). */
    override fun showPreview(x: Double, y: Double, w: Double, h: Double) {
        val d = activity.resources.displayMetrics.density
        val lp = FrameLayout.LayoutParams((w * d).toInt().coerceAtLeast(1), (h * d).toInt().coerceAtLeast(1))
        lp.leftMargin = (x * d).toInt()
        lp.topMargin = (y * d).toInt()
        preview.layoutParams = lp
        preview.visibility = View.VISIBLE
        preview.bringToFront()
    }

    override fun hidePreview() {
        preview.visibility = View.GONE
    }

    override fun capture(requestId: String, stamp: JSONObject?) {
        val h = helper
        if (h == null || !opened) {
            listener.onCameraPhoto(error(requestId, "camera_not_connected"))
            return
        }
        val out = ByteArrayOutputStream()
        val takenDate = Date()
        val takenAt = isoFormat(takenDate)
        val options = IImageCapture.OutputFileOptions.Builder(out).build()
        try {
            h.takePicture(options, object : IImageCapture.OnImageCaptureCallback {
                override fun onImageSaved(outputFileResults: IImageCapture.OutputFileResults) {
                    val bytes = out.toByteArray()
                    if (bytes.isEmpty()) {
                        listener.onCameraPhoto(error(requestId, "empty_image"))
                        return
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val result = JSONObject()
                        .put("requestId", requestId)
                        .put("ok", true)
                        .put("mime", "image/jpeg")
                        .put("dataBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                        .put("width", bounds.outWidth)
                        .put("height", bounds.outHeight)
                        .put("takenAt", takenAt)
                        .put("sha256", sha256(bytes))
                        .put("cameraName", device?.productName ?: "USB camera")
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
                            note("stamp failed: ${e.message}")
                            result.put("stampError", e.message ?: "stamp failed")
                        }
                    }
                    listener.onCameraPhoto(result)
                }

                override fun onError(imageCaptureError: Int, message: String, cause: Throwable?) {
                    Log.w(TAG, "capture failed: $message", cause)
                    listener.onCameraPhoto(error(requestId, "capture_failed: $message"))
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "capture threw", e)
            listener.onCameraPhoto(error(requestId, "capture_failed: ${e.message}"))
        }
    }

    // ---- internals ----

    private val callback = object : ICameraHelper.StateCallback {
        override fun onAttach(device: UsbDevice) {
            note("attach ${device.productName ?: device.deviceName} class=${device.deviceClass} video=${isVideo(device)}")
            if (!isVideo(device)) return
            if (this@UsbCamera.device == null) {
                this@UsbCamera.device = device
                helper?.selectDevice(device) // asks for USB permission the first time
            }
        }

        override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
            note("device open (permission ok)")
            helper?.openCamera()
        }

        override fun onCameraOpen(device: UsbDevice) {
            note("camera open")
            opened = true
            helper?.startPreview()
            helper?.previewSize?.let { width = it.width; height = it.height }
            attachSurface()
            listener.onCameraStatus(statusJson())
        }

        override fun onCameraClose(device: UsbDevice) {
            detachSurface()
            opened = false
            listener.onCameraStatus(statusJson())
        }

        override fun onDeviceClose(device: UsbDevice) {}

        override fun onDetach(device: UsbDevice) {
            if (device == this@UsbCamera.device) {
                this@UsbCamera.device = null
                opened = false
                surfaceAdded = false
                listener.onCameraStatus(statusJson())
            }
        }

        override fun onError(device: UsbDevice?, e: com.herohan.uvcapp.CameraException?) {
            note("error: ${e?.message}")
        }

        override fun onCancel(device: UsbDevice) {
            note("permission refused or cancelled")
            // Permission refused: try again next time it is plugged in.
            if (device == this@UsbCamera.device) this@UsbCamera.device = null
        }
    }

    private fun attachSurface() {
        val h = helper ?: return
        if (opened && surfaceReady && !surfaceAdded) {
            h.addSurface(preview.holder.surface, false)
            surfaceAdded = true
        }
    }

    private fun detachSurface() {
        val h = helper ?: return
        if (surfaceAdded) {
            try { h.removeSurface(preview.holder.surface) } catch (_: Exception) {}
            surfaceAdded = false
        }
    }

    private fun isVideo(device: UsbDevice): Boolean {
        if (device.deviceClass == UsbConstants.USB_CLASS_VIDEO) return true
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_VIDEO) return true
        }
        return false
    }

    private fun error(requestId: String, message: String) = JSONObject()
        .put("requestId", requestId)
        .put("ok", false)
        .put("error", message)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun isoFormat(d: Date): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(d)

    private fun note(m: String) {
        Log.i(TAG, m)
        synchronized(LOG) {
            LOG.addLast(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + m)
            while (LOG.size > 30) LOG.removeFirst()
        }
    }

    companion object {
        /** Recent camera events, shown in Settings → Camera check. */
        val LOG = ArrayDeque<String>()
        private const val TAG = "UsbCamera"
    }
}
