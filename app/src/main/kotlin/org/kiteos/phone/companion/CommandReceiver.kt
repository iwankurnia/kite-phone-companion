package org.kiteos.phone.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * What the KiteOS computer asks of the phone between connections' signals
 * (the ringer it sets through the phone's shell: an app's silent turns on
 * Do Not Disturb, the shell's is a plain mute),
 * sent as explicit broadcasts over adb (`am broadcast -n
 * org.kiteos.phone.companion/.CommandReceiver -a ...`). The manifest lets
 * only holders of android.permission.DUMP send them: adb's shell has it,
 * ordinary apps cannot.
 *
 *   DISMISS  --es key <notification key>          closed on the computer
 *   PRESS    --es key <key> --ei index <n>        one of its buttons pressed there
 *   DUMP     --es package <package or "">        the accessibility tree of its window there (result data)
 *   FOCUS    --es package <package or "">        the app whose window is in front there ("" none):
 *                                                only it is looked at for its keys (ShownApps)
 *
 * The answer is the broadcast's result code: 1 done, 0 not done.
 */
class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = when (intent.action) {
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
            ACTION_DUMP -> {
                resultData = KiteService.dump(intent.getStringExtra("package") ?: "")
                true
            }
            ACTION_FOCUS -> {
                KiteService.focus(intent.getStringExtra("package") ?: "")
                true
            }
            else -> false
        }
        resultCode = if (done) 1 else 0
    }

    companion object {
        const val ACTION_DISMISS = "org.kiteos.phone.companion.DISMISS"
        const val ACTION_PRESS = "org.kiteos.phone.companion.PRESS"
        const val ACTION_FOCUS = "org.kiteos.phone.companion.FOCUS"
        const val ACTION_DUMP = "org.kiteos.phone.companion.DUMP"
    }
}
