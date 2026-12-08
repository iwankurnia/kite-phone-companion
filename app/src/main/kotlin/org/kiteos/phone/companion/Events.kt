package org.kiteos.phone.companion

import android.os.ParcelFileDescriptor
import java.io.IOException
import java.io.OutputStream

/**
 * What happens on the phone, for the KiteOS computer while it is connected:
 * one line of JSON per event (a notification posted or gone), written into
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
    fun open(): ParcelFileDescriptor {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        val out = ParcelFileDescriptor.AutoCloseOutputStream(writer)
        synchronized(streams) { streams.add(out) }
        // a first line, so the computer knows the stream is live
        send("{\"type\":\"hello\"}")
        return reader
    }

    fun listening(): Boolean = synchronized(streams) { streams.isNotEmpty() }

    fun send(line: String) {
        val bytes = (line.replace('\n', ' ') + "\n").toByteArray(Charsets.UTF_8)
        synchronized(streams) {
            val gone = mutableListOf<OutputStream>()
            for (out in streams) {
                try {
                    out.write(bytes)
                    out.flush()
                } catch (e: IOException) {
                    gone.add(out)
                }
            }
            for (out in gone) {
                streams.remove(out)
                try { out.close() } catch (e: IOException) {}
            }
        }
    }
}
