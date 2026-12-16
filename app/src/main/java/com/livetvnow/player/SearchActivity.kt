package com.livetvnow.player

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * One search for everything: Movies & Series as posters (like the VOD screen), and Live TV as rows with
 * channel logos: channels by name, shows on now, coming up (remind me) and the last 2 hours (catch-up).
 * Live results come from the guide already loaded; movies & series are one portal search after you stop typing.
 */
class SearchActivity : AppCompatActivity() {
    /** Lists keep the highlight in the middle while scrolling (TiviMate style). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        Center.after(this, event)
        return super.dispatchKeyEvent(event)
    }

    private lateinit var input: android.widget.EditText
    private lateinit var status: TextView
    private lateinit var vodHead: TextView
    private lateinit var vodRow: RecyclerView
    private lateinit var posters: PosterAdapter
    private lateinit var liveHead: TextView
    private lateinit var liveBox: LinearLayout
    private var vodJob: Job? = null
    private lateinit var scroll: ScrollView
    private var gen = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)
        if (Store.api == null) { finish(); return }

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = Ui.bg()

        // ---- search bar ----
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(24), dp(16), dp(24), dp(8))
        val ttl = TextView(this)
        ttl.text = "🔍  Search"
        ttl.setTextColor(Ui.WHITE)
        ttl.textSize = 24f
        ttl.setTypeface(null, Typeface.BOLD)
        top.addView(ttl, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(18) })
        input = field(this, "Channel Name or Number, Show, Movie or Series", false)
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.imeOptions = EditorInfo.IME_ACTION_SEARCH
        top.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(btn(this, "Search") { search(true) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginStart = dp(10) })
        col.addView(top)

        status = TextView(this)
        status.setTextColor(Ui.MUTED)
        status.textSize = 15f
        status.setPadding(dp(26), dp(4), dp(24), dp(4))
        col.addView(status)

        // ---- results ----
        scroll = ScrollView(this)
        scroll.isFillViewport = true
        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(16), 0, dp(16), dp(24))

        vodHead = header("Movies & Series")
        body.addView(vodHead)
        vodRow = RecyclerView(this)
        vodRow.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        vodRow.clipToPadding = false
        vodRow.clipChildren = false
        vodRow.itemAnimator = null
        vodRow.setPadding(dp(8), dp(4), dp(8), dp(8))
        posters = PosterAdapter(
            onFocus = { },
            onClick = { ch -> VodLib.openItem(this, ch) },
            onLong = { ch ->
                val added = VodLib.toggleFav(this, ch)
                Toast.makeText(this, if (added) "Added to My Favorites" else "Removed from My Favorites", Toast.LENGTH_SHORT).show()
            }
        )
        vodRow.adapter = posters
        body.addView(vodRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        liveHead = header("Live TV")
        body.addView(liveHead)
        liveBox = LinearLayout(this)
        liveBox.orientation = LinearLayout.VERTICAL
        body.addView(liveBox)

        scroll.addView(body)
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(col)

        vodHead.visibility = View.GONE
        vodRow.visibility = View.GONE
        liveHead.visibility = View.GONE

        input.setOnEditorActionListener { _, a, ev ->
            if (a == EditorInfo.IME_ACTION_SEARCH || a == EditorInfo.IME_ACTION_DONE || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { search(true); true } else false
        }
        // Down from the search box lands on the first recent search (the words), not its tick box; Right then reaches the box.
        input.setOnKeyListener { _, code, ev ->
            if (code != KeyEvent.KEYCODE_DPAD_DOWN || ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (liveHead.visibility != View.VISIBLE || liveHead.text.toString() != "Recent Searches") return@setOnKeyListener false
            val w = (liveBox.getChildAt(1) as? LinearLayout)?.getChildAt(1) ?: return@setOnKeyListener false
            if (!w.isFocusable) return@setOnKeyListener false
            w.requestFocus()
        }
        // Searches only when you press Enter (or the Search button), so typing never lags.
        status.text = "Type a channel, show, movie or series name, then press Enter."
        showHistory()
        input.requestFocus()
    }

    /** Recent searches in the empty space under the search bar (Settings > System > Search History). */
    /** Searches ticked in the Recent Searches list (cleared when the list is rebuilt). */
    private val ticked = HashSet<String>()

    private fun showHistory() {
        liveBox.removeAllViews()
        val l = if (Prefs.searchHist(this)) Prefs.searches(this, "all") else emptyList()
        ticked.retainAll(l.toSet())
        if (l.isEmpty()) { liveHead.visibility = View.GONE; return }
        liveHead.text = "Recent Searches"
        liveHead.visibility = View.VISIBLE
        // Buttons above the list: Delete Selected (only while something is ticked) and Clear All.
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.tag = "hbar"
        val delSel = btn(this, "Delete Selected") {
            if (ticked.isEmpty()) return@btn
            for (q in ticked.toList()) Prefs.removeSearch(this, "all", q)
            Toast.makeText(this, "Deleted " + ticked.size, Toast.LENGTH_SHORT).show()
            ticked.clear()
            showHistory()
            (liveBox.getChildAt(1)?.let { (it as? LinearLayout)?.getChildAt(1) } ?: input).requestFocus()
        }
        val updateDel = {
            delSel.text = "Delete Selected (" + ticked.size + ")"
            delSel.visibility = if (ticked.isEmpty()) View.GONE else View.VISIBLE
        }
        updateDel()
        bar.addView(delSel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(10) })
        bar.addView(btn(this, "Clear All") {
            TvDialog(this)
                .setTitle("Clear All Recent Searches?")
                .setPositiveButton("Clear All") { _, _ ->
                    Prefs.clearSearches(this, "all")
                    ticked.clear()
                    showHistory()
                    input.requestFocus()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        liveBox.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(8) })
        for (q in l) {
            val r = Select.row(this, "\uD83D\uDD58  " + q, null, ticked.contains(q), { on ->
                if (on) ticked.add(q) else ticked.remove(q)
                updateDel()
            }, {
                input.setText(q)
                input.setSelection(input.text.length)
                search(true)
            }, {
                Prefs.removeSearch(this, "all", q)
                ticked.remove(q)
                Toast.makeText(this, "Removed \"" + q + "\"", Toast.LENGTH_SHORT).show()
                val at = liveBox.indexOfChild(currentFocus?.parent as? View)
                showHistory()
                // Stay where you were in the list (or on the search box if it's now empty).
                val rows = liveBox.childCount - 2 // children: buttons bar, the rows, the tip line
                if (rows <= 0) input.requestFocus()
                else ((liveBox.getChildAt(at.coerceIn(1, rows)) as? LinearLayout)?.getChildAt(1) ?: input).requestFocus()
            })
            liveBox.addView(r.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(4) })
        }
        val tip = TextView(this)
        tip.text = "Tick the boxes to delete several at once     Hold OK on a search to remove it"
        tip.setTextColor(Ui.MUTED)
        tip.textSize = 13f
        tip.setPadding(dp(12), dp(6), dp(12), 0)
        liveBox.addView(tip)
    }

    private fun header(t: String): TextView {
        val h = TextView(this)
        h.text = t
        h.setTextColor(Ui.WHITE)
        h.textSize = 20f
        h.setTypeface(null, Typeface.BOLD)
        h.setPadding(dp(10), dp(14), dp(10), dp(6))
        return h
    }

    private fun search(now: Boolean) {
        val q = input.text.toString().trim()
        try {
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        } catch (e: Exception) { }
        lastQuery = q
        Prefs.addSearch(this, "all", q)
        val g = ++gen
        showLive(q)
        vodJob?.cancel()
        if (q.length < 2) {
            posters.set(emptyList(), emptyMap())
            vodHead.visibility = View.GONE
            vodRow.visibility = View.GONE
            if (q.isEmpty()) { status.text = "Type a channel, show, movie or series name, then press Enter."; showHistory() } else updateStatus()
            goTop()
            return
        }
        status.text = "Searching..."
        vodJob = lifecycleScope.launch {
            if (g != gen) return@launch
            vodHead.visibility = View.VISIBLE
            vodHead.text = "Movies & Series   (searching...)"
            val found = withContext(Dispatchers.IO) {
                try { Store.api?.vodList("*", 1, q)?.first } catch (e: Exception) { null }
            } ?: emptyList()
            if (g != gen) return@launch
            val cu = Cust(this@SearchActivity, "v")
            val shown = found.filter { !cu.closed(it.genreId) }
            posters.set(ArrayList(shown), emptyMap())
            vodHead.text = if (shown.isEmpty()) "Movies & Series   (nothing found)" else "Movies & Series   (" + shown.size + ")"
            vodRow.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
            updateStatus()
            goTop()
        }
    }

    private var liveCount = 0

    /** Results start at the top: scroll up and put the focus on the first result. */
    private fun goTop() {
        scroll.post {
            scroll.scrollTo(0, 0)
            val first: View? = if (vodRow.visibility == View.VISIBLE) (vodRow.layoutManager?.findViewByPosition(0) ?: vodRow)
                else liveBox.getChildAt(0)?.let { c0 ->
                    // Recent Searches: land on the first search, not on the Clear All button above it.
                    if (c0.tag == "hbar") (liveBox.getChildAt(1) as? LinearLayout)?.getChildAt(1) ?: c0 else c0
                }
            first?.requestFocus()
            scroll.scrollTo(0, 0)
        }
    }

    private fun updateStatus() {
        status.text = if (liveCount == 0 && posters.itemCount == 0 && lastQuery.length >= 2) "Nothing found for \"" + lastQuery + "\"" else ""
    }

    /** Channels whose name or number matches, then guide matches. Capped so the list stays quick to scroll. */
    private fun showLive(q: String) {
        liveBox.removeAllViews()
        liveCount = 0
        if (q.isEmpty()) { liveHead.visibility = View.GONE; return }
        val ql = q.lowercase(Locale.getDefault())
        val cu = Cust(this, "l")
        val chans = Store.channels.filter { ch ->
            if (ch.vod) return@filter false
            val g = cu.groupOf(ch)
            if (cu.isHidden(g) || cu.closed(g) || cu.closed(ch.genreId)) return@filter false
            ch.name.lowercase(Locale.getDefault()).contains(ql) || Num.of(this, ch).toString() == q
        }.take(15)
        val hits = if (q.length >= 2) GuideSearch.find(this, q).take(40) else emptyList()
        for (ch in chans) {
            val nowP = Store.nowNext(ch).first
            addRow(ch, "▶  " + Num.name(this, ch),
                if (nowP != null) "On now: " + nowP.title + "    " + slot(nowP) else "Channel " + Num.of(this, ch), true) { liveChoice(ch, nowP) }
        }
        for (h in hits) {
            val tag = when (h.kind) {
                1 -> "▶ LIVE NOW  " + slot(h.p)
                2 -> "⏰ " + dayOf(h.p) + slot(h.p)
                else -> (if (h.ch.archiveDays > 0) "↺ CATCH-UP  " else "✕ ENDED  ") + dayOf(h.p) + slot(h.p)
            }
            addRow(h.ch, h.p.title, tag + "    " + h.ch.name, h.kind == 1) {
                if (h.kind == 1) liveChoice(h.ch, h.p)
                else GuideSearch.pick(this, h, { c -> openLive(c, null) }, { c, p -> openLive(c, p) })
            }
        }
        liveCount = chans.size + hits.size
        liveHead.visibility = if (liveCount > 0) View.VISIBLE else View.GONE
        liveHead.text = "Live TV   (" + liveCount + ")"
        updateStatus()
    }

    /** "9:00 PM - 10:30 PM" */
    private fun slot(p: Program) = Ui.fmtTime(p.start) + " - " + Ui.fmtTime(p.stop)

    /** Weekday before the time when it isn't today ("Sat "), else nothing. */
    private fun dayOf(p: Program): String {
        val w = GuideSearch.whenOf(p)
        val t = Ui.fmtTime(p.start)
        return if (w.endsWith(t)) w.removeSuffix(t) else ""
    }

    /** Something on now: watch live, or start it from the beginning (catch-up) when the channel allows it. */
    private fun liveChoice(ch: Channel, p: Program?) {
        val canRestart = p != null && ch.archiveDays > 0 && p.id.isNotEmpty()
        if (!canRestart) { openLive(ch, null); return }
        TvDialog(this)
            .setTitle(p!!.title)
            .setMessage(ch.name + "    " + slot(p))
            .setPositiveButton("Watch live") { _, _ -> openLive(ch, null) }
            .setNeutralButton("Start from beginning") { _, _ -> openLive(ch, p) }
            .show()
    }

    private fun addRow(ch: Channel, title: String, sub: String, live: Boolean, onClick: () -> Unit) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(12), dp(8), dp(12), dp(8))
        row.isFocusable = true
        row.isClickable = true
        row.background = focusBg(this, Color.TRANSPARENT, 10)
        row.setOnClickListener { onClick() }
        val logo = ImageView(this)
        logo.scaleType = ImageView.ScaleType.FIT_CENTER
        Logos.load(logo, ch.logo, dp(44))
        row.addView(logo, LinearLayout.LayoutParams(dp(72), dp(44)).also { it.marginEnd = dp(16) })
        val tx = LinearLayout(this)
        tx.orientation = LinearLayout.VERTICAL
        val t1 = TextView(this)
        t1.text = title
        t1.setTextColor(Ui.rowText(Ui.WHITE))
        t1.textSize = 18f
        t1.setSingleLine(true)
        t1.ellipsize = android.text.TextUtils.TruncateAt.END
        t1.setTypeface(null, Typeface.BOLD)
        tx.addView(t1)
        val t2 = TextView(this)
        t2.text = sub
        t2.setTextColor(Ui.rowText(if (live) Ui.GREEN else Ui.MUTED))
        t2.textSize = 14f
        t2.setSingleLine(true)
        t2.ellipsize = android.text.TextUtils.TruncateAt.END
        tx.addView(t2)
        row.addView(tx, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        liveBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(4) })
    }

    /**
     * A channel picked here opens from the main screen (which closes Search), so Back from full screen lands on the
     * main guide. If the channel isn't in the category open there, the main screen switches to All Channels first.
     */
    private fun openLive(ch: Channel, p: Program?) {
        Store.pendingArchive = p
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("open_ch", ch.id))
    }

    companion object {
        private var lastQuery = ""
    }
}
