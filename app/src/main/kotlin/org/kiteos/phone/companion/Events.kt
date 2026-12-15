package org.kiteos.phone.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.io.OutputStream

/**
 * What happens on the phone, for the KiteOS computer while it is connected:
 * one line of JSON per event (a notification posted or gone, the ringer, the
 * media volume),
 * written into
 * every stream the computer holds open with
 * `adb shell content read --uri content://org.kiteos.phone.companion/events`.
 *
 * Nothing is kept: with no computer reading, an event goes nowhere. A stream
 * whose reader went away (the computer disconnected) fails on its next
 * write and is dropped then; no timer looks for it.
 */
object Events {
    private val streams = mutableListOf<OutputStream>()

    /** A new stream for the computer: the read end of a pipe. */
    fun open(context: Context): ParcelFileDescriptor {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        val out = ParcelFileDescriptor.AutoCloseOutputStream(writer)
        synchronized(streams) { streams.add(out) }
        watchRinger(context.applicationContext)
        // a first line, so the computer knows the stream is live, with the
        // ringer and the media volume as they are now
        val (level, max) = Ringer.media(context)
        lastMedia = level to max
        send("{\"type\":\"hello\",\"ringer\":\"${Ringer.current(context)}\",\"media\":$level,\"mediaMax\":$max}")
        // then the notifications already in the tray, to this stream only
        // (others have them), on the main thread as the listener's own calls
        Handler(Looper.getMainLooper()).post { PhoneNotifications.instance?.sendEarlier(out) }
        return reader
    }

    /** Ring, vibrate or silent changed (on the phone or from the computer):
     * said at once, so the computer's Phone app shows what the phone has.
     * The same for the media volume (its buttons on the phone, or the
     * computer's slider), said only when the level shown would change. */
    private var ringerWatch: BroadcastReceiver? = null
    @Volatile private var lastMedia: Pair<Int, Int>? = null

    private fun watchRinger(context: Context) {
        synchronized(this) {
            if (ringerWatch != null) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    if (!listening()) return
                    if (intent.action == VOLUME_CHANGED) {
                        if (intent.getIntExtra(VOLUME_STREAM, -1) == AudioManager.STREAM_MUSIC) media(c)
                    } else {
                        send("{\"type\":\"ringer\",\"mode\":\"${Ringer.current(c)}\"}")
                    }
                }
            }
            val filter = IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION).apply { addAction(VOLUME_CHANGED) }
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
            ringerWatch = receiver
        }
    }


    // Android's own (hidden) volume broadcast and its stream extra
    private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    private const val VOLUME_STREAM = "android.media.EXTRA_VOLUME_STREAM_TYPE"

    /** The media volume as shown, when it differs from what was said last. */
    fun media(context: Context) {
        if (!listening()) return
        val now = Ringer.media(context)
        if (now == lastMedia) return
        lastMedia = now
        send(Ringer.mediaEvent(context))
    }

    fun listening(): Boolean = synchronized(streams) { streams.isNotEmpty() }

    fun send(line: String) {
        synchronized(streams) { write(streams.toList(), line) }
    }

    /** To one stream only (one just opened), while it is still read. */
    fun sendTo(target: OutputStream, line: String) {
        synchronized(streams) { if (target in streams) write(listOf(target), line) }
    }

    private fun write(targets: List<OutputStream>, line: String) {
        val bytes = (line.replace('\n', ' ') + "\n").toByteArray(Charsets.UTF_8)
        for (out in targets) {
            try {
                out.write(bytes)
                out.flush()
            } catch (e: IOException) {
                streams.remove(out)
                try { out.close() } catch (e2: IOException) {}
            }
        }
    }
}
