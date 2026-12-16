package com.livetvnow.player

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PosterAdapter(
    private val onFocus: (Channel) -> Unit,
    private val onClick: (Channel) -> Unit,
    private val onLong: (Channel) -> Unit,
    /** Tick box above each poster (Continue Watching / Recently Watched): called when one is ticked or unticked. */
    private val onTick: ((Channel, Boolean) -> Unit)? = null
) : RecyclerView.Adapter<PosterAdapter.VH>() {
    private var items: List<Channel> = emptyList()
    private var progress: Map<String, Float> = emptyMap()
    private var checkable = false
    /** Select is on: the tick boxes show, and OK on a poster ticks it instead of playing. */
    private var selecting = false
    private var ticked: Set<String> = emptySet()

    class VH(
        outer: LinearLayout,
        val box: TextView,
        val root: LinearLayout,
        val img: ImageView,
        val label: TextView,
        val bar: ProgressBar,
        val name: TextView
    ) : RecyclerView.ViewHolder(outer)

    fun append(combined: List<Channel>, from: Int) {
        items = combined
        notifyItemRangeInserted(from, combined.size - from)
    }

    fun set(i: List<Channel>, p: Map<String, Float>) {
        if (items === i && progress === p && !checkable) return
        items = i
        progress = p
        checkable = false
        selecting = false
        notifyDataSetChanged()
    }

    /** Same, for a row that can be ticked (Continue Watching / Recently Watched); [t] = the ids ticked now.
     *  The tick boxes only show while [sel] (Select pressed). */
    fun setCheckable(i: List<Channel>, p: Map<String, Float>, t: Set<String>, sel: Boolean) {
        items = i
        progress = p
        checkable = true
        selecting = sel
        ticked = t
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        // The tick box sits just above the poster while Select is on.
        val outer = LinearLayout(ctx)
        outer.orientation = LinearLayout.VERTICAL
        outer.clipChildren = false
        val box = TextView(ctx)
        box.setTextColor(Color.WHITE)
        box.textSize = 18f
        box.setTypeface(null, android.graphics.Typeface.BOLD)
        box.gravity = Gravity.CENTER
        // Never a stop for the remote: OK on the poster ticks it while Select is on. (A touch screen can tap it.)
        box.isFocusable = false
        box.isClickable = true
        box.background = Select.boxBg(ctx)
        box.visibility = android.view.View.GONE
        box.setOnClickListener { v ->
            val ch = v.tag as? Channel ?: return@setOnClickListener
            val on = (v as TextView).text.isEmpty()
            v.text = if (on) "\u2713" else ""
            onTick?.invoke(ch, on)
        }
        outer.addView(box, LinearLayout.LayoutParams(ctx.dp(30), ctx.dp(30)).also { it.marginStart = ctx.dp(3); it.bottomMargin = ctx.dp(4) })
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(ctx.dp(3), ctx.dp(3), ctx.dp(3), ctx.dp(3))
        root.isFocusable = true
        root.isClickable = true
        root.background = focusBg(ctx, Color.TRANSPARENT, 8)
        val frame = FrameLayout(ctx)
        val img = ImageView(ctx)
        img.scaleType = ImageView.ScaleType.CENTER_CROP
        img.setBackgroundColor(Ui.PANEL2)
        frame.addView(img, FrameLayout.LayoutParams(ctx.dp(140), ctx.dp(210)))
        val label = TextView(ctx)
        label.setTextColor(Ui.MUTED)
        label.textSize = 14f
        label.gravity = Gravity.CENTER
        label.setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(8), ctx.dp(8))
        frame.addView(label, FrameLayout.LayoutParams(ctx.dp(140), ctx.dp(210)))
        val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        bar.progressTintList = ColorStateList.valueOf(Ui.GREEN)
        bar.visibility = android.view.View.GONE
        frame.addView(bar, FrameLayout.LayoutParams(ctx.dp(140), ctx.dp(5), Gravity.BOTTOM))
        val name = TextView(ctx)
        name.setTextColor(Ui.WHITE)
        name.textSize = 13f
        name.maxLines = 2
        name.ellipsize = TextUtils.TruncateAt.END
        name.setPadding(ctx.dp(2), ctx.dp(4), ctx.dp(2), 0)
        root.addView(frame)
        root.addView(name, LinearLayout.LayoutParams(ctx.dp(140), ViewGroup.LayoutParams.WRAP_CONTENT))
        // Its own width (not the default "match parent"): otherwise, with the tick box showing, the poster was squeezed
        // down to the tick box's width (Continue Watching / Recently Watched).
        outer.addView(root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val lp = RecyclerView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.rightMargin = ctx.dp(8)
        outer.layoutParams = lp
        root.setOnFocusChangeListener { v, has ->
            v.animate().scaleX(if (has) 1.07f else 1f).scaleY(if (has) 1.07f else 1f).setDuration(120).start()
            if (has) (v.tag as? Channel)?.let(onFocus)
        }
        root.setOnClickListener { v ->
            if (checkable && selecting) box.performClick() // Select is on: OK ticks / unticks
            else (v.tag as? Channel)?.let(onClick)
        }
        root.setOnLongClickListener { v ->
            (v.tag as? Channel)?.let(onLong)
            true
        }
        return VH(outer, box, root, img, label, bar, name)
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val ch = items[position]
        h.root.tag = ch
        h.box.tag = ch
        h.box.visibility = if (checkable && selecting) android.view.View.VISIBLE else android.view.View.GONE
        h.box.text = if (checkable && ticked.contains(ch.id)) "\u2713" else ""
        h.name.text = ch.name
        val url = Store.api?.posterUrl(ch.logo)
        Logos.load(h.img, url, 330)
        h.label.text = ch.name
        h.label.visibility = if (url == null) android.view.View.VISIBLE else android.view.View.GONE
        val f = progress[ch.id] ?: 0f
        h.bar.visibility = if (f > 0.01f) android.view.View.VISIBLE else android.view.View.GONE
        h.bar.progress = (f * 100).toInt()
    }
}

class RowVH(val box: LinearLayout, val title: TextView, val pa: PosterAdapter) : RecyclerView.ViewHolder(box)

/** Netflix-style movies home: horizontal rows of posters. */
class VodHomeActivity : AppCompatActivity() {
    /** Applies the customer's custom remote buttons (Settings > Remote buttons). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // Back while Select is on: leave Select (the screen stays open).
        if (selecting && event.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
            if (event.action == android.view.KeyEvent.ACTION_UP) exitSelect()
            return true
        }
        return super.dispatchKeyEvent(KeyMap.translate(this, event))
    }

    private class Row(val title: String, val kind: Int, val catId: String) {
        var items: List<Channel>? = null
        var loading = false
        var page = 1
        var pages = 1
        var loadingMore = false
        var progress: Map<String, Float> = emptyMap()
    }

    private val rows = ArrayList<Row>()
    private var cats: List<Genre> = emptyList()
    private lateinit var rv: RecyclerView
    private lateinit var hTitle: TextView
    private lateinit var hInfo: TextView
    private lateinit var status: TextView
    private lateinit var sortBtn: TextView
    private lateinit var unlockBtn: TextView
    private lateinit var searchBtn: TextView
    private lateinit var delBtn: TextView
    private lateinit var selBtn: TextView
    /** Select is on: tick boxes above Continue Watching / Recently Watched, OK ticks. */
    private var selecting = false
    /** Posters ticked in Continue Watching and in Recently Watched. */
    private val tickCont = HashSet<String>()
    private val tickHist = HashSet<String>()
    private val rowAdapter = RowAdapter()
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)
        if (Store.api == null) { finish(); return }
        Store.api?.vodSort = VodLib.sortKeys[Prefs.vsort(this).coerceIn(0, 2)]

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = Ui.bg()

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(12), dp(8), dp(12), dp(4))
        val title = TextView(this)
        title.text = "Video on Demand"
        title.setTextColor(Ui.WHITE)
        title.textSize = 22f
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(ClockView(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(14) })
        // Select: tick boxes appear on Continue Watching / Recently Watched (Done or Back hides them again).
        selBtn = btn(this, "Select") { if (selecting) exitSelect() else startSelect() }
        selBtn.visibility = android.view.View.GONE
        top.addView(selBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(8) })
        // Shows while Select is on.
        delBtn = btn(this, "Delete Selected") { deleteTicked() }
        delBtn.visibility = android.view.View.GONE
        top.addView(delBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(8) })
        unlockBtn = btn(this, "Unlock locked groups") {
            Parental.ask(this, true) { buildRows() }
        }
        unlockBtn.visibility = android.view.View.GONE
        top.addView(unlockBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(8) })
        sortBtn = btn(this, "Sort: " + VodLib.sortNames[Prefs.vsort(this).coerceIn(0, 2)]) { chooseSort() }
        val sl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        sl.marginEnd = dp(8)
        top.addView(sortBtn, sl)
        searchBtn = btn(this, "Search / Browse all") {
            startActivity(Intent(this, VodActivity::class.java).putExtra("focusSearch", true))
        }
        top.addView(searchBtn)
        root.addView(top)

        hTitle = TextView(this)
        hTitle.setTextColor(Ui.WHITE)
        hTitle.textSize = 24f
        hTitle.setTypeface(null, android.graphics.Typeface.BOLD)
        hTitle.setSingleLine(true)
        hTitle.ellipsize = TextUtils.TruncateAt.END
        hTitle.setPadding(dp(16), dp(4), dp(16), 0)
        hInfo = TextView(this)
        hInfo.setTextColor(Ui.MUTED)
        hInfo.textSize = 14f
        hInfo.minLines = 2
        hInfo.maxLines = 2
        hInfo.ellipsize = TextUtils.TruncateAt.END
        hInfo.setPadding(dp(16), 0, dp(16), dp(4))
        status = TextView(this)
        status.setTextColor(Ui.GREEN)
        status.textSize = 12f
        status.setPadding(dp(16), 0, dp(16), 0)
        root.addView(hTitle)
        root.addView(hInfo)
        root.addView(status)

        rv = RecyclerView(this)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = rowAdapter
        rv.itemAnimator = null
        rv.clipChildren = false
        rv.clipToPadding = false
        rv.setItemViewCacheSize(4)
        root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        buildRows()
        status.text = "Loading categories..."
        lifecycleScope.launch {
            val c = withContext(Dispatchers.IO) {
                try { Store.api?.vodCategories() } catch (e: Exception) { null }
            }
            if (c != null) {
                cats = c
                Store.vodCats = c
                status.text = ""
            } else {
                status.text = "Could not load categories. This service may not offer movies."
            }
            buildRows()
        }
        started = true
    }

    override fun onResume() {
        super.onResume()
        if (started) buildRows()
    }

    private fun updateDel() {
        val n = tickCont.size + tickHist.size
        delBtn.text = "Delete Selected ($n)"
        delBtn.visibility = if (selecting) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun startSelect() {
        selecting = true
        selBtn.text = "Done"
        updateDel()
        rowAdapter.notifyDataSetChanged()
        Toast.makeText(this, "Press OK on posters to tick them", Toast.LENGTH_SHORT).show()
    }

    private fun exitSelect() {
        selecting = false
        tickCont.clear()
        tickHist.clear()
        selBtn.text = "Select"
        updateDel()
        rowAdapter.notifyDataSetChanged()
    }

    private fun deleteTicked() {
        val n = tickCont.size + tickHist.size
        if (n == 0) return
        for (id in tickCont) VodLib.clearProgress(this, id)
        for (id in tickHist) VodLib.removeHistory(this, id)
        tickCont.clear()
        tickHist.clear()
        selecting = false
        selBtn.text = "Select"
        Toast.makeText(this, "Deleted $n", Toast.LENGTH_SHORT).show()
        buildRows()
        rv.post { rv.requestFocus() }
    }

    private fun fractions(l: List<VodLib.Entry>): Map<String, Float> =
        l.associate { it.id to (if (it.dur > 0) it.pos.toFloat() / it.dur else 0f) }

    private fun buildRows() {
        val old = HashMap<String, Row>()
        for (r in rows) if (r.kind == 3) old[r.title] = r
        rows.clear()
        val hist = VodLib.watched(this)
        val cont = VodLib.continueList(this)
        if (cont.isNotEmpty()) {
            val r = Row("Continue Watching", 0, "")
            r.items = cont.map { VodLib.toChannel(it) }
            r.progress = fractions(cont)
            rows.add(r)
        }
        // Always show My Favorites so it's easy to find, even before anything is added.
        val favs = VodLib.favorites(this)
        val fr = Row(if (favs.isEmpty()) "\u2605 My Favorites   (hold OK on a movie or series to add it)" else "\u2605 My Favorites", 1, "")
        fr.items = favs.map { VodLib.toChannel(it) }
        rows.add(fr)
        if (hist.isNotEmpty()) {
            val r = Row("Recently Watched", 2, "")
            r.items = hist.map { VodLib.toChannel(it) }
            rows.add(r)
        }
        rows.add(old["All Movies"] ?: Row("All Movies", 3, "*"))
        val cu = Cust(this, "v")
        var anyClosed = false
        for (g in cu.visibleGroups(cats)) {
            if (cu.closed(g.id)) { anyClosed = true; continue }
            val t = cu.name(g.id, g.title)
            rows.add(old[t] ?: Row(t, 3, g.id))
        }
        unlockBtn.visibility = if (anyClosed) android.view.View.VISIBLE else android.view.View.GONE
        // Forget ticks on posters that are no longer in their row.
        tickCont.retainAll(cont.map { it.id }.toSet())
        tickHist.retainAll(hist.map { it.id }.toSet())
        // Select only when there is something to tick.
        if (cont.isEmpty() && hist.isEmpty() && selecting) { selecting = false; selBtn.text = "Select" }
        selBtn.visibility = if (cont.isEmpty() && hist.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        updateDel()
        rowAdapter.notifyDataSetChanged()
    }

    private fun loadRow(r: Row) {
        r.loading = true
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try { Store.api?.vodList(r.catId, 1, "") } catch (e: Exception) { null }
            }
            r.loading = false
            r.items = res?.first ?: emptyList()
            r.pages = res?.second ?: 1
            r.page = 1
            val idx = rows.indexOf(r)
            if (idx >= 0) {
                if (r.items!!.isEmpty()) {
                    rows.removeAt(idx)
                    rowAdapter.notifyItemRemoved(idx)
                } else {
                    rowAdapter.notifyItemChanged(idx)
                }
            }
        }
    }

    private fun chooseSort() {
        TvDialog(this)
            .setTitle("Sort By")
            .setItems(VodLib.sortNames.toTypedArray()) { _, w ->
                Prefs.setVsort(this, w)
                Store.api?.vodSort = VodLib.sortKeys[w]
                sortBtn.text = "Sort: " + VodLib.sortNames[w]
                for (r in rows) {
                    if (r.kind == 3) {
                        r.items = null
                        r.loading = false
                        r.page = 1
                        r.pages = 1
                        r.loadingMore = false
                    }
                }
                rowAdapter.notifyDataSetChanged()
            }
            .show()
    }

    /** Hold OK on a poster: favorite toggle plus remove from Continue Watching / Recently Watched. */
    private fun itemMenu(kind: Int, ch: Channel) {
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        val isFav = VodLib.isFav(this, ch.id)
        labels.add(if (isFav) "Remove from My Favorites" else "Add to My Favorites")
        acts.add {
            VodLib.toggleFav(this, ch)
            buildRows()
        }
        if (kind == 0) {
            labels.add("Remove from Continue Watching")
            acts.add { VodLib.clearProgress(this, ch.id); buildRows() }
        }
        if (kind == 0 || kind == 2) {
            labels.add("Remove from Recently Watched")
            acts.add { VodLib.removeHistory(this, ch.id); buildRows() }
        }
        TvDialog(this)
            .setTitle(ch.name)
            .setItems(labels.toTypedArray()) { _, w -> acts[w]() }
            .show()
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_MENU) {
            searchBtn.requestFocus()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun loadMore(r: Row) {
        if (r.kind != 3 || r.loadingMore || r.loading || r.page >= r.pages) return
        val cur = r.items ?: return
        r.loadingMore = true
        val next = r.page + 1
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try { Store.api?.vodList(r.catId, next, "") } catch (e: Exception) { null }
            }
            r.loadingMore = false
            if (res == null) return@launch
            r.page = next
            r.pages = res.second
            val combined = cur + res.first
            r.items = combined
            val idx = rows.indexOf(r)
            if (idx >= 0) {
                val vh = rv.findViewHolderForAdapterPosition(idx) as? RowVH
                if (vh != null) vh.pa.append(combined, cur.size) else rowAdapter.notifyItemChanged(idx)
            }
            if (res.first.isEmpty()) loadMore(r)
        }
    }

    private inner class RowAdapter : RecyclerView.Adapter<RowVH>() {
        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowVH {
            val ctx: Context = this@VodHomeActivity
            val box = LinearLayout(ctx)
            box.orientation = LinearLayout.VERTICAL
            box.clipChildren = false
            box.setPadding(ctx.dp(8), ctx.dp(6), 0, ctx.dp(6))
            val title = TextView(ctx)
            title.setTextColor(Ui.WHITE)
            title.textSize = 18f
            title.setPadding(ctx.dp(8), 0, 0, ctx.dp(2))
            val inner = RecyclerView(ctx)
            inner.layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
            inner.clipChildren = false
            inner.clipToPadding = false
            inner.setPadding(ctx.dp(4), ctx.dp(8), ctx.dp(4), ctx.dp(8))
            inner.itemAnimator = null
            var holder: RowVH? = null
            val pa = PosterAdapter(
                onFocus = { ch ->
                    hTitle.text = ch.name
                    hInfo.text = ch.info.replace("\n", " ").take(260)
                },
                onClick = { ch -> VodLib.openItem(ctx, ch) },
                onLong = { ch ->
                    val pos = holder?.bindingAdapterPosition ?: -1
                    itemMenu(if (pos >= 0 && pos < rows.size) rows[pos].kind else 3, ch)
                },
                onTick = { ch, on ->
                    val pos = holder?.bindingAdapterPosition ?: -1
                    val kind = if (pos >= 0 && pos < rows.size) rows[pos].kind else 3
                    val set = if (kind == 0) tickCont else if (kind == 2) tickHist else null
                    if (set != null) { if (on) set.add(ch.id) else set.remove(ch.id) }
                    updateDel()
                }
            )
            inner.adapter = pa
            box.addView(title)
            box.addView(inner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            box.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            val vh = RowVH(box, title, pa)
            holder = vh
            inner.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val lm = recyclerView.layoutManager as LinearLayoutManager
                    if (lm.findLastVisibleItemPosition() >= pa.itemCount - 6) {
                        val p = vh.bindingAdapterPosition
                        if (p >= 0 && p < rows.size) loadMore(rows[p])
                    }
                }
            })
            return vh
        }

        override fun onBindViewHolder(h: RowVH, position: Int) {
            val r = rows[position]
            val tt = if (r.items == null) r.title + "   (loading...)" else r.title
            h.title.text = if (tt.startsWith("\u2605")) InfoPanel.withStar(tt.removePrefix("\u2605").trim(), true) else tt
            if (r.kind == 0 || r.kind == 2) h.pa.setCheckable(r.items ?: emptyList(), r.progress, if (r.kind == 0) tickCont else tickHist, selecting)
            else h.pa.set(r.items ?: emptyList(), r.progress)
            if (r.items == null && !r.loading) loadRow(r)
        }
    }
}
