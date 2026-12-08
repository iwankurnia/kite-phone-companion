package org.kiteos.phone.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * What the KiteOS computer asks of the phone between connections' signals,
 * sent as explicit broadcasts over adb (`am broadcast -n
 * org.kiteos.phone.companion/.CommandReceiver -a ...`). The manifest lets
 * only holders of android.permission.DUMP send them: adb's shell has it,
 * ordinary apps cannot.
 *
 *   RINGER   --es mode normal|vibrate|silent
 *   DISMISS  --es key <notification key>          closed on the computer
 *   PRESS    --es key <key> --ei index <n>        one of its buttons pressed there
 *
 * The answer is the broadcast's result code: 1 done, 0 not done.
 */
class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = when (intent.action) {
            ACTION_RINGER -> Ringer.set(context, intent.getStringExtra("mode") ?: "")
            ACTION_DISMISS -> {
                val key = intent.getStringExtra("key")
                val listener = PhoneNotifications.instance
                if (key != null && listener != null) {
                    listener.dismiss(key)
                    true
                } else false
            }
            ACTION_PRESS -> {
                val key = intent.getStringExtra("key")
                val listener = PhoneNotifications.instance
                key != null && listener != null && listener.press(key, intent.getIntExtra("index", -1))
            }
            else -> false
        }
        resultCode = if (done) 1 else 0
    }

    companion object {
        const val ACTION_RINGER = "org.kiteos.phone.companion.RINGER"
        const val ACTION_DISMISS = "org.kiteos.phone.companion.DISMISS"
        const val ACTION_PRESS = "org.kiteos.phone.companion.PRESS"
    }
}
