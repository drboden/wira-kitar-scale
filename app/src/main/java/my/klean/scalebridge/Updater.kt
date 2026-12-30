package my.klean.scalebridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks the "apk" branch on GitHub for a newer app build and installs it over this one.
 * Every build since 1.18 is signed with the same key, so the update keeps settings and sign-in.
 */
object Updater {
    private const val BASE = "https://raw.githubusercontent.com/drboden/wira-kitar-scale/apk/"
    private const val VERSION_URL = BASE + "version.json"
    private const val APK_URL = BASE + "WiraKitarScale.apk"

    data class Latest(val code: Int, val name: String)

    @Volatile private var downloading = false

    private fun get(url: String): HttpURLConnection =
        (URL("$url?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            useCaches = false
        }

    /** Background thread only. Null if offline or the file can't be read. */
    fun fetchLatest(): Latest? = try {
        val c = get(VERSION_URL)
        try {
            if (c.responseCode != 200) null
            else JSONObject(c.inputStream.bufferedReader().readText()).let {
                Latest(it.getInt("versionCode"), it.optString("versionName", "?"))
            }
        } finally { c.disconnect() }
    } catch (_: Throwable) { null }

    /** Quietly checks; calls onNewer on the UI thread if there is a newer build. */
    fun checkQuietly(a: Activity, onNewer: (Latest) -> Unit) {
        Thread {
            val l = fetchLatest() ?: return@Thread
            if (l.code > BuildConfig.VERSION_CODE) a.runOnUiThread { if (!a.isFinishing) onNewer(l) }
        }.start()
    }

    /** "Check for updates" button: always answers, either offering the update or saying it's current. */
    fun checkAndAsk(a: Activity) {
        Toast.makeText(a, "Checking for updates…", Toast.LENGTH_SHORT).show()
        Thread {
            val l = fetchLatest()
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                when {
                    l == null -> Toast.makeText(a, "Couldn't check for updates. Is the tablet online?", Toast.LENGTH_LONG).show()
                    l.code > BuildConfig.VERSION_CODE -> offer(a, l)
                    else -> AlertDialog.Builder(a)
                        .setTitle("Up to date")
                        .setMessage("This tablet has the latest version (${BuildConfig.VERSION_NAME}).")
                        .setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    fun offer(a: Activity, l: Latest) {
        AlertDialog.Builder(a)
            .setTitle("Update available")
            .setMessage("Version ${l.name} is ready (this tablet has ${BuildConfig.VERSION_NAME}).\n\n" +
                "Install it now? Finish any weighing first. Settings and sign-in are kept.")
            .setPositiveButton("Install") { _, _ -> install(a) }
            .setNegativeButton("Later", null)
            .show()
    }

    fun install(a: Activity) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, "Turn on \"Allow from this source\", then press back and tap Install again.",
                Toast.LENGTH_LONG).show()
            a.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${a.packageName}")))
            return
        }
        if (downloading) return
        downloading = true
        val progress = AlertDialog.Builder(a).setTitle("Downloading update…")
            .setMessage("Please wait, this takes about a minute.").setCancelable(false).show()
        Thread {
            val dir = File(a.cacheDir, "updates").apply { mkdirs() }
            val out = File(dir, "update.apk")
            var error: String? = null
            try {
                val c = get(APK_URL)
                try {
                    if (c.responseCode != 200) error = "Download failed (${c.responseCode})"
                    else c.inputStream.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                } finally { c.disconnect() }
                if (error == null && out.length() < 100_000) error = "Download was incomplete"
            } catch (t: Throwable) {
                error = "Download failed: ${t.message}"
            }
            a.runOnUiThread {
                downloading = false
                runCatching { progress.dismiss() }
                if (error != null) {
                    Toast.makeText(a, error, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", out)
                a.startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }.start()
    }
}
