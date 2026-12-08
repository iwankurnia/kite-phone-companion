package org.kiteos.phone.companion

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.Cursor
import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.OutputStream

/**
 * Two read-only files for a KiteOS computer, read with
 * `adb exec-out content read --uri ...`:
 *
 *   content://org.kiteos.phone.companion/catalog          JSON list of the apps a person can open
 *   content://org.kiteos.phone.companion/icon/<package>   that app's icon, 128 px PNG
 *   content://org.kiteos.phone.companion/wallpaper        the home screen's wallpaper, JPEG,
 *       WALLPAPER px high (the computer's Phone app draws the phone with it)
 *   content://org.kiteos.phone.companion/icons/<a>+<b>+...  several icons in one read (a round
 *       trip each over Wi-Fi took minutes for a phone's apps): for each app found, its name's
 *       length (4 bytes, big-endian), the name, the PNG's length (4 bytes), the PNG
 *
 * The manifest lets only holders of android.permission.DUMP read them: adb's
 * shell has it, ordinary apps cannot. Nothing is kept or sent anywhere.
 */
class CatalogProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        val segments = uri.pathSegments
        return when {
            segments == listOf("catalog") -> pipe { writeCatalog(it) }
            // what the computer asks before keeping the phone awake while it
            // is connected: {"auto_connect": true|false}
            segments == listOf("state") -> {
                // the computer asks on every connection: a good moment to make
                // sure the Wi-Fi request is still registered
                AutoConnect.restore(context!!)
                // lock: the accessibility service runs, so the computer signals
                // CONNECTED instead of opening the keep-awake screen itself
                val state = "{\"auto_connect\":${AutoConnect.isOn(context!!)}," +
                    "\"lock\":${KiteService.running}," +
                    // the companion switches USB debugging on with the cable
                    // itself: the computer leaves it alone
                    "\"usb_on_demand\":true}"
                pipe { it.write(state.toByteArray()) }
            }
            segments == listOf("wallpaper") -> {
                val drawable = try {
                    WallpaperManager.getInstance(context!!).drawable
                } catch (e: Exception) {
                    null                                   // not allowed, or a live wallpaper
                } ?: throw FileNotFoundException("wallpaper")
                pipe { out ->
                    val w = drawable.intrinsicWidth.coerceAtLeast(1)
                    val h = drawable.intrinsicHeight.coerceAtLeast(1)
                    val outH = minOf(WALLPAPER, h)
                    val outW = (w.toLong() * outH / h).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    drawable.setBounds(0, 0, outW, outH)
                    drawable.draw(Canvas(bitmap))
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    bitmap.recycle()
                }
            }
            segments.size == 2 && segments[0] == "icons" -> {
                val wanted = segments[1].split('+').filter { PACKAGE.matches(it) }.take(MAX_BUNDLE)
                val known = launchable().map { it.packageName }.toSet()
                pipe { out ->
                    val data = java.io.DataOutputStream(out)
                    for (pkg in wanted) {
                        if (pkg !in known) continue
                        val png = java.io.ByteArrayOutputStream()
                        try {
                            writeIcon(pkg, png)
                        } catch (e: Exception) {
                            continue
                        }
                        val name = pkg.toByteArray(Charsets.UTF_8)
                        data.writeInt(name.size)
                        data.write(name)
                        data.writeInt(png.size())
                        png.writeTo(data)
                    }
                    data.flush()
                }
            }
            segments.size == 2 && segments[0] == "icon" && PACKAGE.matches(segments[1]) -> {
                val pkg = segments[1]
                if (launchable().none { it.packageName == pkg }) throw FileNotFoundException(pkg)
                pipe { writeIcon(pkg, it) }
            }
            else -> throw FileNotFoundException(uri.toString())
        }
    }

    private fun pm(): PackageManager = context!!.packageManager

    /** Apps with a launcher entry (what a person would open), one per package. */
    private fun launchable(): List<ApplicationInfo> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val seen = LinkedHashMap<String, ApplicationInfo>()
        for (ri in pm().queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))) {
            val app = ri.activityInfo?.applicationInfo ?: continue
            if (app.packageName != context!!.packageName) seen.putIfAbsent(app.packageName, app)
        }
        return seen.values.toList()
    }

    private fun writeCatalog(out: OutputStream) {
        val pm = pm()
        val apps = JSONArray()
        for (app in launchable()) {
            val info = try {
                pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0))
            } catch (e: PackageManager.NameNotFoundException) {
                continue
            }
            apps.put(JSONObject().apply {
                put("package", app.packageName)
                put("label", app.loadLabel(pm).toString())
                put("system", app.flags and ApplicationInfo.FLAG_SYSTEM != 0)
                // changes when the app is updated: the computer fetches the icon again
                put("icon_hash", java.lang.Long.toHexString(info.lastUpdateTime xor info.longVersionCode))
            })
        }
        val doc = JSONObject().put("version", 1).put("apps", apps)
        out.write(doc.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeIcon(pkg: String, out: OutputStream) {
        val drawable = pm().getApplicationIcon(pkg)
        val bitmap = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, ICON, ICON)
        drawable.draw(Canvas(bitmap))
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
    }

    /** The read end of a pipe; WRITE fills the other end on its own thread. */
    private fun pipe(write: (OutputStream) -> Unit): ParcelFileDescriptor {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        Thread {
            ParcelFileDescriptor.AutoCloseOutputStream(writer).use { out ->
                try {
                    write(out)
                } catch (e: Exception) {
                    // the reader sees a short file; kite-phoned checks what it gets
                }
            }
        }.start()
        return reader
    }

    // Nothing else is offered.
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0

    companion object {
        const val ICON = 128
        const val MAX_BUNDLE = 60     // icons in one read (about 1 MB)
        const val WALLPAPER = 480     // the wallpaper's height for the computer, px
        val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    }
}
