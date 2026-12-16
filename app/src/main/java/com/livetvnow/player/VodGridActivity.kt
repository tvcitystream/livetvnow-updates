package com.livetvnow.player

import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TiviMate-style movies & series: a full screen of posters for one category.
 * Left (from the first column) or Back slides the category list in; pick one and it slides away.
 * More posters load as you scroll down.
 */
class VodGridActivity : AppCompatActivity() {
    private val swipe by lazy { PanelSwipe(this, { try { openPanel() } catch (e: Exception) { } }, { try { closePanel() } catch (e: Exception) { } }) }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        swipe.feed(ev)
        return super.dispatchTouchEvent(ev)
    }

    /** Applies the customer's custom remote buttons (Settings > Remote buttons). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val e = KeyMap.translate(this, event)
        // Menu puts the cursor on the Search button (OK searches; the other top buttons are a press away).
        if (e.keyCode == KeyEvent.KEYCODE_MENU) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) searchTop.requestFocus()
            return true
        }
        // Left on a poster in the first column opens the categories.
        if (::panel.isInitialized && e.action == KeyEvent.ACTION_DOWN && e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && panel.visibility != View.VISIBLE) {
            val f = gridItem(currentFocus)
            if (f != null) {
                val pos = grid.getChildAdapterPosition(f)
                if (pos == RecyclerView.NO_POSITION || pos % span == 0) { openPanel(); return true }
            }
        }
        // Down on the bottom row (or Right on the last poster) while more are still loading: stay put instead of
        // letting focus jump up to the buttons at the top, which made the list scroll up and down.
        if (::panel.isInitialized && e.action == KeyEvent.ACTION_DOWN &&
            (e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN || e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            val f = gridItem(currentFocus)
            if (f != null) {
                val pos = grid.getChildAdapterPosition(f)
                if (pos != RecyclerView.NO_POSITION) {
                    val blocked = if (e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) pos + span >= items.size && pos / span >= (items.size - 1) / span
                    else pos == items.size - 1
                    if (blocked) { loadMore(); return true }
                }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    /**
     * The grid cell holding the focused view. Since the tick boxes (2.5.1) each poster sits inside a cell with its tick
     * box, so the poster itself is no longer directly in the grid (that broke Left to the categories).
     */
    private fun gridItem(v: View?): View? {
        var c: View? = v
        while (c != null) {
            val p = c.parent
            if (p === grid) return c
            c = p as? View
        }
        return null
    }

    private class Cat(val id: String, val title: String)

    private val FAV = "__fav"
    private val CONT = "__cont"
    private val HIST = "__hist"

    private var cats: List<Cat> = listOf(Cat(FAV, "★ My Favorites"), Cat(CONT, "Continue Watching"), Cat(HIST, "Recently Watched"), Cat("*", "Recently Added"))
    private var catIndex = 3
    private val items = ArrayList<Channel>()
    private var page = 0
    private var totalPages = 1
    private var loading = false
    private var gen = 0
    private var span = 6

    private lateinit var searchTop: TextView
    private lateinit var grid: RecyclerView
    private lateinit var panel: LinearLayout
    private lateinit var catList: ListView
    private lateinit var catUp: TextView
    private lateinit var catDown: TextView
    private lateinit var title: TextView
    private lateinit var hTitle: TextView
    private lateinit var hInfo: TextView
    private lateinit var status: TextView
    private lateinit var posters: PosterAdapter
    private lateinit var delBtn: TextView
    /** Posters ticked in Continue Watching / Recently Watched (only one of those is on screen at a time). */
    private val ticked = HashSet<String>()
    private var tickCat = ""
    /** Progress bars of the Continue Watching list on screen (kept for Select). */
    private var currentProg: Map<String, Float> = emptyMap()
    /** Select is on (Continue Watching / Recently Watched): tick boxes show, OK ticks. */
    private var selecting = false
    private lateinit var selBtn: TextView

    private val catAdapter = object : BaseAdapter() {
        override fun getCount() = cats.size
        override fun getItem(p: Int) = cats[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val t = (convertView as? TextView) ?: TextView(this@VodGridActivity)
            val ct = cats[position].title
            t.text = if (ct.startsWith("★")) InfoPanel.withStar(ct.removePrefix("★").trim(), true) else ct
            t.textSize = 18f
            t.setSingleLine(true)
            t.ellipsize = TextUtils.TruncateAt.END
            t.setPadding(dp(18), dp(12), dp(12), dp(12))
            t.setTextColor(Ui.rowText(if (position == catIndex) Ui.GREEN else Ui.WHITE))
            Ui.rowBgLine(this@VodGridActivity)?.let { t.background = it }
            return t
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)
        if (Store.api == null) { finish(); return }
        Store.api?.vodSort = VodLib.sortKeys[Prefs.vsort(this).coerceIn(0, 2)]

        val frame = FrameLayout(this)
        frame.background = Ui.bg()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        // ---- top bar ----
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(20), dp(14), dp(16), dp(4))
        title = TextView(this)
        title.setTextColor(Ui.WHITE)
        title.textSize = 22f
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        title.setOnClickListener { openPanel() }
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(btn(this, "◀ Categories") { openPanel() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(10) })
        // Sort: newest added, A-Z, rating (same choices as the classic movie screen); reloads the open category.
        lateinit var sortB: TextView
        sortB = btn(this, "Sort: " + VodLib.sortNames[Prefs.vsort(this).coerceIn(0, 2)]) {
            TvDialog(this)
                .setTitle("Sort By")
                .setSingleChoiceItems(VodLib.sortNames.toTypedArray(), Prefs.vsort(this).coerceIn(0, 2)) { d, w ->
                    d.dismiss()
                    Prefs.setVsort(this, w)
                    Store.api?.vodSort = VodLib.sortKeys[w]
                    sortB.text = "Sort: " + VodLib.sortNames[w]
                    reload()
                }
                .show()
        }
        top.addView(sortB, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(10) })
        searchTop = btn(this, "Search") { startActivity(Intent(this, VodActivity::class.java).putExtra("focusSearch", true)) }
        top.addView(searchTop, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(10) })
        // Select (Continue Watching / Recently Watched): tick boxes appear; Done or Back hides them again.
        selBtn = btn(this, "Select") { if (selecting) exitSelect() else startSelect() }
        selBtn.visibility = View.GONE
        top.addView(selBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(10) })
        // Shows while Select is on.
        delBtn = btn(this, "Delete Selected") { deleteTicked() }
        delBtn.visibility = View.GONE
        top.addView(delBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(10) })
        top.addView(ClockView(this))
        col.addView(top)

        // ---- highlighted title ----
        hTitle = TextView(this)
        hTitle.setTextColor(Ui.WHITE)
        hTitle.textSize = 18f
        hTitle.setSingleLine(true)
        hTitle.ellipsize = TextUtils.TruncateAt.END
        hTitle.setPadding(dp(20), dp(2), dp(20), 0)
        hInfo = TextView(this)
        hInfo.setTextColor(Ui.MUTED)
        hInfo.textSize = 13f
        hInfo.maxLines = 2
        hInfo.minLines = 2
        hInfo.ellipsize = TextUtils.TruncateAt.END
        hInfo.setPadding(dp(20), 0, dp(20), dp(4))
        status = TextView(this)
        status.setTextColor(Ui.GREEN)
        status.textSize = 13f
        status.setPadding(dp(20), 0, dp(20), dp(2))
        col.addView(hTitle)
        col.addView(hInfo)
        col.addView(status)

        // ---- poster grid ----
        val wDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        span = maxOf(3, ((wDp - 32) / 158).toInt())
        grid = RecyclerView(this)
        grid.layoutManager = GridLayoutManager(this, span)
        grid.clipToPadding = false
        grid.clipChildren = false
        grid.setPadding(dp(16), dp(8), dp(16), dp(24))
        grid.itemAnimator = null
        posters = PosterAdapter(
            onFocus = { ch ->
                hTitle.text = InfoPanel.withStar(ch.name, VodLib.isFav(this, ch.id))
                hInfo.text = ch.info.replace("\n", " ").take(260)
            },
            onClick = { ch -> VodLib.openItem(this, ch) },
            onLong = { ch -> itemMenu(ch) },
            onTick = { ch, on ->
                if (on) ticked.add(ch.id) else ticked.remove(ch.id)
                updateDel()
            }
        )
        grid.adapter = posters
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val lm = rv.layoutManager as GridLayoutManager
                if (lm.findLastVisibleItemPosition() >= items.size - span * 3) loadMore()
            }
        })
        col.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        frame.addView(col, FrameLayout.LayoutParams(-1, -1))

        // ---- slide-in categories ----
        panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.setBackgroundColor(Ui.PANEL)
        panel.elevation = dp(12).toFloat()
        val pt = TextView(this)
        pt.text = "Categories"
        pt.setTextColor(Ui.WHITE)
        pt.textSize = 20f
        pt.setTypeface(null, android.graphics.Typeface.BOLD)
        pt.setPadding(dp(18), dp(16), dp(16), dp(8))
        panel.addView(pt)
        catUp = ListHints.marker(this, true)
        catDown = ListHints.marker(this, false)
        panel.addView(catUp)
        catList = ListView(this)
        catList.divider = null
        catList.selector = Ui.listSelector()
        catList.adapter = catAdapter
        catList.setOnItemClickListener { _, _, pos, _ ->
            val go = {
                catIndex = pos
                catAdapter.notifyDataSetChanged()
                closePanel()
                reload()
            }
            if (Cust(this, "v").closed(cats[pos].id)) Parental.ask(this, true) { go() } else go()
        }
        catList.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && ev.action == KeyEvent.ACTION_DOWN) { closePanel(); true }
            // Stay in the panel at the first / last group, so fast scrolling can't jump out and leave it stuck open.
            else if (code == KeyEvent.KEYCODE_DPAD_UP && catList.selectedItemPosition <= 0) true
            else if (code == KeyEvent.KEYCODE_DPAD_DOWN && catList.selectedItemPosition >= catList.count - 1) true
            else false
        }
        panel.addView(catList, LinearLayout.LayoutParams(-1, 0, 1f))
        panel.addView(catDown)
        ListHints.bind(catList, catUp, catDown)
        panel.visibility = View.GONE
        frame.addView(panel, FrameLayout.LayoutParams(dp(320), -1, Gravity.START))
        setContentView(frame)
        // If focus still ends up outside the open panel, it closes so it never gets stuck.
        frame.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (panel.visibility == View.VISIBLE && now != null && !inPanel(now)) closePanel(false)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (panel.visibility == View.VISIBLE) closePanel() else if (selecting) exitSelect() else finish()
            }
        })

        reload()
        // Provider categories
        lifecycleScope.launch {
            val c = withContext(Dispatchers.IO) {
                try { Store.api?.vodCategories() } catch (e: Exception) { null }
            }
            if (c != null) {
                Store.vodCats = c
                rebuildCats()
            } else if (cats.size <= 4) {
                status.text = "Could not load categories. This service may not offer movies."
            }
        }
    }

    /** Provider categories with your names, hidden groups and locks applied (changes show straight away). */
    private fun rebuildCats() {
        val c = Store.vodCats
        if (c.isEmpty()) return
        val cu = Cust(this, "v")
        cats = cats.take(4) + cu.visibleGroups(c)
            .map { Cat(it.id, it.title + (if (cu.locked.contains(it.id)) "  [locked]" else "")) }
        if (catIndex >= cats.size) catIndex = 0
        catAdapter.notifyDataSetChanged()
    }

    override fun onResume() {
        super.onResume()
        if (::catList.isInitialized && cats.size > 4) rebuildCats()
        // Favorites / Continue Watching / Recently Watched change after watching something.
        if (::grid.isInitialized && cats.getOrNull(catIndex)?.id?.startsWith("__") == true) reload()
    }

    private fun openPanel() {
        if (panel.visibility == View.VISIBLE) return
        panel.visibility = View.VISIBLE
        panel.translationX = -dp(320).toFloat()
        panel.animate().translationX(0f).setDuration(180).start()
        catList.requestFocus()
        ListHints.openAt(catList, catIndex, catUp, catDown)
    }

    private fun closePanel(refocus: Boolean = true) {
        if (panel.visibility != View.VISIBLE) return
        panel.animate().translationX(-dp(320).toFloat()).setDuration(150).withEndAction { panel.visibility = View.GONE }.start()
        if (refocus) grid.post { (grid.layoutManager?.findViewByPosition(0) ?: grid).requestFocus() }
    }

    private fun inPanel(v: View): Boolean {
        if (v === panel) return true
        var p: android.view.ViewParent? = v.parent
        while (p != null) { if (p === panel) return true; p = p.parent }
        return false
    }

    /** Hold OK on a poster: favorites, and removing it from Continue Watching / Recently Watched (as the rows screen does). */
    private fun itemMenu(ch: Channel) {
        val cat = cats.getOrNull(catIndex)?.id
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        labels.add(if (VodLib.isFav(this, ch.id)) "Remove from My Favorites" else "Add to My Favorites")
        acts.add {
            val added = VodLib.toggleFav(this, ch)
            Toast.makeText(this, if (added) "Added to My Favorites" else "Removed from My Favorites", Toast.LENGTH_SHORT).show()
            if (cat == FAV) reload()
        }
        if (cat == CONT) {
            labels.add("Remove from Continue Watching")
            acts.add { VodLib.clearProgress(this, ch.id); reload() }
        }
        if (cat == CONT || cat == HIST) {
            labels.add("Remove from Recently Watched")
            acts.add { VodLib.removeHistory(this, ch.id); reload() }
        }
        TvDialog(this)
            .setTitle(ch.name)
            .setItems(labels.toTypedArray()) { _, w -> acts[w]() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateDel() {
        delBtn.text = "Delete Selected (" + ticked.size + ")"
        delBtn.visibility = if (selecting) View.VISIBLE else View.GONE
    }

    private fun canSelect(): Boolean = cats.getOrNull(catIndex)?.id.let { it == CONT || it == HIST } && items.isNotEmpty()

    private fun startSelect() {
        if (!canSelect()) return
        selecting = true
        selBtn.text = "Done"
        posters.setCheckable(ArrayList(items), currentProg, ticked, true)
        updateDel()
        Toast.makeText(this, "Press OK on posters to tick them", Toast.LENGTH_SHORT).show()
    }

    private fun exitSelect() {
        selecting = false
        ticked.clear()
        selBtn.text = "Select"
        if (canSelect()) posters.setCheckable(ArrayList(items), currentProg, ticked, false)
        updateDel()
    }

    private fun deleteTicked() {
        val cat = cats.getOrNull(catIndex)?.id
        val n = ticked.size
        if (n == 0) return
        for (id in ticked) if (cat == CONT) VodLib.clearProgress(this, id) else if (cat == HIST) VodLib.removeHistory(this, id)
        ticked.clear()
        selecting = false
        selBtn.text = "Select"
        Toast.makeText(this, "Deleted $n", Toast.LENGTH_SHORT).show()
        reload()
        grid.post { (grid.layoutManager?.findViewByPosition(0) ?: grid).requestFocus() }
    }

    private fun reload() {
        gen++
        loading = false
        items.clear()
        page = 0
        totalPages = 1
        val c = cats.getOrNull(catIndex) ?: return
        title.text = c.title.replace("  [locked]", "")
        hTitle.text = ""
        hInfo.text = ""
        when (c.id) {
            FAV, CONT, HIST -> {
                val l = when (c.id) {
                    FAV -> VodLib.favorites(this)
                    CONT -> VodLib.continueList(this)
                    else -> VodLib.watched(this)
                }
                items.addAll(l.map { VodLib.toChannel(it) })
                totalPages = 1
                page = 1
                val prog = if (c.id == CONT) l.associate { it.id to (if (it.dur > 0) it.pos.toFloat() / it.dur else 0f) } else emptyMap()
                // Continue Watching / Recently Watched: Select at the top shows a tick box above each poster.
                if (tickCat != c.id) { ticked.clear(); tickCat = c.id; selecting = false; selBtn.text = "Select" }
                ticked.retainAll(items.map { it.id }.toSet())
                currentProg = prog
                if (items.isEmpty() && selecting) { selecting = false; selBtn.text = "Select" }
                if (c.id == FAV) { ticked.clear(); selecting = false; posters.set(ArrayList(items), prog) } else posters.setCheckable(ArrayList(items), prog, ticked, selecting)
                selBtn.visibility = if (c.id != FAV && items.isNotEmpty()) View.VISIBLE else View.GONE
                updateDel()
                status.text = if (items.isEmpty()) (if (c.id == FAV) "No favorites yet. Hold OK on a poster to add it." else "Nothing here yet.") else ""
                grid.scrollToPosition(0)
            }
            else -> {
                ticked.clear()
                selecting = false
                selBtn.text = "Select"
                selBtn.visibility = View.GONE
                updateDel()
                posters.set(ArrayList(), emptyMap())
                loadMore()
            }
        }
    }

    private fun loadMore() {
        val c = cats.getOrNull(catIndex) ?: return
        if (c.id.startsWith("__") || loading || page >= totalPages) return
        loading = true
        val g = gen
        val want = page + 1
        status.text = if (items.isEmpty()) "Loading..." else "Loading more..."
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try { Store.api?.vodList(c.id, want, "") } catch (e: Exception) { null }
            }
            if (g != gen) return@launch
            loading = false
            if (res == null) {
                status.text = "Could not load. Portal said: " + Profiles.scrub(this@VodGridActivity, (Store.api?.lastRaw ?: "").take(120))
                return@launch
            }
            page = want
            totalPages = maxOf(res.second, want)
            if (res.first.isEmpty()) totalPages = page
            val first = items.isEmpty()
            val from = items.size
            items.addAll(res.first)
            // Adding a page only inserts the new posters, so the one you're on keeps its focus (no jump to the top).
            if (first) posters.set(ArrayList(items), emptyMap()) else posters.append(ArrayList(items), from)
            val tot = Store.api?.vodTotal ?: 0
            status.text = if (items.isEmpty()) "Nothing in this category."
            else "${items.size}" + (if (tot > 0) " of $tot" else "") + "     ◀ Left: categories     Hold OK: favorite"
            if (first) grid.post { grid.layoutManager?.findViewByPosition(0)?.requestFocus() }
            // Fill at least two screens so scrolling feels endless.
            if (items.size < span * 4 && page < totalPages) loadMore()
        }
    }
}
