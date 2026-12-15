package org.kiteos.phone.companion

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * The phone's notifications on the KiteOS computer (KiteOS Phone shows them
 * there while it is connected). The computer allows this listener over adb
 * (`cmd notification allow_listener`) when its "Phone notifications" setting
 * is on, and disallows it when it is switched off.
 *
 * Only what a person would want to see: no ongoing ones (music, downloads,
 * calls in progress, apps running in the background), no group summaries,
 * no silent ones of the lowest importance, nothing of this app's own. A
 * notification that comes again with the same words (a time stamp changed)
 * is not sent again.
 *
 * Those already in the tray when the computer connects (owner, 2026-12-15)
 * go to it too, marked "earlier", newest MAX_EARLIER of them, oldest first:
 * KiteOS files them quietly in its notification list. They are sent when the
 * computer opens its events stream (to that stream only), or when Android
 * binds this listener after the stream opened (the computer allows the
 * listener and opens the stream at about the same time).
 *
 * With no computer reading the events (Events.listening), nothing is done.
 */
class PhoneNotifications : NotificationListenerService() {

    private val sentWords = HashMap<String, Int>()

    override fun onListenerConnected() {
        instance = this
        // the computer's stream may have opened before Android bound us
        if (Events.listening()) sendEarlier(null)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        if (!Events.listening()) {
            sentWords.clear()
            return
        }
        val (words, doc) = describe(sbn, rankingMap) ?: return
        if (sentWords[sbn.key] == words) return
        sentWords[sbn.key] = words
        Events.send(doc.toString())
    }

    /**
     * What is in the tray now, for a computer that has just started reading
     * (TARGET, its stream) or for every computer reading (null: this
     * listener was only now bound). Main thread, as Android's own calls.
     */
    fun sendEarlier(target: OutputStream?) {
        val active = try { activeNotifications } catch (e: Exception) { null } ?: return
        val ranking = try { currentRanking } catch (e: Exception) { null }
        active.sortedByDescending { it.postTime }
            .asSequence()
            .mapNotNull { sbn -> describe(sbn, ranking)?.let { sbn.key to it } }
            .take(MAX_EARLIER)
            .toList()
            .asReversed()
            .forEach { (key, described) ->
                val (words, doc) = described
                sentWords[key] = words
                val line = doc.put("earlier", true).toString()
                if (target != null) Events.sendTo(target, line) else Events.send(line)
            }
    }

    /** A notification as the computer gets it, with a hash of its words; null when not wanted. */
    private fun describe(sbn: StatusBarNotification, rankingMap: RankingMap?): Pair<Int, JSONObject>? {
        if (!wanted(sbn, rankingMap)) return null
        val extras = sbn.notification.extras
        val title = text(extras, Notification.EXTRA_CONVERSATION_TITLE)
            ?: text(extras, Notification.EXTRA_TITLE_BIG)
            ?: text(extras, Notification.EXTRA_TITLE) ?: ""
        val body = lastMessage(extras)
            ?: text(extras, Notification.EXTRA_BIG_TEXT)
            ?: text(extras, Notification.EXTRA_TEXT) ?: ""
        if (title.isBlank() && body.isBlank()) return null
        val words = (title + "\u0000" + body).hashCode()
        val doc = JSONObject()
            .put("type", "posted")
            .put("key", sbn.key)
            .put("package", sbn.packageName)
            .put("app", label(sbn.packageName))
            .put("title", title.take(MAX_TITLE))
            .put("text", body.take(MAX_TEXT))
            .put("when", sbn.postTime)
            .put("actions", actions(sbn.notification))
        picture(sbn.notification)?.let { doc.put("picture", it) }
        return words to doc
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
        if (sentWords.remove(sbn.key) == null || !Events.listening()) return
        Events.send(JSONObject().put("type", "removed").put("key", sbn.key).toString())
    }

    private fun wanted(sbn: StatusBarNotification, rankingMap: RankingMap?): Boolean {
        val n = sbn.notification
        if (sbn.packageName == packageName) return false
        if (!sbn.isClearable || sbn.isOngoing) return false
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return false
        if (n.category in SKIP_CATEGORIES) return false
        if (rankingMap != null) {
            val r = Ranking()
            if (rankingMap.getRanking(sbn.key, r) && r.importance <= NotificationManager.IMPORTANCE_MIN) {
                return false
            }
        }
        return true
    }

    private fun text(extras: Bundle, key: String): String? =
        extras.getCharSequence(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    /** A chat's newest message, with who sent it in a group. */
    private fun lastMessage(extras: Bundle): String? {
        @Suppress("DEPRECATION")
        val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
        val last = messages.lastOrNull() as? Bundle ?: return null
        val words = last.getCharSequence("text")?.toString()?.trim() ?: return null
        val who = last.getCharSequence("sender")?.toString()?.trim()
        val group = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        return if (group && !who.isNullOrEmpty()) "$who: $words" else words
    }

    private fun label(pkg: String): String = try {
        val pm = packageManager
        pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0)).loadLabel(pm).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }

    /** Its buttons that need no typing (Reply needs words: left to the phone). */
    private fun actions(n: Notification): JSONArray {
        val out = JSONArray()
        n.actions?.forEachIndexed { i, a ->
            if (out.length() >= MAX_ACTIONS) return@forEachIndexed
            if (a.remoteInputs?.isNotEmpty() == true) return@forEachIndexed
            val title = a.title?.toString()?.trim().orEmpty()
            if (title.isNotEmpty() && a.actionIntent != null) {
                out.put(JSONObject().put("index", i).put("title", title.take(40)))
            }
        }
        return out
    }

    /** The sender's picture (a contact's photo), PICTURE px, PNG in base64. */
    private fun picture(n: Notification): String? {
        val icon: Icon = n.getLargeIcon() ?: return null
        return try {
            val drawable = icon.loadDrawable(this) ?: return null
            val bitmap = Bitmap.createBitmap(PICTURE, PICTURE, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, PICTURE, PICTURE)
            drawable.draw(Canvas(bitmap))
            val png = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)
            bitmap.recycle()
            Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

    /** The computer closed it: gone from the phone too. */
    fun dismiss(key: String) {
        try { cancelNotification(key) } catch (e: Exception) {}
    }

    /** The computer pressed one of its buttons. */
    fun press(key: String, index: Int): Boolean {
        val sbn = try { activeNotifications } catch (e: Exception) { null }
            ?.firstOrNull { it.key == key } ?: return false
        val action = sbn.notification.actions?.getOrNull(index) ?: return false
        if (action.remoteInputs?.isNotEmpty() == true) return false
        return try {
            action.actionIntent?.send()
            true
        } catch (e: PendingIntent.CanceledException) {
            false
        }
    }

    companion object {
        const val MAX_TITLE = 200
        const val MAX_TEXT = 1000
        const val MAX_ACTIONS = 3
        const val PICTURE = 96
        const val MAX_EARLIER = 24        // those already in the tray, sent when a computer connects
        val SKIP_CATEGORIES = setOf(
            Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_SERVICE, Notification.CATEGORY_CALL,
            Notification.CATEGORY_NAVIGATION,
        )

        @Volatile var instance: PhoneNotifications? = null
    }
}
