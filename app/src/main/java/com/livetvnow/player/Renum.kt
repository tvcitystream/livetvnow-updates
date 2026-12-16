package com.livetvnow.player

import android.content.Context

/**
 * Channel numbers as the customer sees them. Customize Groups > Renumber Channels gives a group its own numbers
 * (start number, then in the group's order); every other channel keeps the provider's number. The provider's number
 * itself is never changed or saved over, so Original Numbers always brings it back.
 */
object Num {
    /** Goes up whenever groups are saved, so the numbers are worked out again. */
    @Volatile var ver = 0
    private var forList: List<Channel>? = null
    private var forVer = -1
    private var nums: Map<String, Int> = emptyMap()
    private var dupIds: Set<String> = emptySet()

    private fun ensure(c: Context) {
        val list = Store.channels
        if (list === forList && ver == forVer) return
        val v = ver
        val cu = Cust(c, "l")
        val m = HashMap<String, Int>()
        for ((g, start) in cu.renum) {
            val chs = cu.arrange(g, list.filter { !it.vod && cu.groupOf(it) == g })
            chs.forEachIndexed { i, ch -> m[ch.id] = start + i }
        }
        // A renumbered channel whose number another (visible) channel also has gets "(Custom)" beside its name.
        val dup = HashSet<String>()
        if (m.isNotEmpty()) {
            val count = HashMap<Int, Int>()
            for (ch in list) {
                if (ch.vod || cu.isHidden(cu.groupOf(ch))) continue
                val n = m[ch.id] ?: ch.number
                count[n] = (count[n] ?: 0) + 1
            }
            for ((id, n) in m) if ((count[n] ?: 0) > 1) dup.add(id)
        }
        nums = m
        dupIds = dup
        forList = list
        forVer = v
    }

    /** The number shown for a channel (its group's own number if renumbered, otherwise the provider's). */
    fun of(c: Context, ch: Channel): Int {
        if (ch.vod) return ch.number
        ensure(c)
        return nums[ch.id] ?: ch.number
    }

    /** True when any group has its own numbers. */
    fun active(c: Context): Boolean { ensure(c); return nums.isNotEmpty() }

    /** "  (Custom)" for a renumbered channel that shares its number with another channel, else "". */
    fun tag(c: Context, ch: Channel): String {
        if (ch.vod) return ""
        ensure(c)
        return if (dupIds.contains(ch.id)) "  (Custom)" else ""
    }

    /** Channel name with the (Custom) tag when needed. */
    fun name(c: Context, ch: Channel): String = ch.name + tag(c, ch)

    /** Visible live channels showing number n (more than one when a renumbered group overlaps the provider's numbers). */
    fun matches(c: Context, n: Int): List<Channel> {
        val cu = Cust(c, "l")
        return Store.channels.filter { !it.vod && of(c, it) == n && !cu.isHidden(cu.groupOf(it)) }
    }

    /**
     * Number typed on the remote: one channel goes straight there; two or more sharing the number get a small box
     * to pick from ("1   ESPN  (Custom)" / "1   CBC"). None: onNone.
     */
    fun pick(act: androidx.appcompat.app.AppCompatActivity, n: Int, prefer: List<Channel>, onNone: () -> Unit, go: (Channel) -> Unit) {
        val l = matches(act, n)
        when {
            l.isEmpty() -> onNone()
            l.size == 1 -> go(l[0])
            // The provider's own repeated numbers (no renumbered group involved): as before, the one in the list you're in.
            l.none { nums.containsKey(it.id) } -> {
                val ids = prefer.map { it.id }.toHashSet()
                go(l.firstOrNull { it.id in ids } ?: l[0])
            }
            else -> TvDialog(act)
                .setTitle("Channel $n")
                .setItems(l.map { n.toString() + "   " + name(act, it) }.toTypedArray()) { _, w -> go(l[w]) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }
}
