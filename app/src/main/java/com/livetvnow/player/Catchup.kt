package com.livetvnow.player

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Catch-up picker for any channel: choose a day, then a past program. Used from the main channel list. */
object Catchup {
    fun pick(act: AppCompatActivity, ch: Channel, onPick: (Program) -> Unit) {
        if (ch.vod) return
        if (ch.archiveDays <= 0) {
            Toast.makeText(act, "No catch-up on " + ch.name, Toast.LENGTH_SHORT).show()
            return
        }
        val cur = Store.nowNext(ch).first
        val hasCur = cur != null && cur.id.isNotEmpty()
        val labels = ArrayList<String>()
        labels.add("Search Catch-Up")
        if (hasCur) labels.add("Restart: " + cur!!.title)
        val fmt = SimpleDateFormat("EEE MMM d", Locale.getDefault())
        for (d in 0 until ch.archiveDays) {
            labels.add(
                if (d == 0) "Today" else if (d == 1) "Yesterday"
                else fmt.format(Date(System.currentTimeMillis() - d * 86400000L))
            )
        }
        TvDialog(act)
            .setTitle("↺  " + ch.name + "   (" + ch.archiveDays + " days)")
            .setItems(labels.toTypedArray()) { _, w0 ->
                if (w0 == 0) { search(act, ch, onPick); return@setItems }
                val w = w0 - 1
                if (hasCur && w == 0) onPick(cur!!)
                else day(act, ch, w - (if (hasCur) 1 else 0), onPick)
            }
            .show()
    }

    /**
     * Search one channel's catch-up by title (and description). Loads each catch-up day once, one after another
     * (about one request per day, never a burst), and reuses days already loaded.
     */
    fun search(act: AppCompatActivity, ch: Channel, onPick: (Program) -> Unit) {
        if (ch.vod || ch.archiveDays <= 0) {
            Toast.makeText(act, "No catch-up on " + ch.name, Toast.LENGTH_SHORT).show()
            return
        }
        val e = android.widget.EditText(act)
        e.setSingleLine()
        e.hint = "Show or movie name"
        e.setText(lastQuery)
        e.selectAll()
        val dlg = TvDialog(act).setTitle("\uD83D\uDD0D  Search " + ch.name + " catch-up").setView(e)
            .setPositiveButton("Search") { _, _ -> runSearch(act, ch, e.text.toString().trim(), onPick) }
            .setNegativeButton("Cancel", null).create()
        e.setOnEditorActionListener { _, _, _ ->
            dlg.dismiss(); runSearch(act, ch, e.text.toString().trim(), onPick); true
        }
        dlg.show()
    }

    private var lastQuery = ""

    private fun runSearch(act: AppCompatActivity, ch: Channel, q: String, onPick: (Program) -> Unit) {
        if (q.isBlank()) return
        lastQuery = q
        val wait = TvDialog(act).setTitle("Searching " + ch.name + "...").setMessage("Looking through " + ch.archiveDays + " days")
            .setCancelable(true).show()
        act.lifecycleScope.launch {
            val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            for (d in 0 until ch.archiveDays) {
                if (!wait.isShowing) return@launch // cancelled with Back
                val date = dayFmt.format(Date(System.currentTimeMillis() - d * 86400000L))
                val key = ch.id + "|" + date
                if (Store.pastLoaded.contains(key)) continue
                wait.setMessage("Looking through " + ch.archiveDays + " days... (" + (d + 1) + "/" + ch.archiveDays + ")")
                val l = withContext(Dispatchers.IO) { try { Store.api?.archiveDay(ch.id, date) } catch (e: Exception) { null } }
                if (l != null) { Store.pastLoaded.add(key); Store.addPast(ch.id, l) }
                kotlinx.coroutines.delay(300) // gentle on the portal
            }
            try { wait.dismiss() } catch (e: Exception) { }
            val now = System.currentTimeMillis() / 1000
            val words = q.lowercase(Locale.getDefault()).split(Regex("\\s+")).filter { it.isNotBlank() }
            val hits = (Store.past[ch.id] ?: emptyList())
                .filter { it.start < now }
                .filter { p -> val t = (p.title + " " + p.desc).lowercase(Locale.getDefault()); words.all { t.contains(it) } }
                .sortedByDescending { it.start }
            if (hits.isEmpty()) {
                TvDialog(act).setTitle("Nothing Found").setMessage("No catch-up programs on " + ch.name + " match \"" + q + "\".")
                    .setPositiveButton("Search again") { _, _ -> search(act, ch, onPick) }
                    .setNegativeButton("Close", null).show()
                return@launch
            }
            val dfmt = SimpleDateFormat("EEE MMM d", Locale.getDefault())
            TvDialog(act)
                .setTitle(hits.size.toString() + " found for \"" + q + "\"")
                .setItems(hits.map { dfmt.format(Date(it.start * 1000)) + "   " + Ui.fmtTime(it.start) + "    " + it.title }.toTypedArray()) { _, w -> onPick(hits[w]) }
                .setNegativeButton("Search again") { _, _ -> search(act, ch, onPick) }
                .show()
        }
    }

    private fun day(act: AppCompatActivity, ch: Channel, offset: Int, onPick: (Program) -> Unit) {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(System.currentTimeMillis() - offset * 86400000L))
        Toast.makeText(act, "Loading programs...", Toast.LENGTH_SHORT).show()
        act.lifecycleScope.launch {
            val l = withContext(Dispatchers.IO) {
                try { Store.api?.archiveDay(ch.id, date) } catch (e: Exception) { null }
            }
            val now = System.currentTimeMillis() / 1000
            val all = l?.filter { it.start < now }?.sortedByDescending { it.start } ?: emptyList()
            // Only programs with a recording id can be played back; show those when the portal gives any.
            val playable = all.filter { it.id.isNotEmpty() }
            val past = if (playable.isNotEmpty()) playable else all
            if (past.isEmpty()) {
                Toast.makeText(act, "No catch-up programs found for that day.\nPortal said: " + (Store.api?.archiveDiag ?: "").take(160), Toast.LENGTH_LONG).show()
                return@launch
            }
            Store.addPast(ch.id, past)
            val dfmt = SimpleDateFormat("EEE MMM d", Locale.getDefault())
            TvDialog(act)
                .setTitle(ch.name + "   " + dfmt.format(Date(past.first().start * 1000)))
                .setItems(past.map { Ui.fmtTime(it.start) + "    " + it.title }.toTypedArray()) { _, w -> onPick(past[w]) }
                .show()
        }
    }
}
