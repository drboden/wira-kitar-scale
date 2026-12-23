package my.klean.scalebridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.pm.PackageManager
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
import java.io.IOException
import java.util.UUID

/**
 * Reads the weighing indicator and reports each weight, either through a USB-to-RS232 cable
 * or a Bluetooth RS232 adapter (classic Bluetooth serial / SPP, e.g. HC-04 or HC-06 slave).
 * Reconnects by itself if the cable is pulled out or the Bluetooth link drops.
 */
private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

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
        .put("source", settings.scaleSource)

    private fun open() {
        if (settings.scaleSource == "bluetooth") {
            openBluetooth()
            return
        }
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
        btGeneration++
        try { btSocket?.close() } catch (_: Exception) { }
        btSocket = null
        try { io?.stop() } catch (_: Exception) { }
        io = null
        try { port?.close() } catch (_: Exception) { }
        port = null
    }

    private fun scheduleRetry(delayMs: Long = 1500) {
        main.postDelayed({ if (!connected) open() }, delayMs)
    }

    // ---- Bluetooth serial adapter ----

    @Volatile private var btSocket: BluetoothSocket? = null
    @Volatile private var btGeneration = 0

    @SuppressLint("MissingPermission")
    private fun openBluetooth() {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null) {
            setStatus(false, "This tablet has no Bluetooth.")
            return
        }
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            setStatus(false, "Bluetooth permission needed. Reopen the app and tap Allow.")
            return
        }
        if (!adapter.isEnabled) {
            setStatus(false, "Bluetooth is off. Turn it on in Android settings.")
            scheduleRetry(5000)
            return
        }
        val address = settings.btAddress
        if (address.isBlank()) {
            setStatus(false, "No Bluetooth scale chosen. Hold the gear and pick it under Scale connection.")
            return
        }
        val device = try { adapter.getRemoteDevice(address) } catch (e: Exception) {
            setStatus(false, "Bluetooth address not valid: $address")
            return
        }
        val label = settings.btName.ifBlank { try { device.name } catch (_: Exception) { null } ?: address }
        deviceName = "$label (Bluetooth)"
        setStatus(false, "Connecting to $label by Bluetooth…")
        val gen = ++btGeneration
        Thread {
            var sock: BluetoothSocket? = null
            try {
                if (Build.VERSION.SDK_INT < 31) try { adapter.cancelDiscovery() } catch (_: Exception) { }
                val first = device.createRfcommSocketToServiceRecord(SPP)
                sock = first
                try {
                    first.connect()
                } catch (e: IOException) {
                    try { first.close() } catch (_: Exception) { }
                    // Some cheap modules only accept an unencrypted link.
                    val second = device.createInsecureRfcommSocketToServiceRecord(SPP)
                    sock = second
                    second.connect()
                }
                if (gen != btGeneration) { sock?.close(); return@Thread }
                btSocket = sock
                synchronized(buffer) { buffer.setLength(0) }
                sawLineEnd = false
                main.post {
                    recent.clear()
                    setStatus(true, "Scale connected: $label by Bluetooth at ${settings.baudRate} baud")
                }
                val input = sock!!.inputStream
                val buf = ByteArray(256)
                while (gen == btGeneration) {
                    val n = input.read(buf)
                    if (n < 0) throw IOException("link closed")
                    if (n > 0) onNewData(buf.copyOf(n))
                }
            } catch (e: Exception) {
                try { sock?.close() } catch (_: Exception) { }
                if (gen == btGeneration) {
                    btSocket = null
                    setStatus(false, "Bluetooth scale not connected (${e.message ?: "no answer"}). Check it is switched on and powered. Retrying…")
                    main.postDelayed({ if (!connected && gen == btGeneration) open() }, 3000)
                }
            }
        }.apply { isDaemon = true; name = "bt-scale"; start() }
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
