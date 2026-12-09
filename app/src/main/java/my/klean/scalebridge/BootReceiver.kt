package my.klean.scalebridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Opens Wira Kitar when the tablet finishes starting, even if it isn't set as the Home app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == "android.intent.action.QUICKBOOT_POWERON") {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
