package org.kiteos.phone.companion

/**
 * What the KiteOS computer needs to know about the apps it shows, for their
 * windows' keys (owner, 2026-12-09):
 *
 * - typing: the app's focus is a text field (every key is the app's there);
 * - players: the app has a media player, playing or paused (Players: what
 *   the phone's own Now Playing sees);
 * - videos: a video view covers at least half of the app's window, or
 *   spans its width across the middle (TikTok, Reels, Shorts, X's player:
 *   KiteService looks; with FOCUS only at the window in front).
 *
 * With a video, Up and Down swipe, Space plays and pauses (the media key, or
 * a tap in the middle where there is no player), Left and Right seek; with
 * none, they are the app's keys. Said on the events stream as
 * {"type":"apps","typing":[...],"players":[...],"videos":[...]} each time one
 * changes, and in the hello line as "apps":{...}, which also tells the
 * computer this companion says it at all. Only while the computer reads the
 * stream is anything looked at.
 */
object ShownApps {
    @Volatile private var typing: List<String> = emptyList()
    @Volatile private var videos: List<String> = emptyList()
    @Volatile private var players: List<String> = emptyList()

    private fun array(packages: List<String>): String =
        packages.joinToString(",", "[", "]") { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }

    /** The three lists as a JSON object's members. */
    private fun members(): String =
        "\"typing\":${array(typing)},\"players\":${array(players)},\"videos\":${array(videos)}"

    /** For the hello line. */
    fun json(): String = "{${members()}}"

    /** KiteService looked at the computer's windows. */
    fun windows(typingNow: List<String>, videosNow: List<String>) {
        val t = typingNow.distinct().sorted()
        val v = videosNow.distinct().sorted()
        if (t == typing && v == videos) return
        typing = t
        videos = v
        said()
    }

    /** Players saw the media players change. */
    fun players(now: List<String>) {
        val p = now.distinct().sorted()
        if (p == players) return
        players = p
        said()
    }

    private fun said() {
        if (Events.listening()) Events.send("{\"type\":\"apps\",${members()}}")
    }
}
