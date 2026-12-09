package org.kiteos.phone.companion

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper

/**
 * The apps with a media player, playing or paused (ShownApps "players"):
 * the same media sessions the phone's own Now Playing shows. Android lists
 * them only to a notification listener, so this needs PhoneNotifications
 * allowed (the computer's "notifications" setting); without it the list stays
 * empty and only the video view counts.
 *
 * Event-driven: Android says when sessions come and go, each session when it
 * plays, pauses or stops. Started when the computer opens the events stream,
 * stopped with KiteService.
 */
object Players {
    private val handler = Handler(Looper.getMainLooper())
    private var manager: MediaSessionManager? = null
    private val watched = mutableMapOf<MediaController, MediaController.Callback>()

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list -> follow(list) }

    fun start(context: Context) {
        handler.post {
            if (manager != null) return@post
            val m = context.applicationContext.getSystemService(MediaSessionManager::class.java) ?: return@post
            val listener = ComponentName(context, PhoneNotifications::class.java)
            try {
                m.addOnActiveSessionsChangedListener(sessionsChanged, listener, handler)
                manager = m
                follow(m.getActiveSessions(listener))
            } catch (e: SecurityException) {
                // the listener is not allowed: no players known
                ShownApps.players(emptyList())
            }
        }
    }

    fun stop() {
        handler.post {
            manager?.removeOnActiveSessionsChangedListener(sessionsChanged)
            manager = null
            follow(null)
        }
    }

    private fun follow(list: List<MediaController>?) {
        for ((controller, callback) in watched) controller.unregisterCallback(callback)
        watched.clear()
        for (controller in list.orEmpty()) {
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = said()
                override fun onSessionDestroyed() = said()
            }
            controller.registerCallback(callback, handler)
            watched[controller] = callback
        }
        said()
    }

    private fun said() {
        ShownApps.players(watched.keys.filter { it.playbackState?.state in LIVE }.map { it.packageName })
    }

    /** A player in these states counts (stopped, none or an error does not). */
    private val LIVE = setOf(
        PlaybackState.STATE_PLAYING, PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_CONNECTING,
    )
}
