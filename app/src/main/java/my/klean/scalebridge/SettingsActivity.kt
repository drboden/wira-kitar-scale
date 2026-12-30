package my.klean.scalebridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** Simple settings screen, opened by holding the gear icon. Built in code to keep the project small. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var url: EditText
    private lateinit var baud: Spinner
    private lateinit var parity: Spinner
    private lateinit var stopBits: Spinner
    private lateinit var requireUnit: CheckBox
    private lateinit var stableCount: EditText
    private lateinit var stableTol: EditText
    private lateinit var regex: EditText
    private lateinit var multiplier: EditText
    private lateinit var scaleSource: Spinner
    private lateinit var btDevice: Spinner
    private lateinit var cameraSource: Spinner
    private var paired: MutableList<Pair<String, String>> = mutableListOf()   // address to name

    private val scaleSources = listOf("usb" to "USB cable", "bluetooth" to "Bluetooth adapter (HC-04 / HC-06)")
    private val cameraSources = listOf(
        "auto" to "Automatic: USB camera if plugged in, otherwise the tablet's rear camera",
        "rear" to "Tablet rear camera",
        "usb" to "USB overhead camera"
    )

    private val baudRates = listOf("1200", "2400", "4800", "9600", "19200", "38400", "57600", "115200")
    private val parities = listOf("none", "even", "odd")
    private val stops = listOf("1", "2")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = Settings.load(this)
        val pad = dp(24)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        col.addView(title("Wira Kitar scale settings"))
        col.addView(note("App version ${BuildConfig.VERSION_NAME}"))
        col.addView(button("Check for app updates") { Updater.checkAndAsk(this) })
        col.addView(button(if (isHomeApp()) "✓ Wira Kitar opens by itself when the tablet starts" else "Make Wira Kitar open by itself at start-up (set as Home app)") {
            if (isHomeApp()) {
                Toast.makeText(this, "Already set. The app opens by itself after a restart.", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Choose \"Wira Kitar Scale\" as the Home app.", Toast.LENGTH_LONG).show()
                startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS))
            }
        })

        col.addView(label("Dashboard address (your Hercules recycler dashboard)"))
        url = EditText(this).apply {
            setText(s.dashboardUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        col.addView(url)

        col.addView(label("Scale connection"))
        scaleSource = spinner(scaleSources.map { it.second }, scaleSources.firstOrNull { it.first == s.scaleSource }?.second ?: scaleSources[0].second)
        col.addView(scaleSource)

        col.addView(label("Bluetooth scale adapter"))
        col.addView(button("🔍  Find scale adapter (scan nearby)") { findAdapter() })
        col.addView(note("Tap this with the adapter powered on. Pick it from the list (e.g. HC04BLE or HC-04) and the app connects by itself. " +
            "Android's own Bluetooth screen may say \"not connected\": that's normal, the app manages the link. Trust the scale status in the app."))
        paired = pairedDevices().toMutableList()
        if (s.btBle && s.btAddress.isNotBlank() && paired.none { it.first == s.btAddress }) {
            paired.add(0, s.btAddress to "${s.btName.ifBlank { "Adapter" }} $BLE_TAG")
        }
        val names = if (paired.isEmpty()) listOf("(none yet: tap Find scale adapter)") else paired.map { "${it.second}  ·  ${it.first}" }
        val current = paired.indexOfFirst { it.first == s.btAddress }
        btDevice = spinner(names, names.getOrElse(current) { names[0] })
        col.addView(btDevice)
        col.addView(button("Open Android Bluetooth settings (to pair the adapter)") {
            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
        })

        col.addView(label("Camera for bag photos"))
        cameraSource = spinner(cameraSources.map { it.second }, cameraSources.firstOrNull { it.first == s.cameraSource }?.second ?: cameraSources[0].second)
        col.addView(cameraSource)

        col.addView(label("Baud rate (must match the indicator; 9600 is the usual default)"))
        baud = spinner(baudRates, s.baudRate.toString())
        col.addView(baud)

        col.addView(label("Parity"))
        parity = spinner(parities, s.parity)
        col.addView(parity)

        col.addView(label("Stop bits"))
        stopBits = spinner(stops, s.stopBits.toString())
        col.addView(stopBits)

        requireUnit = CheckBox(this).apply {
            text = "Only accept lines that include a unit (kg, g, lb)"
            isChecked = s.requireUnit
        }
        col.addView(requireUnit)

        col.addView(label("Readings that must agree before the weight counts as stable"))
        stableCount = number(s.stableCount.toString(), decimal = false)
        col.addView(stableCount)

        col.addView(label("Stable tolerance (kg)"))
        stableTol = number(s.stableTolerance.toString(), decimal = true)
        col.addView(stableTol)

        col.addView(label("Advanced: custom pattern (leave empty unless Klean support asks)"))
        regex = EditText(this).apply { setText(s.customRegex); setSingleLine(true) }
        col.addView(regex)

        col.addView(label("Advanced: multiply weight by (1 = no change)"))
        multiplier = number(s.multiplier.toString(), decimal = true)
        col.addView(multiplier)

        col.addView(button("Save and reconnect scale") {
            save(); finish()
        })
        col.addView(button("Save and open scale test page") {
            save()
            startActivity(Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_TEST, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        })
        CrashLog.read(this)?.let { crash ->
            col.addView(label("Last crash report (send this to Klean support)"))
            col.addView(note(crash).apply { textSize = 11f; setTextIsSelectable(true) })
            col.addView(button("Share crash report") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Wira Kitar Scale crash report")
                    putExtra(Intent.EXTRA_TEXT, crash)
                }, "Share crash report"))
            })
            col.addView(button("Clear crash report") { CrashLog.clear(this); recreate() })
        }

        col.addView(label("Camera check (send a photo of this to Klean support)"))
        col.addView(note(cameraReport()).apply { alpha = 0.9f; textSize = 12f; setTextIsSelectable(true) })

        col.addView(button("Open Android settings (exit kiosk, change Home app)") {
            startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS))
        })
        col.addView(button("Cancel") { finish() })

        setContentView(ScrollView(this).apply { addView(col) })
    }

    private fun save() {
        val old = Settings.load(this)
        val s = old.copy(
            dashboardUrl = url.text.toString().trim(),
            baudRate = baud.selectedItem.toString().toInt(),
            parity = parity.selectedItem.toString(),
            stopBits = stopBits.selectedItem.toString().toInt(),
            requireUnit = requireUnit.isChecked,
            stableCount = stableCount.text.toString().toIntOrNull()?.coerceIn(1, 50) ?: old.stableCount,
            stableTolerance = stableTol.text.toString().toDoubleOrNull()?.coerceAtLeast(0.0) ?: old.stableTolerance,
            customRegex = regex.text.toString().trim(),
            multiplier = multiplier.text.toString().toDoubleOrNull()?.takeIf { it > 0 } ?: old.multiplier,
            scaleSource = scaleSources[scaleSource.selectedItemPosition.coerceIn(0, scaleSources.size - 1)].first,
            btAddress = paired.getOrNull(btDevice.selectedItemPosition)?.first ?: old.btAddress,
            btName = paired.getOrNull(btDevice.selectedItemPosition)?.second?.removeSuffix(" $BLE_TAG") ?: old.btName,
            btBle = paired.getOrNull(btDevice.selectedItemPosition)?.let { it.second.endsWith(BLE_TAG) } ?: old.btBle,
            cameraSource = cameraSources[cameraSource.selectedItemPosition.coerceIn(0, cameraSources.size - 1)].first
        )
        Settings.save(this, s)
        Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) recreate()
        if (requestCode == REQ_SCAN) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) findAdapter()
            else Toast.makeText(this, "Allow \"Nearby devices\" so the app can find the adapter.", Toast.LENGTH_LONG).show()
        }
    }

    /** Paired (bonded) Bluetooth devices, newest-first order as Android gives them. */
    @SuppressLint("MissingPermission")
    private fun pairedDevices(): List<Pair<String, String>> {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
            return emptyList()
        }
        return try {
            val adapter = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return emptyList()
            adapter.bondedDevices.orEmpty().map { it.address to (it.name ?: "Unnamed device") }
        } catch (_: Exception) { emptyList() }
    }

    // ---- Find the scale adapter: scan for Bluetooth LE adapters and list paired ones ----

    private fun scanPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    @SuppressLint("MissingPermission")
    private fun findAdapter() {
        val missing = scanPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), REQ_SCAN); return }
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null) { Toast.makeText(this, "This tablet has no Bluetooth.", Toast.LENGTH_LONG).show(); return }
        if (!adapter.isEnabled) {
            Toast.makeText(this, "Turn Bluetooth on first.", Toast.LENGTH_LONG).show()
            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
            return
        }
        // address -> (name, isBle)
        val found = linkedMapOf<String, Pair<String, Boolean>>()
        try { adapter.bondedDevices.orEmpty().forEach { found[it.address] = (it.name ?: "Unnamed") to (it.type == BluetoothDevice.DEVICE_TYPE_LE) } } catch (_: Exception) { }
        val scanner = adapter.bluetoothLeScanner
        val progress = AlertDialog.Builder(this).setTitle("Searching for the scale adapter…")
            .setMessage("Make sure the adapter is plugged in and its light is blinking. This takes about 8 seconds.")
            .setCancelable(false).show()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = result.device
                val name = result.scanRecord?.deviceName ?: try { d.name } catch (_: Exception) { null } ?: return
                found[d.address] = name to true
            }
        }
        try { scanner?.startScan(cb) } catch (_: Exception) { }
        Handler(Looper.getMainLooper()).postDelayed({
            try { scanner?.stopScan(cb) } catch (_: Exception) { }
            try { progress.dismiss() } catch (_: Exception) { }
            if (isFinishing) return@postDelayed
            val likely = Regex("(?i)hc|bt|jdy|spp|ble|uart|serial|rs232|hm-?1")
            val list = found.entries.sortedByDescending { likely.containsMatchIn(it.value.first) }
            if (list.isEmpty()) {
                AlertDialog.Builder(this).setTitle("No adapter found")
                    .setMessage("Check the adapter has power (light blinking), is close to the tablet, and isn't connected to another phone. Then try again.")
                    .setPositiveButton("OK", null).show()
                return@postDelayed
            }
            val labels = list.map { e -> "${e.value.first}${if (e.value.second) "  (Bluetooth LE)" else "  (paired)"}\n${e.key}" }.toTypedArray()
            AlertDialog.Builder(this).setTitle("Pick the scale adapter")
                .setItems(labels) { _, i ->
                    val e = list[i]
                    val old = Settings.load(this)
                    Settings.save(this, old.copy(scaleSource = "bluetooth", btAddress = e.key,
                        btName = e.value.first, btBle = e.value.second))
                    Toast.makeText(this, "Saved. Connecting to ${e.value.first}…", Toast.LENGTH_LONG).show()
                    finish()   // back to the scale screen, which reconnects with the new adapter
                }
                .setNegativeButton("Cancel", null).show()
        }, 8000)
    }

    private fun isHomeApp(): Boolean = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName
    } catch (_: Exception) { false }

    // ---- small UI helpers ----

    private fun cameraReport(): String {
        val sb = StringBuilder()
        val usb = getSystemService(android.content.Context.USB_SERVICE) as android.hardware.usb.UsbManager
        val devs = usb.deviceList.values
        sb.append("USB devices: ${devs.size}\n")
        for (d in devs) {
            val video = d.deviceClass == 14 || (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == 14 }
            sb.append("• ${d.productName ?: d.deviceName}  ${"%04x:%04x".format(d.vendorId, d.productId)}  class=${d.deviceClass}  video=$video  permission=${usb.hasPermission(d)}\n")
        }
        try {
            val cm = getSystemService(android.content.Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            sb.append("Android cameras: ")
            sb.append(cm.cameraIdList.joinToString { id ->
                val f = cm.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                id + "=" + when (f) { 0 -> "front"; 1 -> "back"; 2 -> "external"; else -> "?" }
            })
            sb.append("\n")
        } catch (e: Exception) { sb.append("Android cameras: error ${e.message}\n") }
        sb.append("Camera permission: ${checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED}\n")
        sb.append("Recent camera events:\n")
        synchronized(UsbCamera.LOG) { if (UsbCamera.LOG.isEmpty()) sb.append("(none)\n") else UsbCamera.LOG.forEach { sb.append(it).append("\n") } }
        return sb.toString()
    }

    private fun title(t: String) = TextView(this).apply { text = t; textSize = 24f; setPadding(0, 0, 0, dp(8)) }
    private fun note(t: String) = TextView(this).apply { text = t; textSize = 13f; alpha = 0.6f }
    private fun label(t: String) = TextView(this).apply { text = t; textSize = 15f; setPadding(0, dp(18), 0, dp(4)) }

    private fun number(value: String, decimal: Boolean) = EditText(this).apply {
        setText(value)
        inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
        setSingleLine(true)
    }

    private fun spinner(items: List<String>, selected: String) = Spinner(this).apply {
        adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(items.indexOf(selected).coerceAtLeast(0))
    }

    private fun button(t: String, action: () -> Unit) = Button(this).apply {
        text = t
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) }
        setOnClickListener { action() }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_BT = 52
        private const val REQ_SCAN = 53
        private const val BLE_TAG = "(Bluetooth LE)"
    }
}
