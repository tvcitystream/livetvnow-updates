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
 * Recent movie & series searches as a page (Recent button on the movie search). Tick box beside each search, Delete
 * Selected while any are ticked, Clear All. OK on a search searches it again; hold OK removes it.
 */
class RecentSearchActivity : AppCompatActivity() {
    /** Lists keep the highlight in the middle while scrolling (TiviMate style). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        Center.after(this, event)
        return super.dispatchKeyEvent(event)
    }

    private lateinit var list: LinearLayout
    private lateinit var empty: TextView
    private lateinit var delSel: TextView
    private val ticked = HashSet<String>()
    private val kind = "vod"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = Ui.bg()

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(24), dp(16), dp(24), dp(8))
        val ttl = TextView(this)
        ttl.text = "Recent Searches"
        ttl.setTextColor(Ui.WHITE)
        ttl.textSize = 24f
        ttl.setTypeface(null, Typeface.BOLD)
        top.addView(ttl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val bl = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginStart = dp(8) } }
        delSel = btn(this, "Delete Selected") { deleteTicked() }
        delSel.visibility = View.GONE
        top.addView(delSel, bl())
        top.addView(btn(this, "Clear All") { clearAll() }, bl())
        top.addView(ClockView(this), bl().also { it.marginStart = dp(18) })
        col.addView(top)

        empty = TextView(this)
        empty.text = "No recent searches."
        empty.setTextColor(Ui.MUTED)
        empty.textSize = 18f
        empty.setPadding(dp(30), dp(30), dp(30), dp(30))
        col.addView(empty)

        val scroll = ScrollView(this)
        list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(18), dp(4), dp(24), dp(20))
        scroll.addView(list)
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val tip = TextView(this)
        tip.text = "OK: search again     Tick the boxes to delete several at once     Hold OK: delete one"
        tip.setTextColor(Ui.MUTED)
        tip.textSize = 13f
        tip.setPadding(dp(26), dp(4), dp(24), dp(12))
        col.addView(tip)

        setContentView(col)
        build(0)
    }

    private fun build(focusAt: Int) {
        val l = Prefs.searches(this, kind)
        ticked.retainAll(l.toSet())
        list.removeAllViews()
        for (q in l) {
            val row = Select.row(this, "🕘  " + q, null, ticked.contains(q), { on ->
                if (on) ticked.add(q) else ticked.remove(q)
                updateDel()
            }, {
                setResult(RESULT_OK, Intent().putExtra("q", q))
                finish()
            }, {
                val at = (0 until list.childCount).indexOfFirst { list.getChildAt(it).tag == q }
                Prefs.removeSearch(this, kind, q)
                ticked.remove(q)
                Toast.makeText(this, "Removed \"" + q + "\"", Toast.LENGTH_SHORT).show()
                build(at)
            })
            row.view.tag = q
            list.addView(row.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(6) })
        }
        empty.visibility = if (l.isEmpty()) View.VISIBLE else View.GONE
        updateDel()
        if (l.isEmpty()) return
        ((list.getChildAt(focusAt.coerceIn(0, l.size - 1)) as? LinearLayout)?.getChildAt(1))?.requestFocus()
    }

    private fun updateDel() {
        delSel.text = "Delete Selected (" + ticked.size + ")"
        delSel.visibility = if (ticked.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun deleteTicked() {
        if (ticked.isEmpty()) return
        val n = ticked.size
        for (q in ticked) Prefs.removeSearch(this, kind, q)
        ticked.clear()
        Toast.makeText(this, "Deleted $n", Toast.LENGTH_SHORT).show()
        build(0)
    }

    private fun clearAll() {
        if (Prefs.searches(this, kind).isEmpty()) return
        TvDialog(this)
            .setTitle("Clear All Recent Searches?")
            .setPositiveButton("Clear All") { _, _ ->
                Prefs.clearSearches(this, kind)
                ticked.clear()
                build(0)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
