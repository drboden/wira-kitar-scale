package my.klean.scalebridge

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.util.Log
import android.util.Size
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The tablet's own rear camera, used for bag photos when the tablet is mounted above the scale
 * (no USB camera needed). The camera is only opened while the kiosk shows the preview or takes
 * a photo, so the front camera stays free for QR scanning in the page.
 */
class RearCamera(
    private val activity: AppCompatActivity,
    private val root: FrameLayout,
    private val listener: UsbCamera.Listener
) : KioskCamera {

    private val previewView = PreviewView(activity).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
        alpha = 0f
    }
    private val worker = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var hasBack = false
    private var bound = false
    private var previewShown = false
    private var lastWidth = 0
    private var lastHeight = 0

    init {
        root.addView(previewView, FrameLayout.LayoutParams(1, 1))
    }

    override val connected: Boolean get() = hasBack

    /** Finds the camera; does not open it yet. */
    fun start() {
        if (provider != null) return
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                hasBack = p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                note("rear camera ${if (hasBack) "found" else "not found"}")
                listener.onCameraStatus(statusJson())
            } catch (e: Exception) {
                note("rear camera unavailable: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(activity))
    }

    override fun statusJson(): JSONObject = JSONObject()
        .put("connected", hasBack)
        .put("name", if (hasBack) "Tablet rear camera" else JSONObject.NULL)
        .put("width", lastWidth)
        .put("height", lastHeight)

    override fun showPreview(x: Double, y: Double, w: Double, h: Double) {
        val d = activity.resources.displayMetrics.density
        val lp = FrameLayout.LayoutParams((w * d).toInt().coerceAtLeast(1), (h * d).toInt().coerceAtLeast(1))
        lp.leftMargin = (x * d).toInt()
        lp.topMargin = (y * d).toInt()
        previewView.layoutParams = lp
        previewView.alpha = 1f
        previewView.visibility = View.VISIBLE
        previewView.bringToFront()
        previewShown = true
        root.removeCallbacks(closeLater)
        bind()
    }

    override fun hidePreview() {
        // Kept 1x1 and invisible rather than removed, so a photo can still be taken straight after.
        previewView.alpha = 0f
        previewView.layoutParams = FrameLayout.LayoutParams(1, 1)
        previewShown = false
        root.removeCallbacks(closeLater)
        root.postDelayed(closeLater, 8_000)
    }

    override fun capture(requestId: String, stamp: JSONObject?) {
        if (!hasBack) {
            listener.onCameraPhoto(CameraResult.error(requestId, "camera_not_connected"))
            return
        }
        root.removeCallbacks(closeLater)
        if (bound && imageCapture != null) {
            take(requestId, stamp)
        } else {
            openThenTake(requestId, stamp, 1)
        }
    }

    /** The page wants a camera (QR scanning): let go of the rear camera straight away. Returns true if it was open. */
    fun closeNow(): Boolean {
        root.removeCallbacks(closeLater)
        if (!bound) return false
        previewView.alpha = 0f
        previewView.layoutParams = FrameLayout.LayoutParams(1, 1)
        previewShown = false
        unbind()
        return true
    }

    fun release() {
        root.removeCallbacks(closeLater)
        try { provider?.unbindAll() } catch (_: Exception) { }
        bound = false
        worker.shutdown()
    }

    // ---- internals ----

    /** The page may still be letting go of the camera after QR scanning, so try a few times. */
    private fun openThenTake(requestId: String, stamp: JSONObject?, attempt: Int) {
        bind()
        if (bound) {
            // Give the camera a moment to set exposure and focus before the photo.
            root.postDelayed({ take(requestId, stamp) }, 1500)
        } else if (attempt < 4) {
            root.postDelayed({ openThenTake(requestId, stamp, attempt + 1) }, 1000)
        } else {
            listener.onCameraPhoto(CameraResult.error(requestId, "camera_busy"))
        }
    }

    private val closeLater = Runnable {
        if (!previewShown) unbind()
    }

    @Suppress("DEPRECATION")
    private fun bind() {
        val p = provider ?: return
        if (bound || !hasBack) return
        try {
            val rotation = activity.windowManager.defaultDisplay.rotation
            val preview = Preview.Builder().setTargetRotation(rotation).build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val cap = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetRotation(rotation)
                .setTargetResolution(Size(1920, 1440))
                .build()
            p.unbindAll()
            p.bindToLifecycle(activity, CameraSelector.DEFAULT_BACK_CAMERA, preview, cap)
            imageCapture = cap
            bound = true
            note("rear camera open")
        } catch (e: Exception) {
            note("rear camera failed to open: ${e.message}")
            bound = false
        }
    }

    private fun unbind() {
        try { provider?.unbindAll() } catch (_: Exception) { }
        bound = false
        imageCapture = null
        note("rear camera closed (idle)")
    }

    private fun take(requestId: String, stamp: JSONObject?) {
        val cap = imageCapture
        if (cap == null) {
            listener.onCameraPhoto(CameraResult.error(requestId, "camera_not_ready"))
            return
        }
        val takenDate = Date()
        cap.takePicture(worker, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val bytes = toJpeg(image)
                    listener.onCameraPhoto(CameraResult.photo(requestId, bytes, takenDate, "Tablet rear camera", stamp))
                } catch (e: Throwable) {
                    // Includes running out of memory: report it to the page instead of crashing the app.
                    note("photo failed: $e")
                    listener.onCameraPhoto(CameraResult.error(requestId, "capture_failed: ${e.message ?: e.javaClass.simpleName}"))
                } finally {
                    image.close()
                }
                if (!previewShown) activity.runOnUiThread {
                    root.removeCallbacks(closeLater)
                    root.postDelayed(closeLater, 8_000)
                }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.w(TAG, "capture failed", exception)
                listener.onCameraPhoto(CameraResult.error(requestId, "capture_failed: ${exception.message}"))
            }
        })
    }

    /**
     * Upright JPEG, at most 1920 px on its long side. The camera's JPEG is decoded at a reduced
     * size (never at full sensor resolution), so large rear cameras can't run out of memory.
     */
    private fun toJpeg(image: ImageProxy): ByteArray {
        val rot = image.imageInfo.rotationDegrees
        var bmp: Bitmap = if (image.format == ImageFormat.JPEG) {
            val buf = image.planes[0].buffer
            val jpeg = ByteArray(buf.remaining()).also { buf.get(it) }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IllegalStateException("could not read the camera image")
        } else {
            image.toBitmap()
        }
        val longSide = maxOf(bmp.width, bmp.height)
        val scale = if (longSide > MAX_SIDE) MAX_SIDE.toFloat() / longSide else 1f
        if (rot != 0 || scale < 1f) {
            val m = Matrix().apply {
                if (scale < 1f) postScale(scale, scale)
                if (rot != 0) postRotate(rot.toFloat())
            }
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r != bmp) bmp.recycle()
            bmp = r
        }
        lastWidth = bmp.width
        lastHeight = bmp.height
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun note(m: String) {
        Log.i(TAG, m)
        synchronized(UsbCamera.LOG) {
            UsbCamera.LOG.addLast(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + m)
            while (UsbCamera.LOG.size > 30) UsbCamera.LOG.removeFirst()
        }
    }

    companion object {
        private const val TAG = "RearCamera"
        private const val MAX_SIDE = 1920
    }
}
