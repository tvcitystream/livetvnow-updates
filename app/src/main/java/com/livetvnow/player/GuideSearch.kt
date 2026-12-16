package com.livetvnow.player

import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Search the TV guide across all channels: shows from the last 2 hours (catch-up), on now (live) and coming up
 * (remind me). Uses only the guide already loaded, plus any catch-up days already opened: no requests to the portal.
 * Hidden groups and closed (parental-locked) groups are left out.
 */
object GuideSearch {
    private var lastQuery = ""

    fun show(act: AppCompatActivity, onLive: (Channel) -> Unit, onArchive: (Channel, Program) -> Unit) {
        val e = EditText(act)
        e.setSingleLine()
        e.hint = "Show, movie or team name"
        e.setText(lastQuery)
        e.selectAll()
        val dlg = TvDialog(act).setTitle("🔍  Search Live TV")
            .setMessage("Past 2 hours, on now and coming up, on all channels")
            .setView(e)
            .setPositiveButton("Search") { _, _ -> run(act, e.text.toString().trim(), onLive, onArchive) }
            .setNegativeButton("Cancel", null).create()
        e.setOnEditorActionListener { _, _, _ -> dlg.dismiss(); run(act, e.text.toString().trim(), onLive, onArchive); true }
        dlg.show()
    }

    class Hit(val ch: Channel, val p: Program, val kind: Int) // 0 = past, 1 = on now, 2 = coming up

    /**
     * Guide matches, sorted: on now, then coming up (soonest first), then catch-up (most recent first).
     * Leaves out hidden and closed (locked) groups.
     */
    fun find(act: AppCompatActivity, q: String): List<Hit> {
        val words = q.lowercase(Locale.getDefault()).split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val now = System.currentTimeMillis() / 1000
        val cu = Cust(act, "l")
        val hits = ArrayList<Hit>()
        for (ch in Store.channels) {
            if (ch.vod) continue
            val g = cu.groupOf(ch)
            if (cu.isHidden(g) || cu.closed(g) || cu.closed(ch.genreId)) continue
            val progs = ((Store.epg[ch.id] ?: emptyList()) + (Store.past[ch.id] ?: emptyList())).distinctBy { it.start }
            for (p in progs) {
                val kind = when {
                    p.stop <= now -> if (p.stop >= now - 7200 || Store.past[ch.id]?.contains(p) == true) 0 else continue
                    p.start <= now -> 1
                    else -> 2
                }
                val t = (p.title + " " + p.desc).lowercase(Locale.getDefault())
                if (words.all { t.contains(it) }) hits.add(Hit(ch, p, kind))
            }
        }
        return hits.filter { it.kind == 1 }.sortedBy { Num.of(act, it.ch) } +
            hits.filter { it.kind == 2 }.sortedBy { it.p.start } +
            hits.filter { it.kind == 0 }.sortedByDescending { it.p.start }
    }

    /** "Today 9:00 PM" style time, with the weekday when it isn't today. */
    fun whenOf(p: Program): String {
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val d = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(p.start * 1000))
        return (if (d == today) "" else SimpleDateFormat("EEE", Locale.getDefault()).format(Date(p.start * 1000)) + " ") + Ui.fmtTime(p.start)
    }

    private fun run(act: AppCompatActivity, q: String, onLive: (Channel) -> Unit, onArchive: (Channel, Program) -> Unit) {
        if (q.isBlank()) return
        lastQuery = q
        if (Store.epg.isEmpty()) {
            Toast.makeText(act, "The TV guide is still loading. Try again in a moment.", Toast.LENGTH_LONG).show()
            return
        }
        val hits = find(act, q)
        if (hits.isEmpty()) {
            TvDialog(act).setTitle("Nothing Found")
                .setMessage("Nothing in the guide matches \"" + q + "\".\n\nTip: to search further back on one channel, open its catch-up menu and choose Search.")
                .setPositiveButton("Search again") { _, _ -> show(act, onLive, onArchive) }
                .setNegativeButton("Close", null).show()
            return
        }
        val sorted = hits
        val labels = sorted.map { h ->
            when (h.kind) {
                1 -> "▶ LIVE NOW   " + h.ch.name + "   " + h.p.title
                2 -> "⏰ " + whenOf(h.p) + "   " + h.ch.name + "   " + h.p.title
                else -> (if (h.ch.archiveDays > 0) "↺ CATCH-UP " else "✕ ENDED ") + whenOf(h.p) + "   " + h.ch.name + "   " + h.p.title
            }
        }
        TvDialog(act)
            .setTitle(sorted.size.toString() + " found for \"" + q + "\"")
            .setItems(labels.toTypedArray()) { _, w -> pick(act, sorted[w], onLive, onArchive) }
            .setNegativeButton("Search again") { _, _ -> show(act, onLive, onArchive) }
            .show()
    }

    fun pick(act: AppCompatActivity, h: Hit, onLive: (Channel) -> Unit, onArchive: (Channel, Program) -> Unit) {
        when (h.kind) {
            1 -> onLive(h.ch)
            0 -> if (h.ch.archiveDays > 0) onArchive(h.ch, h.p)
                else Toast.makeText(act, h.ch.name + " has no catch-up, so this show can't be replayed.", Toast.LENGTH_LONG).show()
            else -> {
                val has = Reminders.has(act, h.ch.id, h.p.start)
                TvDialog(act).setTitle(h.p.title)
                    .setMessage(h.ch.name + "   " + Ui.fmtTime(h.p.start) + " - " + Ui.fmtTime(h.p.stop) +
                        (if (h.p.desc.isNotBlank()) "\n\n" + h.p.desc.take(300) else ""))
                    .setPositiveButton(if (has) "Remove reminder" else "Remind me") { _, _ ->
                        if (has) Reminders.remove(act, h.ch.id, h.p.start)
                        else Reminders.askRemind(act, h.ch, h.p) { }
                    }
                    .setNeutralButton("Watch channel now") { _, _ -> onLive(h.ch) }
                    .setNegativeButton("Close", null).show()
            }
        }
    }
}
