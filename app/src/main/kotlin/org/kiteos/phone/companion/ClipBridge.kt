package org.kiteos.phone.companion

import android.content.ClipData
import android.content.ClipDescription
import android.content.IOnPrimaryClipChangedListener
import android.os.IBinder
import android.os.PersistableBundle
import android.util.Base64
import java.io.BufferedReader
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.PrintStream
import java.lang.reflect.Method

/**
 * The clipboard shared with the KiteOS computer. Android lets an app read
 * the clipboard only while it is in front, so this does not run inside the
 * companion: the computer starts it as adb's shell, from the companion's APK,
 *
 *   adb shell CLASSPATH=<the APK> app_process / org.kiteos.phone.companion.ClipBridge
 *
 * and talks to it through that shell's input and output, one line each way:
 *
 *   phone -> computer   "C <text in base64>"   the phone's clipboard changed
 *   computer -> phone   "S <text in base64>"   put this on the phone's clipboard
 *   phone -> computer   "READY"                listening
 *
 * Text only, at most MAX characters. Android tells it when the clipboard
 * changes (no polling); it ends when the shell does (the computer went).
 * What the computer put there is not sent back to it.
 */
object ClipBridge {
    private const val SHELL = "com.android.shell"
    private const val MAX = 256 * 1024

    private lateinit var clipboard: Any
    private val out = PrintStream(FileOutputStream(FileDescriptor.out), false, "UTF-8")
    @Volatile private var lastSet: String? = null
    @Volatile private var lastSent: String? = null

    @JvmStatic
    fun main(args: Array<String>) {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "clipboard") as IBinder
        clipboard = Class.forName("android.content.IClipboard\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        val listener = object : IOnPrimaryClipChangedListener.Stub() {
            override fun dispatchPrimaryClipChanged() {
                val text = read() ?: return
                if (text == lastSet || text == lastSent) return
                lastSent = text
                say("C " + encode(text))
            }
        }
        if (!call("addPrimaryClipChangedListener", listener)) {
            say("ERROR listen")
            return
        }
        say("READY")
        val input = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
        while (true) {
            val line = input.readLine() ?: break
            if (line.startsWith("S ")) {
                val text = decode(line.substring(2)) ?: continue
                if (text == read()) continue
                lastSet = text
                write(text)
            }
        }
        System.exit(0)
    }

    private fun say(line: String) {
        synchronized(out) {
            out.print(line)
            out.print("\n")
            out.flush()
        }
    }

    private fun encode(text: String) = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun decode(b64: String): String? = try {
        String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8).take(MAX)
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun read(): String? {
        val clip = callResult("getPrimaryClip", null) as? ClipData ?: return null
        if (clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        val text = item.text?.toString() ?: item.htmlText ?: return null
        return text.take(MAX).takeIf { it.isNotEmpty() }
    }

    private fun write(text: String) {
        val clip = ClipData.newPlainText("KiteOS", text)
        // from another device: Android shows no "copied" overlay for it
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_REMOTE_DEVICE, true)
        }
        call("setPrimaryClip", clip)
    }

    private fun call(name: String, first: Any?): Boolean = try {
        invoke(name, first)
        true
    } catch (e: Exception) {
        false
    }

    private fun callResult(name: String, first: Any?): Any? = try {
        invoke(name, first)
    } catch (e: Exception) {
        null
    }

    /** IClipboard's NAME, whatever this Android's version of it takes: after
     * FIRST (the clip or the listener, if the method has one), the calling
     * package, then null for an attribution tag, 0 for the user and the
     * device. The longest version is tried first. */
    private fun invoke(name: String, first: Any?): Any? {
        val methods = clipboard.javaClass.methods.filter { it.name == name }
            .sortedByDescending { it.parameterTypes.size }
        var failure: Exception? = null
        for (m in methods) {
            val args = arguments(m, first) ?: continue
            try {
                return m.invoke(clipboard, *args)
            } catch (e: Exception) {
                failure = e
            }
        }
        throw failure ?: NoSuchMethodException(name)
    }

    private fun arguments(m: Method, first: Any?): Array<Any?>? {
        val types = m.parameterTypes
        val args = arrayOfNulls<Any?>(types.size)
        var i = 0
        if (first != null) {
            if (types.isEmpty() || !types[0].isInstance(first)) return null
            args[0] = first
            i = 1
        }
        var strings = 0
        while (i < types.size) {
            args[i] = when (types[i]) {
                String::class.java -> if (strings++ == 0) SHELL else null
                Int::class.javaPrimitiveType -> 0
                Boolean::class.javaPrimitiveType -> false
                else -> return null
            }
            i++
        }
        return args
    }
}
