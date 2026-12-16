package com.livetvnow.player

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** "Remind me" for future programs. Alarm fires 1 minute before; the app also checks while it is open. */
object Reminders {
    /**
     * progId/progRealId/stop/archiveDays are what's needed to catch up on a missed show later (archiveLink needs
     * the portal's program id; archiveDays is the channel's catch-up length, captured when the reminder was set, so
     * a missed entry knows how long it stays worth showing even if the channel later drops off the list).
     */
    class R(
        val chId: String, val chName: String, val title: String, val start: Long,
        val stop: Long = 0L, val progId: String = "", val progRealId: String = "", val archiveDays: Int = 0
    )

    private const val SEP = "\u0001"
    private fun sp(c: Context) = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)
    private fun enc(r: R) = listOf(r.chId, r.chName, r.title, r.start.toString(), r.stop.toString(), r.progId, r.progRealId, r.archiveDays.toString()).joinToString(SEP)
    private fun dec(s: String): R? {
        val p = s.split(SEP)
        if (p.size < 4) return null
        return R(
            p[0], p[1], p[2], p[3].toLongOrNull() ?: 0L,
            p.getOrNull(4)?.toLongOrNull() ?: 0L, p.getOrNull(5) ?: "", p.getOrNull(6) ?: "", p.getOrNull(7)?.toIntOrNull() ?: 0
        )
    }
    private fun code(chId: String, start: Long) = (chId + "|" + start).hashCode()

    fun all(c: Context): List<R> = (sp(c).getStringSet("rem", emptySet()) ?: emptySet()).mapNotNull { dec(it) }

    private fun save(c: Context, list: List<R>) {
        sp(c).edit().putStringSet("rem", list.map { enc(it) }.toSet()).apply()
    }

    // ----- Missed: a reminder whose time passed, kept only as long as the channel's own catch-up still has it -----

    fun missed(c: Context): List<R> {
        val now = System.currentTimeMillis() / 1000
        val raw = (sp(c).getStringSet("rem_missed", emptySet()) ?: emptySet()).mapNotNull { dec(it) }
        val keep = raw.filter { it.start + it.archiveDays * 86400L >= now }
        if (keep.size != raw.size) sp(c).edit().putStringSet("rem_missed", keep.map { enc(it) }.toSet()).apply()
        return keep.sortedByDescending { it.start }
    }

    private fun addMissed(c: Context, r: R) {
        if (r.archiveDays <= 0 || r.progId.isBlank() && r.progRealId.isBlank()) return
        val l = missed(c).filterNot { it.chId == r.chId && it.start == r.start }.toMutableList()
        l.add(r)
        sp(c).edit().putStringSet("rem_missed", l.map { enc(it) }.toSet()).apply()
    }

    /** Called from ReminderReceiver (a different class) when an alarm fires with the app closed. */
    fun addMissedFromReceiver(c: Context, r: R) = addMissed(c, r)

    fun removeMissed(c: Context, chId: String, start: Long) {
        val l = missed(c).filterNot { it.chId == chId && it.start == start }
        sp(c).edit().putStringSet("rem_missed", l.map { enc(it) }.toSet()).apply()
    }

    fun keys(c: Context): Set<String> = all(c).map { it.chId + "|" + it.start }.toSet()
    fun has(c: Context, chId: String, start: Long): Boolean = all(c).any { it.chId == chId && it.start == start }

    fun add(c: Context, r: R) {
        // Locked: the every-airing check adds from its background thread while you may be adding or deleting here.
        synchronized(this) {
            val l = all(c).filterNot { it.chId == r.chId && it.start == r.start }.toMutableList()
            l.add(r)
            save(c, l)
        }
        try {
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val i = Intent(c, ReminderReceiver::class.java)
                .putExtra("ch", r.chId).putExtra("chName", r.chName)
                .putExtra("title", r.title).putExtra("start", r.start)
                .putExtra("stop", r.stop).putExtra("progId", r.progId).putExtra("progRealId", r.progRealId)
                .putExtra("archiveDays", r.archiveDays)
            val pi = PendingIntent.getBroadcast(
                c, code(r.chId, r.start), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val at = maxOf(System.currentTimeMillis() + 2000, (r.start - 60) * 1000)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: Exception) {
        }
    }

    // ----- Every airing: a show remembered by its title (this channel or any channel) -----
    // The portals send no series ID, so a show is matched by its title with episode tags and punctuation removed.
    class Rule(val key: String, val title: String, val chId: String, val chName: String)

    /** "The Simpsons S35E04 (New)" -> "simpsons". */
    fun norm(t: String): String {
        var s = t.lowercase(java.util.Locale.ROOT)
        s = s.replace(Regex("\\(\\s*(new|live|hd|uhd|4k|repeat|rerun|r)\\s*\\)"), " ")
        s = s.replace(Regex("\\bs\\d{1,2}\\s*e\\d{1,3}\\b"), " ").replace(Regex("\\bseason\\s*\\d+\\b"), " ").replace(Regex("\\bep(isode)?\\.?\\s*\\d+\\b"), " ")
        s = s.replace(Regex("[^a-z0-9 ]"), " ").replace(Regex(" +"), " ").trim()
        if (s.startsWith("the ")) s = s.substring(4)
        return s
    }

    fun rules(c: Context): List<Rule> = try {
        val a = org.json.JSONArray(sp(c).getString("rem_rules", "[]") ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { o -> Rule(o.optString("k"), o.optString("t"), o.optString("c"), o.optString("n")) }
        }.filter { it.key.isNotBlank() }
    } catch (e: Exception) { emptyList() }

    private fun saveRules(c: Context, l: List<Rule>) {
        val a = org.json.JSONArray()
        for (r in l) a.put(org.json.JSONObject().put("k", r.key).put("t", r.title).put("c", r.chId).put("n", r.chName))
        sp(c).edit().putString("rem_rules", a.toString()).apply()
    }

    fun ruleKey(r: Rule) = r.key + "|" + r.chId

    /** Remind for every airing of this show: on [ch] only, or on any channel when [anyChannel]. */
    fun addRule(c: Context, title: String, ch: Channel, anyChannel: Boolean) {
        val r = Rule(norm(title), title, if (anyChannel) "" else ch.id, if (anyChannel) "" else ch.name)
        if (r.key.isBlank()) return
        saveRules(c, rules(c).filterNot { ruleKey(it) == ruleKey(r) } + r)
        lastSync = 0L
        sync(c)
    }

    fun removeRule(c: Context, r: Rule) {
        saveRules(c, rules(c).filterNot { ruleKey(it) == ruleKey(r) })
    }

    /** Airings the customer deleted one by one: not added back by an every-airing rule. */
    private fun skipped(c: Context): Set<String> = sp(c).getStringSet("rem_skip", emptySet()) ?: emptySet()

    @Volatile private var lastSync = 0L

    /** One background thread for the every-airing check, so it never slows the screen. */
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "reminder-check").also { it.isDaemon = true } }

    /**
     * Adds a reminder for every upcoming airing in the guide that matches an every-airing rule (at most every 30
     * seconds; [force] always). Runs in the background, only when the full guide loads, when the Reminders page
     * opens and when a new every-airing reminder is set. [done] runs on the screen's thread afterwards.
     */
    fun sync(c: Context, force: Boolean = false, done: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSync < 30000L) return
        lastSync = now
        val app = c.applicationContext
        val rs = rules(app)
        if (rs.isEmpty()) return
        // Copied here (on the screen's thread, quick: references only); the matching runs in the background.
        val byId = Store.channels.associateBy { it.id }
        val epg = HashMap(Store.epg)
        worker.execute {
            try {
                val nowS = System.currentTimeMillis() / 1000
                val have = keys(app)
                val skip = skipped(app)
                var added = 0
                for ((cid, list) in epg) {
                    val ch = byId[cid] ?: continue
                    val chRules = rs.filter { it.chId.isEmpty() || it.chId == cid }
                    if (chRules.isEmpty()) continue
                    for (p in list) {
                        if (p.start <= nowS) continue
                        val k = cid + "|" + p.start
                        if (k in have || k in skip) continue
                        val n = norm(p.title)
                        if (chRules.any { it.key == n }) {
                            add(app, R(cid, ch.name, p.title, p.start, p.stop, p.id, p.realId, ch.archiveDays)); added++
                        }
                    }
                }
                if (done != null && added > 0) android.os.Handler(android.os.Looper.getMainLooper()).post(done)
            } catch (e: Exception) {
            }
        }
    }

    /** Returns true if the reminder existed. */
    fun remove(c: Context, chId: String, start: Long): Boolean {
        val had = synchronized(this) {
            val l = all(c)
            val n = l.filterNot { it.chId == chId && it.start == start }
            if (n.size != l.size) save(c, n)
            n.size != l.size
        }
        // Deleted before it aired: an every-airing rule must not add it back (old entries are dropped as they pass).
        if (had && start * 1000 > System.currentTimeMillis()) {
            val nowS = System.currentTimeMillis() / 1000
            val sk = skipped(c).filter { it.substringAfterLast('|').toLongOrNull()?.let { t -> t > nowS } == true }.toMutableSet()
            sk.add(chId + "|" + start)
            sp(c).edit().putStringSet("rem_skip", sk).apply()
        }
        try {
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(
                c, code(chId, start), Intent(c, ReminderReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            am.cancel(pi)
        } catch (e: Exception) {
        }
        return had
    }

    private fun popDue(c: Context): List<R> {
        val now = System.currentTimeMillis()
        val due = ArrayList<R>()
        for (r in all(c)) {
            if (r.start * 1000 - now <= 60000L) {
                remove(c, r.chId, r.start)
                addMissed(c, r)
                if (r.start * 1000 > now - 15 * 60 * 1000L) due.add(r)
            }
        }
        return due
    }

    /** "Today 8:00 PM", "Tomorrow 9:30 AM", "Sat Dec 13  7:00 PM". start is in seconds. */
    fun whenText(start: Long): String {
        val cal = java.util.Calendar.getInstance()
        val today = cal.get(java.util.Calendar.DAY_OF_YEAR) to cal.get(java.util.Calendar.YEAR)
        cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        val tomorrow = cal.get(java.util.Calendar.DAY_OF_YEAR) to cal.get(java.util.Calendar.YEAR)
        cal.timeInMillis = start * 1000
        val day = cal.get(java.util.Calendar.DAY_OF_YEAR) to cal.get(java.util.Calendar.YEAR)
        val d = when (day) {
            today -> "Today"
            tomorrow -> "Tomorrow"
            else -> java.text.SimpleDateFormat("EEE MMM d", java.util.Locale.getDefault()).format(java.util.Date(start * 1000))
        }
        return d + "  " + Ui.fmtTime(start)
    }

    /** Remind Me: this airing only, or every airing of the show (on this channel, or on any channel). */
    /** Shown under the every-airing choices and at the top of the Reminders page. */
    const val RULE_NOTE = "Recurring reminders are checked each time the guide updates. Adding many may slow the app slightly."

    fun askRemind(act: AppCompatActivity, ch: Channel, p: Program, after: () -> Unit) {
        val d = TvDialog(act)
            .setTitle("Remind Me: " + p.title)
            .setItems(arrayOf(
                "This Airing Only   (" + whenText(p.start) + ")",
                "Every Airing on " + ch.name,
                "Every Airing on Any Channel"
            )) { _, w ->
                add(act, R(ch.id, ch.name, p.title, p.start, p.stop, p.id, p.realId, ch.archiveDays))
                if (w > 0) addRule(act, p.title, ch, w == 2)
                android.widget.Toast.makeText(act,
                    if (w == 0) "Reminder set for " + Ui.fmtTime(p.start) else "You'll be reminded every time it's on",
                    android.widget.Toast.LENGTH_SHORT).show()
                after()
            }
            .setNegativeButton("Cancel", null)
            .create()
        d.setOnShowListener {
            // The note sits under the choices (not selectable), so the choices keep their places.
            d.listView?.let { lv ->
                val note = android.widget.TextView(act)
                note.text = RULE_NOTE
                note.setTextColor(Ui.MUTED)
                note.textSize = 13f
                val px = (act.resources.displayMetrics.density * 20).toInt()
                note.setPadding(px, px / 2, px, px / 4)
                lv.addFooterView(note, null, false)
            }
        }
        d.show()
    }

    /** Rebuilds the Program a missed reminder was set for, so catch-up can be opened on it. */
    fun program(r: R): Program = Program(r.title, r.start, r.stop, r.progId, r.progRealId)

    /** Starting Now: a small corner banner, not a popup, so whatever's playing stays fully visible behind it.
     * Watch jumps to the channel; Dismiss, or 15 seconds with no answer, just closes it. More than one at once
     * stack downward instead of overlapping. */
    fun showDue(act: AppCompatActivity, onWatch: () -> Unit) {
        for (r in popDue(act)) showBanner(act, r, onWatch)
    }

    private const val BANNER_TAG = "reminder_banner"

    private fun showBanner(act: AppCompatActivity, r: R, onWatch: () -> Unit) {
        val root = act.findViewById<android.widget.FrameLayout>(android.R.id.content) ?: return
        val card = android.widget.LinearLayout(act)
        card.orientation = android.widget.LinearLayout.VERTICAL
        card.tag = BANNER_TAG
        val bg = android.graphics.drawable.GradientDrawable()
        bg.cornerRadius = act.dp(10).toFloat()
        bg.setColor(Ui.alpha(Ui.PANEL, 0xF2))
        bg.setStroke(act.dp(2), Ui.ACCENT)
        card.background = bg
        card.elevation = act.dp(6).toFloat()
        card.setPadding(act.dp(16), act.dp(12), act.dp(16), act.dp(12))
        val title = android.widget.TextView(act)
        title.text = "Starting Now"
        title.setTextColor(Ui.ACCENT)
        title.textSize = 14f
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        card.addView(title)
        val sub = android.widget.TextView(act)
        sub.text = r.title + "\n" + r.chName + "   " + Ui.fmtTime(r.start)
        sub.setTextColor(Ui.WHITE)
        sub.textSize = 15f
        sub.setPadding(0, act.dp(4), 0, act.dp(10))
        card.addView(sub)
        val row = android.widget.LinearLayout(act)
        row.orientation = android.widget.LinearLayout.HORIZONTAL
        var remove: () -> Unit = {}
        val watchBtn = btn(act, "Watch") {
            remove()
            val i = Store.channels.indexOfFirst { it.id == r.chId }
            if (i >= 0) {
                Store.playlist = Store.channels
                Store.playIndex = i
                onWatch()
            }
        }
        val dismissBtn = btn(act, "Dismiss") { remove() }
        row.addView(watchBtn, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { it.marginEnd = act.dp(8) })
        row.addView(dismissBtn, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row)
        var stacked = 0
        for (i in 0 until root.childCount) if (root.getChildAt(i).tag == BANNER_TAG) stacked++
        val lp = android.widget.FrameLayout.LayoutParams(act.dp(300), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = android.view.Gravity.TOP or android.view.Gravity.END
        lp.topMargin = act.dp(24) + stacked * act.dp(112)
        lp.marginEnd = act.dp(24)
        root.addView(card, lp)
        // Stays until Watch or Dismiss is pressed - no timer to clear it on its own.
        remove = {
            (card.parent as? android.view.ViewGroup)?.removeView(card)
        }
    }
}
