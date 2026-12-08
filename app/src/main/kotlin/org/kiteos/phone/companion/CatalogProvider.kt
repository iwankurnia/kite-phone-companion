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
import android.provider.MediaStore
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
 *       (any installed app's, for the computer's app manager)
 *   content://org.kiteos.phone.companion/events           a stream that stays open: one line of
 *       JSON per notification posted or gone (Events, PhoneNotifications)
 *   content://org.kiteos.phone.companion/packages         JSON list of every installed app with
 *       its version, kind and sizes (the computer's app manager)
 *   content://org.kiteos.phone.companion/media/<offset>/<count>   JSON: the phone's photos and
 *       videos, newest first, and how many there are (the computer's Photos)
 *   content://org.kiteos.phone.companion/thumbs/i<id>+v<id>+...   their thumbnails (i a photo,
 *       v a video), THUMB px JPEG, framed as the icons are, at most MAX_BUNDLE in one read
 *
 * Photos, videos and the wallpaper are read with the "all files" access the
 * computer grants with appops; the sizes of apps' data with the usage access
 * it grants the same way (without it only the apps' own size is given).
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
            segments == listOf("events") -> Events.open(context!!)
            segments == listOf("packages") -> pipe { writePackages(it) }
            segments.size == 3 && segments[0] == "media" -> {
                val offset = segments[1].toIntOrNull()?.coerceAtLeast(0) ?: throw FileNotFoundException("offset")
                val count = segments[2].toIntOrNull()?.coerceIn(1, MAX_MEDIA) ?: throw FileNotFoundException("count")
                pipe { writeMedia(it, offset, count) }
            }
            segments.size == 2 && segments[0] == "thumbs" -> {
                val wanted = segments[1].split('+').filter { MEDIA_ID.matches(it) }.take(MAX_BUNDLE)
                pipe { writeThumbs(it, wanted) }
            }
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
                pipe { out ->
                    val data = java.io.DataOutputStream(out)
                    for (pkg in wanted) {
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

    private fun writePackages(out: OutputStream) {
        val pm = pm()
        val launch = launchable().map { it.packageName }.toSet()
        val stats = context!!.getSystemService(android.app.usage.StorageStatsManager::class.java)
        val user = android.os.Process.myUserHandle()
        val apps = JSONArray()
        for (info in pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))) {
            val app = info.applicationInfo ?: continue
            if (app.packageName == context!!.packageName) continue
            var apk = java.io.File(app.sourceDir ?: "").length()
            app.splitSourceDirs?.forEach { apk += java.io.File(it).length() }
            val doc = JSONObject()
                .put("package", app.packageName)
                .put("label", app.loadLabel(pm).toString())
                .put("version", info.versionName ?: "")
                .put("code", info.longVersionCode)
                .put("system", app.flags and ApplicationInfo.FLAG_SYSTEM != 0)
                .put("updated_system", app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0)
                .put("enabled", app.enabled)
                .put("launchable", app.packageName in launch)
                .put("installed", info.firstInstallTime)
                .put("updated", info.lastUpdateTime)
                .put("apk", apk)
                .put("parts", 1 + (app.splitSourceDirs?.size ?: 0))
                .put("icon_hash", java.lang.Long.toHexString(info.lastUpdateTime xor info.longVersionCode))
            try {
                val s = stats.queryStatsForPackage(app.storageUuid, app.packageName, user)
                doc.put("app_bytes", s.appBytes).put("data_bytes", s.dataBytes).put("cache_bytes", s.cacheBytes)
            } catch (e: Exception) {
                // no usage access: only the APK's own size
            }
            apps.put(doc)
        }
        out.write(JSONObject().put("version", 1).put("apps", apps).toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeMedia(out: OutputStream, offset: Int, count: Int) {
        val resolver = context!!.contentResolver
        val files = MediaStore.Files.getContentUri("external")
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (" +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE},${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"
        val total = resolver.query(files, arrayOf(MediaStore.Files.FileColumns._ID),
            android.os.Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            }, null)?.use { it.count } ?: 0
        val columns = arrayOf(
            MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA,
        )
        val args = android.os.Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.Files.FileColumns._ID} DESC")
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, count)
            putInt(android.content.ContentResolver.QUERY_ARG_OFFSET, offset)
        }
        val items = JSONArray()
        resolver.query(files, columns, args, null)?.use { c ->
            while (c.moveToNext()) {
                val video = c.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val name = c.getString(2) ?: continue
                val folder = c.getString(10) ?: ""
                val taken = if (c.isNull(5)) c.getLong(6) * 1000 else c.getLong(5)
                items.put(JSONObject()
                    .put("id", c.getLong(0))
                    .put("kind", if (video) "video" else "photo")
                    .put("name", name)
                    .put("mime", c.getString(3) ?: "")
                    .put("size", c.getLong(4))
                    .put("taken", taken)
                    .put("width", c.getInt(7))
                    .put("height", c.getInt(8))
                    .put("duration", if (c.isNull(9)) 0 else c.getLong(9))
                    // where adb's shell finds it (also on a memory card)
                    .put("path", c.getString(12) ?: ("/sdcard/" + folder + name))
                    .put("album", c.getString(11) ?: ""))
            }
        }
        val doc = JSONObject().put("version", 1).put("total", total).put("offset", offset).put("items", items)
        out.write(doc.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeThumbs(out: OutputStream, wanted: List<String>) {
        val resolver = context!!.contentResolver
        val data = java.io.DataOutputStream(out)
        for (item in wanted) {
            val id = item.substring(1).toLong()
            val base = if (item[0] == 'v') MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val jpeg = java.io.ByteArrayOutputStream()
            try {
                val bitmap = resolver.loadThumbnail(android.content.ContentUris.withAppendedId(base, id),
                    android.util.Size(THUMB, THUMB), null)
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, jpeg)
                bitmap.recycle()
            } catch (e: Exception) {
                continue                                   // gone, or no picture to make
            }
            val name = item.toByteArray(Charsets.UTF_8)
            data.writeInt(name.size)
            data.write(name)
            data.writeInt(jpeg.size())
            jpeg.writeTo(data)
        }
        data.flush()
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
        const val THUMB = 256         // photo and video thumbnails, px
        const val MAX_MEDIA = 500     // photos and videos in one list
        val MEDIA_ID = Regex("^[iv][0-9]{1,18}$")
        val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    }
}
