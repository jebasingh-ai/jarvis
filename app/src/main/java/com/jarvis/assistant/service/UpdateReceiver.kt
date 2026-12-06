package com.jarvis.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.jarvis.assistant.accessibility.PhoneControl
import com.jarvis.assistant.util.DiagLog

/**
 * After Jarvis is updated Android sometimes leaves its phone control "On" in the list but not connected. If Jarvis has the one-time
 * repair permission it switches it off and on again right away; otherwise the watchdog in the service tells the person.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        DiagLog.init(context)
        DiagLog.add("update", "Jarvis was updated")
        val pending = goAsync()
        Thread {
            runCatching {
                if (PhoneControl.enabledInAndroid(context) && PhoneControl.canRepair(context)) PhoneControl.repair(context)
                runCatching { JarvisService.startIfSwitchedOn(context) }
            }
            pending.finish()
        }.start()
    }
}
