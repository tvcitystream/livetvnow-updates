package com.livetvnow.player

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Remind button on the main screen: a full page of reminders in time order. Tick box beside each one (Delete
 * Selected appears while any are ticked), OK on a reminder watches its channel, hold OK deletes it. Find a Program
 * opens the guide search to set new ones; Clear All asks first.
 */
class ReminderActivity : AppCompatActivity() {
    /** Lists keep the highlight in the middle while scrolling (TiviMate style). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        Center.after(this, event)
        return super.dispatchKeyEvent(event)
    }

    private lateinit var list: LinearLayout
    private lateinit var empty: TextView
    private lateinit var count: TextView
    private lateinit var delSel: TextView
    private val ticked = HashSet<String>()
    private var shownKeys: Set<String> = emptySet()

    private fun key(r: Reminders.R) = r.chId + "|" + r.start

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)
        if (Store.api == null) { finish(); return }

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = Ui.bg()

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(24), dp(16), dp(24), dp(8))
        val ttl = TextView(this)
        ttl.text = "Reminders"
        ttl.setTextColor(Ui.WHITE)
        ttl.textSize = 24f
        ttl.setTypeface(null, Typeface.BOLD)
        top.addView(ttl)
        count = TextView(this)
        count.setTextColor(Ui.MUTED)
        count.textSize = 16f
        top.addView(count, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { it.marginStart = dp(12) })
        val bl = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginStart = dp(8) } }
        top.addView(btn(this, "Find a Program") { findProgram() }, bl())
        delSel = btn(this, "Delete Selected") { deleteTicked() }
        delSel.visibility = View.GONE
        top.addView(delSel, bl())
        top.addView(btn(this, "Clear All") { clearAll() }, bl())
        top.addView(ClockView(this), bl().also { it.marginStart = dp(18) })
        col.addView(top)
        val note = TextView(this)
        note.text = Reminders.RULE_NOTE
        note.setTextColor(Ui.MUTED)
        note.textSize = 14f
        note.setPadding(dp(26), 0, dp(24), dp(4))
        col.addView(note)

        empty = TextView(this)
        empty.text = "No reminders yet.\n\nPress Find a Program, pick a show that's coming up and choose Remind Me.\nYou can also set reminders from the Live TV Guide."
        empty.setTextColor(Ui.MUTED)
        empty.textSize = 18f
        empty.setPadding(dp(30), dp(30), dp(30), dp(30))
        col.addView(empty)

        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(18), dp(4), dp(24), dp(20))
        scroll.addView(list)
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val tip = TextView(this)
        tip.text = "OK: watch the channel     Tick the boxes to delete several at once     Hold OK: delete one"
        tip.setTextColor(Ui.MUTED)
        tip.textSize = 13f
        tip.setPadding(dp(26), dp(4), dp(24), dp(12))
        col.addView(tip)

        setContentView(col)
        build(true)
        // Every-airing check in the background; the list updates if it adds anything.
        Reminders.sync(this, true) { if (!isFinishing && ::list.isInitialized) build(false) }
    }

    override fun onResume() {
        super.onResume()
        if (::list.isInitialized) build(false)
    }

    // Back from Find a Program (a popup on this page): show any reminder just set there.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::list.isInitialized) build(false)
    }

    /** Fills the list. Only rebuilt when reminders changed, so the focus stays put otherwise. */
    private fun build(force: Boolean) {
        val l = Reminders.all(this).sortedBy { it.start }
        val rules = Reminders.rules(this)
        val keys = l.map { key(it) }.toSet() + rules.map { "rule:" + Reminders.ruleKey(it) } +
            Reminders.missed(this).map { "missed:" + key(it) }
        if (!force && keys == shownKeys) return
        val focusKey = (currentFocus?.parent as? View)?.tag as? String
        shownKeys = keys
        ticked.retainAll(keys)
        list.removeAllViews()
        // Every-airing shows first: OK asks to stop them, hold OK stops at once, tick + Delete Selected for several.
        for (ru in rules) {
            val k = "rule:" + Reminders.ruleKey(ru)
            val row = Select.row(this, "\uD83D\uDD01  " + ru.title,
                "Every airing" + (if (ru.chId.isEmpty()) " on any channel" else " on " + ru.chName), ticked.contains(k), { on ->
                    if (on) ticked.add(k) else ticked.remove(k)
                    updateDel()
                }, {
                    TvDialog(this)
                        .setTitle("Stop Reminding: " + ru.title + "?")
                        .setMessage("No new reminders for this show. Reminders already in the list stay until you delete them.")
                        .setPositiveButton("Stop") { _, _ -> Reminders.removeRule(this, ru); build(true) }
                        .setNegativeButton("Cancel", null)
                        .show()
                }, {
                    Reminders.removeRule(this, ru)
                    Toast.makeText(this, "Stopped: " + ru.title, Toast.LENGTH_SHORT).show()
                    build(true)
                })
            row.view.tag = k
            list.addView(row.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(6) })
        }
        val now = System.currentTimeMillis() / 1000
        for (r in l) {
            val k = key(r)
            val sub = (if (r.start <= now) "On now   •   " else "") + Reminders.whenText(r.start) + "   •   " + r.chName
            val row = Select.row(this, r.title, sub, ticked.contains(k), { on ->
                if (on) ticked.add(k) else ticked.remove(k)
                updateDel()
            }, { watch(r) }, {
                Reminders.remove(this, r.chId, r.start)
                Toast.makeText(this, "Deleted: " + r.title, Toast.LENGTH_SHORT).show()
                build(false)
            })
            row.view.tag = k
            list.addView(row.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(6) })
        }
        // Missed: the time passed while you weren't watching. OK opens catch-up for that exact airing (if the
        // channel still has it recorded); hold OK removes it. Stays listed only as long as the channel's own
        // catch-up would still have the show, so there's never one here with nothing left to catch up on.
        val missed = Reminders.missed(this)
        for (r in missed) {
            val k = "missed:" + key(r)
            val sub = "Missed   •   " + Reminders.whenText(r.start) + "   •   " + r.chName
            val row = Select.row(this, r.title, sub, ticked.contains(k), { on ->
                if (on) ticked.add(k) else ticked.remove(k)
                updateDel()
            }, { watchMissed(r) }, {
                Reminders.removeMissed(this, r.chId, r.start)
                Toast.makeText(this, "Deleted: " + r.title, Toast.LENGTH_SHORT).show()
                build(true)
            })
            row.view.tag = k
            list.addView(row.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(6) })
        }
        empty.visibility = if (l.isEmpty() && rules.isEmpty() && missed.isEmpty()) View.VISIBLE else View.GONE
        count.text = if (l.isEmpty() && missed.isEmpty()) "" else "(" + (l.size + missed.size) + ")"
        updateDel()
        // Focus: the same reminder if it's still there, else the first one, else Find a Program.
        val again = (0 until list.childCount).map { list.getChildAt(it) }.firstOrNull { it.tag == focusKey }
        val target = (again ?: list.getChildAt(0)) as? LinearLayout
        if (target != null) target.getChildAt(1)?.requestFocus()
        else (delSel.parent as? ViewGroup)?.let { p -> (0 until p.childCount).map { p.getChildAt(it) }.firstOrNull { it.isFocusable && it.visibility == View.VISIBLE }?.requestFocus() }
    }

    private fun updateDel() {
        delSel.text = "Delete Selected (" + ticked.size + ")"
        delSel.visibility = if (ticked.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun deleteTicked() {
        if (ticked.isEmpty()) return
        val n = ticked.size
        for (r in Reminders.all(this)) if (ticked.contains(key(r))) Reminders.remove(this, r.chId, r.start)
        for (ru in Reminders.rules(this)) if (ticked.contains("rule:" + Reminders.ruleKey(ru))) Reminders.removeRule(this, ru)
        for (r in Reminders.missed(this)) if (ticked.contains("missed:" + key(r))) Reminders.removeMissed(this, r.chId, r.start)
        ticked.clear()
        Toast.makeText(this, "Deleted $n", Toast.LENGTH_SHORT).show()
        build(true)
    }

    private fun clearAll() {
        val n = Reminders.all(this).size
        val nr = Reminders.rules(this).size
        val nm = Reminders.missed(this).size
        if (n == 0 && nr == 0 && nm == 0) return
        TvDialog(this)
            .setTitle("Delete All " + (n + nm) + " Reminders?")
            .setMessage(if (nr > 0) "Every-airing shows ($nr) are stopped too." else null)
            .setPositiveButton("Delete All") { _, _ ->
                for (ru in Reminders.rules(this)) Reminders.removeRule(this, ru)
                for (r in Reminders.all(this)) Reminders.remove(this, r.chId, r.start)
                for (r in Reminders.missed(this)) Reminders.removeMissed(this, r.chId, r.start)
                ticked.clear()
                build(true)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun findProgram() {
        GuideSearch.show(this, { c -> play(c, null) }, { c, p -> play(c, p) })
    }

    private fun watch(r: Reminders.R) {
        val ch = Store.channels.firstOrNull { it.id == r.chId }
        if (ch == null) {
            Toast.makeText(this, "That channel isn't in your list right now", Toast.LENGTH_SHORT).show()
            return
        }
        play(ch, null)
    }

    /** Missed: opens catch-up on the exact airing instead of live, same as a tap on a past show in the guide. */
    private fun watchMissed(r: Reminders.R) {
        val ch = Store.channels.firstOrNull { it.id == r.chId }
        if (ch == null) {
            Toast.makeText(this, "That channel isn't in your list right now", Toast.LENGTH_SHORT).show()
            return
        }
        play(ch, Reminders.program(r))
    }

    /** Full screen on that channel (locked groups ask for the PIN first, as everywhere else). */
    private fun play(ch: Channel, p: Program?) {
        val go = {
            Store.playlist = Store.channels.filter { !it.vod }
            Store.playIndex = Store.playlist.indexOfFirst { it.id == ch.id }.coerceAtLeast(0)
            Store.pendingArchive = p
            startActivity(Intent(this, PlayerActivity::class.java))
        }
        val cu = Cust(this, "l")
        val g = cu.groupOf(ch)
        if (cu.closed(g) || cu.closed(ch.genreId)) Parental.ask(this, true) { go() } else go()
    }
}
