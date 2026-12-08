package my.klean.scalebridge

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * The language the kiosk is showing (en, ms, ta, bn), set by the dashboard through
 * window.KleanScale.setLanguage(code). Only the app's own messages use it; the
 * screens themselves come from the dashboard. Changing it never reloads the page.
 */
object Lang {
    private const val PREFS = "scale_settings"
    val SUPPORTED = setOf("en", "ms", "ta", "bn")

    fun get(c: Context): String =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lang", "ms") ?: "ms"

    fun set(c: Context, code: String): Boolean {
        val v = code.lowercase(Locale.ROOT).take(2)
        if (v !in SUPPORTED) return false
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("lang", v).apply()
        return true
    }

    /** A context whose getString() answers in the kiosk language. */
    fun ctx(c: Context): Context {
        val conf = Configuration(c.resources.configuration)
        conf.setLocale(Locale(get(c)))
        return c.createConfigurationContext(conf)
    }

    fun str(c: Context, id: Int, vararg args: Any): String = ctx(c).getString(id, *args)
}
