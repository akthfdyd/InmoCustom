package kr.kro.evey.inmocustom

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs.wanted(context)) runCatching { GlassService.start(context) }
    }
}
