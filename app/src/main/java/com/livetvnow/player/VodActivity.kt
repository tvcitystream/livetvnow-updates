package com.livetvnow.player

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Video on demand: categories on the left, movies on the right, search, endless paging. */
class VodActivity : AppCompatActivity() {
    /** Applies the customer's custom remote buttons (Settings > Remote buttons). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val e = KeyMap.translate(this, event)
        // Menu jumps straight to the search box from anywhere on this screen.
        if (e.keyCode == android.view.KeyEvent.KEYCODE_MENU && ::search.isInitialized) {
            if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0) focusSearch()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun focusSearch() {
        search.requestFocus()
        search.setSelection(search.text.length)
        val im = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        search.post { im.showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
    }

    private lateinit var catList: ListView
    private lateinit var list: ListView
    private lateinit var search: EditText
    private lateinit var sortBtn: android.widget.TextView
    private lateinit var recentBtn: android.widget.TextView
    private lateinit var status: TextView
    private val favCat = Genre("__fav", "\u2605 My Favorites")
    private var cats: List<Genre> = listOf(favCat, Genre("*", "All Movies"))
    private var catIndex = 1
    private val items = ArrayList<Channel>()
    private var page = 0
    private var totalPages = 1
    private var loading = false
    private var gen = 0
    private val itemAdapter = ItemAdapter()
    private val catAdapter = CatAdapter()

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
        top.setPadding(dp(12), dp(8), dp(12), dp(8))
        val title = TextView(this)
        title.text = "Video on Demand"
        title.setTextColor(Ui.WHITE)
        title.textSize = 22f
        title.setSingleLine(true)
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        search = field(this, "Search movies and series (press Search)", true)
        search.inputType = InputType.TYPE_CLASS_TEXT
        search.imeOptions = EditorInfo.IME_ACTION_SEARCH
        // A little narrower than before, with a gap after the title, so "Video on Demand" isn't squeezed by the Recent button.
        top.addView(search, LinearLayout.LayoutParams(dp(270), ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginStart = dp(16) })
        // Recent searches (Settings > System > Search History): pick one to search it again.
        recentBtn = btn(this, "Recent") { showRecent() }
        top.addView(recentBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginStart = dp(8) })
        updateRecentBtn()
        sortBtn = btn(this, "Sort: " + VodLib.sortNames[Prefs.vsort(this).coerceIn(0, 2)]) { }
        sortBtn.setOnClickListener {
            TvDialog(this)
                .setTitle("Sort By")
                .setItems(VodLib.sortNames.toTypedArray()) { _, w ->
                    Prefs.setVsort(this, w)
                    Store.api?.vodSort = VodLib.sortKeys[w]
                    sortBtn.text = "Sort: " + VodLib.sortNames[w]
                    reload()
                }
                .show()
        }
        val sbl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        sbl.marginStart = dp(8)
        top.addView(ClockView(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginStart = dp(14) })
        top.addView(sortBtn, sbl)
        root.addView(top)

        status = TextView(this)
        status.setTextColor(Ui.MUTED)
        status.textSize = 14f
        status.setPadding(dp(16), 0, dp(16), dp(4))
        root.addView(status)

        val body = LinearLayout(this)
        body.orientation = LinearLayout.HORIZONTAL
        catList = ListView(this)
        list = ListView(this)
        for (lv in listOf(catList, list)) {
            lv.divider = null
            lv.selector = Ui.listSelector()
            lv.setBackgroundColor(Ui.listBg())
        }
        catList.setBackgroundColor(Ui.PANEL)
        catList.adapter = catAdapter
        list.adapter = itemAdapter
        body.addView(catList, LinearLayout.LayoutParams(dp(250), ViewGroup.LayoutParams.MATCH_PARENT))
        body.addView(list, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        if (intent.getBooleanExtra("focusSearch", false)) search.post { focusSearch() }

        catList.setOnItemClickListener { _, _, pos, _ ->
            val go = {
                catIndex = pos
                catAdapter.notifyDataSetChanged()
                reload()
                list.requestFocus()
            }
            if (Cust(this, "v").closed(cats[pos].id)) Parental.ask(this, true) { go() } else go()
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            VodLib.openItem(this, items[pos])
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            val it0 = items[pos]
            val added = VodLib.toggleFav(this, it0)
            android.widget.Toast.makeText(this, if (added) "Added to My Favorites" else "Removed from My Favorites", android.widget.Toast.LENGTH_SHORT).show()
            if (cats[catIndex].id == favCat.id) reload() else itemAdapter.notifyDataSetChanged()
            true
        }
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: AbsListView?, state: Int) {}
            override fun onScroll(v: AbsListView?, first: Int, visible: Int, total: Int) {
                if (total > 0 && first + visible >= total - 3) loadMore()
            }
        })
        search.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                Prefs.addSearch(this, "vod", search.text.toString())
                updateRecentBtn()
                reload()
                list.requestFocus()
                true
            } else false
        }

        status.text = "Loading categories..."
        lifecycleScope.launch {
            val api = Store.api
            val c = withContext(Dispatchers.IO) {
                try { api?.vodCategories() } catch (e: Exception) { null }
            }
            if (c != null) {
                Store.vodCats = c
                val cu = Cust(this@VodActivity, "v")
                cats = listOf(favCat, Genre("*", "All Movies")) +
                    cu.visibleGroups(c).map { Genre(it.id, it.title + (if (cu.locked.contains(it.id)) "  [locked]" else "")) }
            }
            catAdapter.notifyDataSetChanged()
            reload()
        }
    }

    private fun updateRecentBtn() {
        recentBtn.visibility = if (Prefs.searchHist(this) && Prefs.searches(this, "vod").isNotEmpty()) View.VISIBLE else View.GONE
    }

    /** Recent button: the Recent Searches page. Picking a search there searches it here. */
    private val recentPage = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
        updateRecentBtn()
        val q = res.data?.getStringExtra("q")
        if (res.resultCode == RESULT_OK && !q.isNullOrBlank()) {
            search.setText(q)
            search.setSelection(search.text.length)
            Prefs.addSearch(this, "vod", q)
            reload()
            list.requestFocus()
        }
    }

    private fun showRecent() {
        recentPage.launch(Intent(this, RecentSearchActivity::class.java))
    }

    private fun reload() {
        gen++
        loading = false
        items.clear()
        page = 0
        totalPages = 1
        itemAdapter.notifyDataSetChanged()
        loadMore()
    }

    private fun loadMore() {
        if (loading || page >= totalPages) return
        loading = true
        val g = gen
        val next = page + 1
        val cat = cats[catIndex].id
        val q = search.text.toString()
        if (cat == favCat.id) {
            val favs = VodLib.favorites(this).map { VodLib.toChannel(it) }
                .filter { q.isBlank() || it.name.contains(q.trim(), ignoreCase = true) }
            items.addAll(favs)
            page = 1
            totalPages = 1
            loading = false
            itemAdapter.notifyDataSetChanged()
            status.text = if (favs.isEmpty()) "No favorites yet. Hold OK on a movie or series to add it."
            else "${favs.size} favorites     Hold OK on a title to remove it"
            return
        }
        status.text = "Loading..."
        lifecycleScope.launch {
            val api = Store.api
            val r = withContext(Dispatchers.IO) {
                try { api?.vodList(cat, next, q) } catch (e: Exception) { null }
            }
            if (g != gen) return@launch
            loading = false
            if (r == null) {
                status.text = "Could not load movies. This service may not offer video on demand."
                return@launch
            }
            page = next
            totalPages = r.second
            items.addAll(r.first)
            itemAdapter.notifyDataSetChanged()
            val tot = Store.api?.vodTotal ?: 0
            status.text = if (items.isEmpty()) "No movies found"
            else "${items.size} loaded" + (if (tot > 0) " of $tot" else "") + "     Hold OK on a title to add or remove a favorite"
            if (items.size < 40 && page < totalPages) loadMore()
        }
    }

    private inner class ItemAdapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val h: RowHolder
            val v: View
            if (convertView == null) {
                h = RowHolder(this@VodActivity, true)
                v = h.root
                v.tag = h
            } else {
                v = convertView
                h = convertView.tag as RowHolder
            }
            val it = items[position]
            h.num.visibility = View.GONE
            h.star.visibility = View.GONE
            h.next.visibility = View.GONE
            h.name.text = InfoPanel.withStar(it.name, VodLib.isFav(this@VodActivity, it.id))
            h.now.text = it.info.replace("\n", " ").take(300)
            h.now.visibility = if (it.info.isBlank()) View.GONE else View.VISIBLE
            Logos.load(h.logo, Store.api?.posterUrl(it.logo), 330)
            return v
        }
    }

    private inner class CatAdapter : BaseAdapter() {
        override fun getCount() = cats.size
        override fun getItem(position: Int) = cats[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val t = (convertView as? TextView) ?: TextView(this@VodActivity)
            val ct = cats[position].title
            t.text = if (ct.startsWith("\u2605")) InfoPanel.withStar(ct.removePrefix("\u2605").trim(), true) else ct
            t.textSize = 19f
            t.setSingleLine(true)
            t.ellipsize = TextUtils.TruncateAt.END
            t.setPadding(dp(16), dp(14), dp(12), dp(14))
            t.setTextColor(Ui.rowText(if (position == catIndex) Ui.GREEN else Ui.WHITE))
            Ui.rowBgLine(this@VodActivity)?.let { t.background = it }
            return t
        }
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized && cats.getOrNull(catIndex)?.id == favCat.id) reload()
        if (::recentBtn.isInitialized) updateRecentBtn()
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_MENU) {
            search.requestFocus()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
