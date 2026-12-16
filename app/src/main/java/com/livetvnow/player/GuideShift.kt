package com.livetvnow.player

import java.util.TimeZone

/**
 * Regional channels that the provider gives the Eastern (Toronto) guide. Seen in the IPGuys channel list: CBC/CTV/
 * GLOBAL VANCOUVER, CALGARY, HALIFAX... all carry the same guide ID (xmltv_id) as the Toronto feed, and the portal's
 * own time correction is 0, so every box shows their shows at Toronto times. A channel whose name says where it is,
 * and whose guide ID is shared with a channel that has no other region in its name (or an Eastern one), gets its guide
 * moved to when it really airs there: same clock time, in its own time zone (daylight saving included).
 * Channels with their own guide ID are left alone.
 */
object GuideShift {
    /** Settings > Channels > Regional Guide Times (On by default). */
    @Volatile var enabled = true

    private const val EASTERN = "America/Toronto"

    // Whole words in the channel name -> time zone. Eastern cities are listed so they count as "Eastern".
    private val places: List<Pair<String, String>> = listOf(
        "st johns" to "America/St_Johns", "st. johns" to "America/St_Johns", "st john's" to "America/St_Johns",
        "stjohns" to "America/St_Johns", "newfoundland" to "America/St_Johns",
        "halifax" to "America/Halifax", "fredericton" to "America/Halifax", "charlottetown" to "America/Halifax",
        "moncton" to "America/Halifax", "atlantic" to "America/Halifax", "new brunswick" to "America/Halifax",
        "nova scotia" to "America/Halifax", "pei" to "America/Halifax",
        "regina" to "America/Regina", "saskatoon" to "America/Regina", "saskatchewan" to "America/Regina",
        "winnipeg" to "America/Winnipeg", "manitoba" to "America/Winnipeg", "chicago" to "America/Chicago",
        "dallas" to "America/Chicago", "houston" to "America/Chicago", "green bay" to "America/Chicago",
        "minneapolis" to "America/Chicago", "milwaukee" to "America/Chicago", "st louis" to "America/Chicago",
        "st. louis" to "America/Chicago", "kansas city" to "America/Chicago", "new orleans" to "America/Chicago",
        "nashville" to "America/Chicago", "austin" to "America/Chicago", "san antonio" to "America/Chicago",
        "oklahoma" to "America/Chicago", "memphis" to "America/Chicago",
        "calgary" to "America/Edmonton", "edmonton" to "America/Edmonton", "alberta" to "America/Edmonton",
        "yellowknife" to "America/Edmonton", "lethbridge" to "America/Edmonton", "denver" to "America/Denver",
        "salt lake" to "America/Denver", "boise" to "America/Denver", "albuquerque" to "America/Denver",
        "phoenix" to "America/Phoenix",
        "vancouver" to "America/Vancouver", "bc" to "America/Vancouver", "british columbia" to "America/Vancouver",
        "kelowna" to "America/Vancouver", "seattle" to "America/Los_Angeles", "portland" to "America/Los_Angeles",
        "los angeles" to "America/Los_Angeles", "san francisco" to "America/Los_Angeles",
        "sacramento" to "America/Los_Angeles", "san diego" to "America/Los_Angeles", "las vegas" to "America/Los_Angeles",
        "pacific" to "America/Los_Angeles",
        "toronto" to EASTERN, "montreal" to EASTERN, "ottawa" to EASTERN, "quebec" to EASTERN, "new york" to EASTERN,
        "boston" to EASTERN, "atlanta" to EASTERN, "detroit" to EASTERN, "buffalo" to EASTERN, "baltimore" to EASTERN,
        "cleveland" to EASTERN, "cincinnati" to EASTERN, "cinncinnatti" to EASTERN, "philadelphia" to EASTERN,
        "washington" to EASTERN, "miami" to EASTERN, "tampa" to EASTERN, "orlando" to EASTERN, "pittsburgh" to EASTERN,
        "charlotte" to EASTERN, "east" to EASTERN, "eastern" to EASTERN
    )

    // Longest place names first ("st johns" before "johns", "green bay" before anything shorter). Sorted once, not per channel.
    private val sortedPlaces: List<Pair<String, String>> = places.sortedByDescending { it.first.length }
    private val notWord = Regex("[^a-z0-9.' ]")
    private val spaces = Regex(" +")

    /** Time zone named in a channel name, or null when it names no place. */
    fun zoneOf(name: String): String? {
        val n = " " + name.lowercase(java.util.Locale.ROOT).replace(notWord, " ").replace(spaces, " ") + " "
        for ((w, z) in sortedPlaces) if (n.contains(" $w ")) return z
        return null
    }

    private var forList: List<Channel>? = null
    private var zones: Map<String, String> = emptyMap() // channel id -> its own time zone (only channels that get moved)

    @Synchronized private fun ensure() {
        val list = Store.channels
        if (list === forList) return
        val byGuide = HashMap<String, ArrayList<Channel>>()
        for (ch in list) if (!ch.vod && ch.xmltvId.isNotBlank()) byGuide.getOrPut(ch.xmltvId) { ArrayList() }.add(ch)
        val out = HashMap<String, String>()
        for ((_, chs) in byGuide) {
            if (chs.size < 2) continue // its own guide: trusted as it is
            // The shared guide counts as Eastern when one of its channels names no region, or an Eastern one.
            val eastern = chs.any { val z = zoneOf(it.name); z == null || z == EASTERN }
            if (!eastern) continue
            for (ch in chs) {
                val z = zoneOf(ch.name) ?: continue
                if (z != EASTERN) out[ch.id] = z
            }
        }
        zones = out
        forList = list
    }

    /** Seconds to add to a guide time on this channel at that moment (0 when it isn't moved). */
    fun shiftAt(chId: String, t: Long): Long {
        if (!enabled) return 0
        ensure()
        val z = zones[chId] ?: return 0
        val ms = t * 1000
        return (TimeZone.getTimeZone(EASTERN).getOffset(ms) - TimeZone.getTimeZone(z).getOffset(ms)) / 1000L
    }

    /** The channel's programs moved to when they really air (unchanged for channels that aren't moved). */
    fun apply(chId: String, l: List<Program>): List<Program> {
        if (!enabled || l.isEmpty()) return l
        ensure()
        if (!zones.containsKey(chId)) return l
        return l.map { p -> val d = shiftAt(chId, p.start); p.copy(start = p.start + d, stop = p.stop + d) }
    }

    fun applyAll(m: Map<String, List<Program>>): Map<String, List<Program>> {
        if (!enabled) return m
        ensure()
        if (zones.isEmpty()) return m
        val out = HashMap<String, List<Program>>(m.size)
        for ((k, v) in m) out[k] = if (zones.containsKey(k)) apply(k, v) else v
        return out
    }

    /**
     * Catch-up on a moved channel: the portal records by its own (Eastern) guide slots, so the show that really aired
     * at p.start is in the slot that the portal lists at p.start. That slot's program (as moved here, it starts at
     * p.start + shift) is the one to ask the portal for. Unmoved channels: p itself.
     */
    fun archiveTarget(chId: String, p: Program): Program {
        val d = shiftAt(chId, p.start)
        if (d == 0L) return p
        val want = p.start + d
        return Store.progs(chId).firstOrNull { it.start == want && it.id.isNotBlank() } ?: p
    }

    /** Channels being moved, for Settings > Channels > Regional Guide Times: name and hours. */
    fun moved(): List<Pair<Channel, Long>> {
        ensure()
        val now = System.currentTimeMillis() / 1000
        val z = zones
        val wasOn = enabled
        enabled = true
        val l = Store.channels.filter { z.containsKey(it.id) }.map { it to shiftAt(it.id, now) }
        enabled = wasOn
        return l
    }
}
