package org.kiteos.phone.companion

/**
 * What the KiteOS computer needs to know about the apps it shows, for their
 * windows' keys (owner, 2026-12-09):
 *
 * - typing: the app's focus is a text field (every key is the app's there);
 * - players: the app has a media player, playing or paused (Players: what
 *   the phone's own Now Playing sees);
 * - pagers: the app's window is a snap pager, one full page at a time
 *   (Shorts, Reels, TikTok, X's video viewer: KiteService looks); Up and
 *   Down move to the next and previous page there (owner, 2026-12-10);
 * - videos: a video element is shown in the app's window (at least 5 % of it;
 *   any shape: TikTok, Reels, Shorts, X's landscape player;
 *   KiteService looks; with FOCUS only at the window in front).
 *
 * With a video (Up and Down: also in a pager), Up and Down swipe, Space plays and pauses (the media key, or
 * a tap in the middle where there is no player), Left and Right seek; with
 * none, they are the app's keys. Said on the events stream as
 * {"type":"apps","typing":[...],"players":[...],"videos":[...],"pagers":[...]} each time one
 * changes, and in the hello line as "apps":{...}, which also tells the
 * computer this companion says it at all. Only while the computer reads the
 * stream is anything looked at.
 */
object ShownApps {
    @Volatile private var typing: List<String> = emptyList()
    @Volatile private var videos: List<String> = emptyList()
    @Volatile private var players: List<String> = emptyList()
    @Volatile private var pagers: List<String> = emptyList()

    private fun array(packages: List<String>): String =
        packages.joinToString(",", "[", "]") { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }

    /** The four lists as a JSON object's members. */
    private fun members(): String =
        "\"typing\":${array(typing)},\"players\":${array(players)},\"videos\":${array(videos)}," +
            "\"pagers\":${array(pagers)}"

    /** For the hello line. */
    fun json(): String = "{${members()}}"

    /** KiteService looked at the computer's windows. */
    fun windows(typingNow: List<String>, videosNow: List<String>, pagersNow: List<String> = emptyList()) {
        val t = typingNow.distinct().sorted()
        val v = videosNow.distinct().sorted()
        val p = pagersNow.distinct().sorted()
        if (t == typing && v == videos && p == pagers) return
        typing = t
        videos = v
        pagers = p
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
