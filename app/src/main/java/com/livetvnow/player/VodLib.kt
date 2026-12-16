package com.livetvnow.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Movie history, "continue watching" positions and movie favorites. */
object VodLib {
    class Entry(
        val id: String,
        val name: String,
        val cmd: String,
        val logo: String,
        val info: String,
        val kind: String,
        var pos: Long,
        var dur: Long,
        var at: Long,
        /** The portal's own details for the item (needed to play it again, especially episodes). */
        var raw: String = ""
    )

    val sortNames = listOf("Recently added", "Name (A-Z)", "Top rated")
    val sortKeys = listOf("added", "name", "rating")

    /** Opens a movie (plays it) or a series (shows seasons/episodes). */
    fun openItem(ctx: Context, ch: Channel) {
        if (ch.genreId == "series") {
            Store.seriesItem = ch
            ctx.startActivity(android.content.Intent(ctx, SeriesActivity::class.java))
        } else {
            Store.playlist = listOf(ch)
            Store.playIndex = 0
            ctx.startActivity(android.content.Intent(ctx, PlayerActivity::class.java))
        }
    }

    private fun sp(c: Context) = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)

    /**
     * History, Continue Watching and favorites are kept separately for each portal + MAC.
     * (A movie number from one provider means nothing to another: playing it gives "nothing_to_play".)
     */
    /** History, continue watching and movie favorites belong to the profile in use. */
    private fun scoped(c: Context, key: String): String = key + "|pid:" + Profiles.scope(c)

    private fun read(c: Context, key: String): MutableList<Entry> {
        val out = ArrayList<Entry>()
        try {
            val a = JSONArray(sp(c).getString(scoped(c, key), "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                out.add(
                    Entry(
                        o.optString("id"), o.optString("name"), o.optString("cmd"), o.optString("logo"),
                        o.optString("info"), o.optString("kind"), o.optLong("pos"), o.optLong("dur"), o.optLong("at"),
                        o.optString("raw")
                    )
                )
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun write(c: Context, key: String, l: List<Entry>) {
        val a = JSONArray()
        for (e in l) {
            a.put(
                JSONObject().put("id", e.id).put("name", e.name).put("cmd", e.cmd).put("logo", e.logo)
                    .put("info", e.info.take(200)).put("kind", e.kind).put("pos", e.pos).put("dur", e.dur).put("at", e.at)
                    .put("raw", e.raw.take(1500))
            )
        }
        sp(c).edit().putString(scoped(c, key), a.toString()).apply()
    }

    fun toChannel(e: Entry): Channel = Channel(e.id, 0, e.name, e.cmd, e.logo, e.kind, 0, true, e.info, e.raw)

    /**
     * "Up next" marker: the episode after one just finished, shown in Continue Watching like Netflix does.
     * It starts from the beginning (resumePos ignores it) and is not counted as watched.
     */
    const val NEXT_UP = 1L

    fun history(c: Context): List<Entry> = read(c, "vhist").sortedByDescending { it.at }
    /** Recently Watched: what was actually played (not "up next" episodes). */
    fun watched(c: Context): List<Entry> = history(c).filter { it.pos != NEXT_UP }
    fun continueList(c: Context): List<Entry> = history(c).filter { it.pos > 30000L || it.pos == NEXT_UP }

    /**
     * Finished = the credits are reached: the last 10% (at most 8 minutes, so a 2-hour movie counts from its last
     * 8 minutes, a 43-minute episode from its last 4) or 95% watched. Skipping the credits counts as finished.
     */
    fun isFinished(pos: Long, dur: Long): Boolean =
        dur > 0 && (pos >= dur * 95 / 100 || dur - pos <= minOf(dur / 10, 8 * 60_000L))

    /** One Continue Watching entry per series: clears the other episodes of this one's series. */
    private fun clearSiblings(l: List<Entry>, ch: Channel) {
        val sid = Episodes.seriesIdOf(ch)
        if (sid.isEmpty()) return
        for (x in l) if (x.id != ch.id && x.pos > 0 && Episodes.seriesIdOf(toChannel(x)) == sid) x.pos = 0L
    }

    /** Saves where a movie or episode is. Returns true when it counts as finished. */
    fun record(c: Context, ch: Channel, pos: Long, dur: Long): Boolean {
        val l = read(c, "vhist")
        var p = pos
        val finished = isFinished(pos, dur)
        if (finished) p = 0L
        if (p == NEXT_UP) p = 0L // a real position of 1 ms is "not started", never the marker
        if (p > 30000L) clearSiblings(l, ch)
        val e = l.firstOrNull { it.id == ch.id }
        val now = System.currentTimeMillis()
        if (e != null) {
            e.pos = p
            e.dur = dur
            e.at = now
            // Saved before 2.1.4 without its episode list: take the new details, so Previous / Next Episode and
            // auto-next work the next time it is started from Continue Watching.
            if (ch.raw.contains("\"eps\"") && !e.raw.contains("\"eps\"")) e.raw = ch.raw
        } else {
            l.add(Entry(ch.id, ch.name, ch.cmd, ch.logo, ch.info, ch.genreId, p, dur, now, ch.raw))
        }
        write(c, "vhist", l.sortedByDescending { it.at }.take(60))
        return finished
    }

    /** After an episode finishes: put the next one in Continue Watching (unless it already has progress). */
    fun markNextUp(c: Context, next: Channel) {
        val l = read(c, "vhist")
        val e = l.firstOrNull { it.id == next.id }
        if (e != null && e.pos > 30000L) return
        clearSiblings(l, next)
        val now = System.currentTimeMillis()
        if (e != null) { e.pos = NEXT_UP; e.at = now }
        else l.add(Entry(next.id, next.name, next.cmd, next.logo, next.info, next.genreId, NEXT_UP, 0L, now, next.raw))
        write(c, "vhist", l.sortedByDescending { it.at }.take(60))
    }

    fun resumePos(c: Context, id: String): Long {
        val e = read(c, "vhist").firstOrNull { it.id == id } ?: return 0L
        return if (e.pos > 30000L) e.pos else 0L
    }

    /** Takes a movie off "Continue Watching" but keeps it in history. */
    fun clearProgress(c: Context, id: String) {
        val l = read(c, "vhist")
        val e = l.firstOrNull { it.id == id } ?: return
        // An "up next" episode was never watched: drop it rather than move it to Recently Watched.
        if (e.pos == NEXT_UP) { write(c, "vhist", l.filterNot { it.id == id }); return }
        e.pos = 0L
        write(c, "vhist", l)
    }

    /** Removes a movie from history (and so from Continue Watching too). */
    fun removeHistory(c: Context, id: String) {
        write(c, "vhist", read(c, "vhist").filterNot { it.id == id })
    }

    fun favorites(c: Context): List<Entry> = read(c, "vfav")
    fun isFav(c: Context, id: String): Boolean = read(c, "vfav").any { it.id == id }

    /** Returns true if the movie is now a favorite. */
    fun toggleFav(c: Context, ch: Channel): Boolean {
        val l = read(c, "vfav")
        val had = l.any { it.id == ch.id }
        if (had) {
            write(c, "vfav", l.filterNot { it.id == ch.id })
        } else {
            l.add(0, Entry(ch.id, ch.name, ch.cmd, ch.logo, ch.info, ch.genreId, 0L, 0L, System.currentTimeMillis(), ch.raw))
            write(c, "vfav", l)
        }
        return !had
    }
}
