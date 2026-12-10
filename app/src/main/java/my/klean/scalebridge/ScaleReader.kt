package my.klean.scalebridge

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import org.json.JSONObject

/**
 * Reads the weighing indicator through a USB-to-RS232 adapter and reports each weight.
 * Reconnects by itself if the cable is pulled out and plugged back in.
 */
class ScaleReader(
    private val context: Context,
    private val listener: Listener
) : SerialInputOutputManager.Listener {

    interface Listener {
        fun onReading(reading: Reading)
        fun onStatus(connected: Boolean, message: String)
    }

    @Volatile var latest: Reading? = null
        private set
    @Volatile var connected = false
        private set
    @Volatile var statusMessage = Lang.str(context, R.string.st_not_started)
        private set
    @Volatile var deviceName = ""
        private set

    private val main = Handler(Looper.getMainLooper())
    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val actionPermission = context.packageName + ".USB_PERMISSION"

    private var settings = Settings()
    private var port: UsbSerialPort? = null
    private var io: SerialInputOutputManager? = null
    private var receiverRegistered = false

    private val buffer = StringBuilder()
    private val recent = ArrayDeque<Double>()

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action != actionPermission) return
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                open()
            } else {
                setStatus(false, Lang.str(context, R.string.st_usb_refused))
            }
        }
    }

    fun start(newSettings: Settings) {
        stop()
        settings = newSettings
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                context, permissionReceiver, IntentFilter(actionPermission),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
        open()
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        closePort()
        connected = false
    }

    fun release() {
        stop()
        if (receiverRegistered) {
            try { context.unregisterReceiver(permissionReceiver) } catch (_: Exception) { }
            receiverRegistered = false
        }
    }

    fun statusJson(): JSONObject = JSONObject()
        .put("connected", connected)
        .put("message", statusMessage)
        .put("device", deviceName)
        .put("baud", settings.baudRate)

    private fun open() {
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        if (drivers.isEmpty()) {
            setStatus(false, Lang.str(context, R.string.st_no_adapter))
            scheduleRetry()
            return
        }
        val driver = drivers[0]
        val device = driver.device
        deviceName = (device.productName ?: "USB serial adapter") + " (" + driver.javaClass.simpleName + ")"

        if (!usbManager.hasPermission(device)) {
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(actionPermission).setPackage(context.packageName)
            usbManager.requestPermission(device, PendingIntent.getBroadcast(context, 0, intent, flags))
            setStatus(false, Lang.str(context, R.string.st_waiting))
            return
        }

        val connection = usbManager.openDevice(device)
        if (connection == null) {
            setStatus(false, Lang.str(context, R.string.st_cannot_open))
            scheduleRetry()
            return
        }

        try {
            val p = driver.ports[0]
            p.open(connection)
            p.setParameters(settings.baudRate, settings.dataBits, settings.stopBitsValue(), settings.parityValue())
            try { p.setDTR(true); p.setRTS(true) } catch (_: Exception) { }
            port = p
            synchronized(buffer) { buffer.setLength(0) }
            sawLineEnd = false
            recent.clear()
            io = SerialInputOutputManager(p, this).also {
                // Older Android (8.x) fails with "Queueing USB request failed" when the read buffer is larger
                // than one USB packet, which drops the connection every few seconds.
                try { it.readBufferSize = p.readEndpoint.maxPacketSize } catch (_: Exception) { }
                // A read timeout makes the library use plain bulk transfers instead of queued USB requests,
                // which is the call that fails on this Rockchip / Android 8.1 tablet.
                try { it.readTimeout = 200 } catch (_: Exception) { }
                it.start()
            }
            setStatus(true, Lang.str(context, R.string.st_connected, deviceName, settings.baudRate))
        } catch (e: Exception) {
            setStatus(false, Lang.str(context, R.string.st_cannot_start, e.message ?: ""))
            closePort()
            scheduleRetry()
        }
    }

    private fun closePort() {
        try { io?.stop() } catch (_: Exception) { }
        io = null
        try { port?.close() } catch (_: Exception) { }
        port = null
    }

    private fun scheduleRetry() {
        main.postDelayed({ if (!connected) open() }, 1500)
    }

    private fun setStatus(isConnected: Boolean, message: String) {
        connected = isConnected
        statusMessage = message
        main.post { listener.onStatus(isConnected, message) }
    }

    // ---- data from the indicator (runs on a background thread) ----

    /** The last bytes received, shown as hex on the scale test page so an unknown format can be worked out. */
    private val recentBytes = ArrayDeque<Byte>()
    @Volatile private var sawLineEnd = false

    private fun recentHex(): String = synchronized(recentBytes) {
        recentBytes.joinToString(" ") { String.format("%02X", it.toInt() and 0xFF) }
    }

    override fun onNewData(data: ByteArray) {
        synchronized(recentBytes) {
            data.forEach { recentBytes.addLast(it) }
            while (recentBytes.size > 32) recentBytes.removeFirst()
        }
        // ISO-8859-1 keeps every byte as one character, so nothing is lost before the hex view.
        val text = String(data, Charsets.ISO_8859_1)
        val lines = mutableListOf<String>()
        synchronized(buffer) {
            buffer.append(text)
            while (true) {
                var idx = buffer.indexOfFirst { it == '\r' || it == '\n' || it == '\u0002' || it == '\u0003' }
                if (idx >= 0) sawLineEnd = true
                if (idx < 0 && !sawLineEnd) {
                    // Some indicators (Yaohua-style) send "=xxxxxxx=xxxxxxx..." with no line ends: split at each '='.
                    val first = buffer.indexOf("=")
                    if (first > 0) { buffer.delete(0, first); continue }
                    if (first == 0) {
                        val next = buffer.indexOf("=", 1)
                        if (next > 0) {
                            val line = buffer.substring(0, next).trim()
                            buffer.delete(0, next)
                            if (line.length > 1) lines.add(line)
                            continue
                        }
                    }
                }
                if (idx < 0) break
                val line = buffer.substring(0, idx).trim()
                buffer.delete(0, idx + 1)
                if (line.isNotEmpty()) lines.add(line)
            }
            if (buffer.length > 512) buffer.setLength(0) // junk at the wrong baud rate: start again
        }
        lines.forEach { handleLine(it) }
    }

    /** Quiet reconnects in a row after a read error; the kiosk is only told "disconnected" if these fail. */
    @Volatile private var quietRetries = 0

    override fun onRunError(e: Exception) {
        main.post {
            closePort()
            if (quietRetries < 3) {
                // A brief USB hiccup: reopen straight away without flashing "disconnected" on the kiosk.
                quietRetries++
                main.postDelayed({ open() }, 300)
            } else {
                quietRetries = 0
                setStatus(false, Lang.str(context, R.string.st_disconnected, e.message ?: Lang.str(context, R.string.st_unplugged)))
                scheduleRetry()
            }
        }
    }

    private fun handleLine(line: String) {
        val parsed = WeightParser.parse(line, settings)
        if (parsed == null) {
            // Still show unparsed lines on the test page so the format can be worked out.
            val raw = Reading(Double.NaN, "", false, "$line   | bytes: ${recentHex()}", System.currentTimeMillis())
            main.post { listener.onReading(raw) }
            return
        }
        quietRetries = 0
        recent.addLast(parsed.weight)
        while (recent.size > settings.stableCount) recent.removeFirst()
        val computedStable = recent.size >= settings.stableCount &&
            (recent.max() - recent.min()) <= settings.stableTolerance
        val reading = Reading(
            weight = parsed.weight,
            unit = parsed.unit,
            stable = parsed.stableFlag ?: computedStable,
            raw = line,
            timestamp = System.currentTimeMillis()
        )
        latest = reading
        main.post { listener.onReading(reading) }
    }
}
