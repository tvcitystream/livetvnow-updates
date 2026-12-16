package com.livetvnow.player

import kotlinx.coroutines.sync.withLock
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Genre(val id: String, val title: String)
data class Channel(
    val id: String,
    val number: Int,
    val name: String,
    val cmd: String,
    val logo: String,
    val genreId: String,
    val archiveDays: Int = 0,
    val vod: Boolean = false,
    val info: String = "",
    val raw: String = "",
    /** The guide this channel uses (xmltv_id); regional channels sharing the Eastern guide are found by it. */
    val xmltvId: String = ""
)
data class Program(
    val title: String,
    val start: Long,
    val stop: Long,
    val id: String = "",
    val realId: String = "",
    val desc: String = ""
)

object Store {
    /** A live player passed between the full screen and the TV guide preview so the picture never restarts. */
    @Volatile var handoff: Pair<androidx.media3.exoplayer.ExoPlayer, String>? = null

    /** Whichever screen is on top right now, so a portal message can pop up wherever the customer happens to be. */
    @Volatile var topActivity: android.app.Activity? = null

    @Volatile var prevId: String = ""
    /** The list (group) the previous channel was in, so Previous Channel can go back to that group. */
    @Volatile var prevList: List<Channel> = emptyList()
    var api: Stalker? = null
    var channels: List<Channel> = emptyList()
    var genres: List<Genre> = emptyList()
    var vodCats: List<Genre> = emptyList()
    val epg = HashMap<String, List<Program>>()
    var epgAt = 0L
    var cacheAt = 0L
    var playlist: List<Channel> = emptyList()
    var playIndex = 0
    var pendingArchive: Program? = null
    var seriesItem: Channel? = null

    /** Past programs (catch-up history) per channel, loaded day by day while scrolling back in the guide. */
    val past = HashMap<String, List<Program>>()
    val pastLoaded = HashSet<String>()
    private val mergedCache = HashMap<String, Triple<List<Program>?, List<Program>?, List<Program>>>()

    /** Guide programs for a channel: catch-up history plus the normal guide, sorted, no overlaps. */
    fun progs(id: String): List<Program> {
        val cur = epg[id]
        val old = past[id]
        if (old == null) return cur ?: emptyList()
        val c = mergedCache[id]
        if (c != null && c.first === cur && c.second === old) return c.third
        val all = (old + (cur ?: emptyList())).sortedBy { it.start }
        val out = ArrayList<Program>()
        for (p in all) {
            val last = out.lastOrNull()
            if (last != null && p.start < last.stop) {
                // Same slot from both sources: keep the one with an id (needed to play catch-up).
                if (last.id.isEmpty() && p.id.isNotEmpty() && p.start == last.start) out[out.size - 1] = p
                continue
            }
            out.add(p)
        }
        mergedCache[id] = Triple(cur, old, out)
        return out
    }

    fun addPast(id: String, l0: List<Program>) {
        val now = System.currentTimeMillis() / 1000
        val l = GuideShift.apply(id, l0)
        val keep = (past[id] ?: emptyList()) + l.filter { it.start < now }
        past[id] = keep.distinctBy { it.start }.sortedBy { it.start }
    }

    // ----- Per-channel guide fill-in (get_short_epg), the standard Stalker client method -----
    // The full guide (get_epg_info) is loaded once. Any channel it can't answer "what's on now" for
    // (missing, empty, or only future shows) gets its own short guide as it appears on screen, merged in.
    @Volatile var shortOnly = false
    /** The full guide has finished loading (or failed) for the current profile; fill-ins wait for it so they never race it. */
    @Volatile private var bulkFor: Stalker? = null
    private var shortFor: Stalker? = null
    private val shortAsked = java.util.Collections.synchronizedSet(HashSet<String>())
    private val shortQueue = java.util.concurrent.LinkedBlockingDeque<String>()
    private val mainH = android.os.Handler(android.os.Looper.getMainLooper())
    private var shortWorker: Thread? = null
    /** Screens that show the guide refresh themselves when a channel's guide arrives. */
    val guideListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private var notifyPending = false

    /** Asks for this channel's short guide when the full guide has nothing on now for it (newest request first, one at a time). */
    /** When a channel's short guide last came back empty (channel id -> time): asked again after a minute, like STBEmu asks again when you come back to it. */
    private val shortEmptyAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun wantShort(id: String) {
        val a0 = api ?: return
        if (id.isEmpty() || bulkFor !== a0) return
        synchronized(this) {
            if (shortFor !== a0) { shortFor = a0; shortAsked.clear(); shortQueue.clear(); shortEmptyAt.clear() }
        }
        val now = System.currentTimeMillis() / 1000
        if (epg[id]?.any { it.start <= now && it.stop > now } == true) return
        if (!shortAsked.add(id)) {
            // Came back empty a minute or more ago and it's on screen again: ask once more.
            val t = shortEmptyAt[id] ?: return
            if (System.currentTimeMillis() - t < 60_000L) return
            shortEmptyAt.remove(id)
        }
        // Newest first: the channel you're looking at now is always next.
        shortQueue.remove(id)
        shortQueue.offerFirst(id)
        synchronized(this) {
            if (shortWorker?.isAlive == true) return
            shortWorker = Thread {
                while (true) {
                    val cid = shortQueue.pollFirst(30, java.util.concurrent.TimeUnit.SECONDS) ?: break
                    val a = api ?: break
                    val l = try { a.shortEpg(cid) } catch (e: Stalker.RateLimited) {
                        shortAsked.remove(cid); Thread.sleep(e.waitSec * 1000L); continue
                    } catch (e: Exception) { emptyList() }
                    try { Thread.sleep(150) } catch (e: InterruptedException) { }
                    if (l.isEmpty()) { shortEmptyAt[cid] = System.currentTimeMillis(); continue }
                    val ls = GuideShift.apply(cid, l)
                    mainH.post {
                        if (api !== a) return@post
                        // Full-guide shows win when both have the same start time.
                        val have = epg[cid] ?: emptyList()
                        epg[cid] = (have + ls).distinctBy { it.start }.sortedBy { it.start }
                        if (!notifyPending) {
                            notifyPending = true
                            mainH.postDelayed({ notifyPending = false; for (f in guideListeners) f() }, 400)
                        }
                    }
                }
            }.also { it.isDaemon = true; it.start() }
        }
    }

    fun nowNext(ch: Channel): Pair<Program?, Program?> {
        val list = epg[ch.id] ?: return Pair(null, null)
        val now = System.currentTimeMillis() / 1000
        val i = list.indexOfFirst { it.start <= now && it.stop > now }
        if (i >= 0) return Pair(list[i], list.getOrNull(i + 1))
        return Pair(null, list.firstOrNull { it.start > now })
    }

    /** One full-guide download at a time: a second screen asking waits for it instead of downloading it again. */
    private val epgLock = kotlinx.coroutines.sync.Mutex()
    /** When the full guide last came back unusable, and for which connection (see refreshEpg). */
    @Volatile private var epgFailAt = 0L
    @Volatile private var epgFailFor: Stalker? = null

    suspend fun refreshEpg(ctx: Context, force: Boolean = false) = epgLock.withLock {
        if (!force && epg.isNotEmpty() && System.currentTimeMillis() - epgAt < 6 * 3600 * 1000L) { bulkFor = api; return@withLock }
        val a = api ?: return@withLock
        // The full guide was unusable for this portal less than an hour ago: don't download it again
        // (it can be several MB); the channel-by-channel guide covers the screen meanwhile.
        if (!force && epgFailFor === a && System.currentTimeMillis() - epgFailAt < 3600 * 1000L) { bulkFor = a; return@withLock }
        try { refreshEpgNow(ctx, a) } finally { bulkFor = a }
    }

    private suspend fun refreshEpgNow(ctx: Context, a: Stalker) {
        val m = withContext(Dispatchers.IO) {
            try { a.epg() } catch (e: Exception) { null }
        }
        shortOnly = m == null || m.isEmpty()
        if (m == null || m.isEmpty()) { epgFailFor = a; epgFailAt = System.currentTimeMillis() } else epgFailFor = null
        if (m != null && m.isNotEmpty()) {
            epg.clear()
            epg.putAll(GuideShift.applyAll(m))
            Reminders.sync(ctx, true) // every-airing reminders for the new guide
            shortAsked.clear()
            epgAt = System.currentTimeMillis()
            val snap = HashMap(epg)
            val at = epgAt
            withContext(Dispatchers.IO) { Cache.saveEpg(ctx, snap, at) }
        }
    }

    /** Refreshes the channel list in the background when the saved copy is older than 6 hours. */
    suspend fun maybeRefreshChannels(ctx: Context): Boolean {
        if (System.currentTimeMillis() - cacheAt < 6 * 3600 * 1000L) return false
        val a = api ?: return false
        return withContext(Dispatchers.IO) {
            try {
                if (!a.ensure()) return@withContext false
                val g = a.genres()
                val ch = a.channels()
                if (ch.isEmpty()) return@withContext false
                genres = g
                channels = ch
                Prefs.setCensored(ctx, a.censoredIds)
                Prefs.setPortalPin(ctx, a.parentPassword)
                Cache.save(ctx)
                true
            } catch (e: Exception) {
                false
            }
        }
    }
}
