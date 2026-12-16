package com.livetvnow.player

import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** TV series: seasons first, then episodes. */
class SeriesActivity : AppCompatActivity() {
    /** Applies the customer's custom remote buttons (Settings > Remote buttons). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = super.dispatchKeyEvent(KeyMap.translate(this, event))

    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var heading: TextView
    private var series: Channel? = null
    private var level = 0
    private var season: JSONObject? = null
    private var items: List<JSONObject> = emptyList()
    private var oldStyle = false
    private lateinit var favBtn: TextView

    private fun updateFav() {
        val s2 = series ?: return
        favBtn.text = if (VodLib.isFav(this, s2.id)) "Remove from favorites" else "Add to favorites"
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val t = (convertView as? TextView) ?: TextView(this@SeriesActivity)
            t.text = labelFor(items[position], position)
            t.textSize = 17f
            t.setTextColor(Ui.rowText(Ui.WHITE))
            Ui.rowBg(this@SeriesActivity)?.let { t.background = it }
            t.setPadding(dp(20), dp(14), dp(16), dp(14))
            return t
        }
    }

    private fun labelFor(o: JSONObject, idx: Int): String = Episodes.labelFor(o, idx, level == 0 && !oldStyle)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)
        val s = Store.seriesItem
        if (s == null || Store.api == null) { finish(); return }
        series = s

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = Ui.bg()
        heading = TextView(this)
        heading.setTextColor(Ui.WHITE)
        heading.textSize = 22f
        heading.text = s.name
        heading.setPadding(dp(16), dp(12), dp(16), dp(2))
        status = TextView(this)
        status.setTextColor(Ui.MUTED)
        status.textSize = 12f
        status.maxLines = 4
        status.setPadding(dp(16), 0, dp(16), dp(6))
        list = ListView(this)
        list.divider = null
        list.selector = Ui.listSelector()
        list.adapter = adapter
        val hrow = LinearLayout(this)
        hrow.orientation = LinearLayout.HORIZONTAL
        hrow.gravity = android.view.Gravity.CENTER_VERTICAL
        hrow.addView(heading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        favBtn = btn(this, "") {
            val s2 = series
            if (s2 != null) {
                val added = VodLib.toggleFav(this, s2)
                android.widget.Toast.makeText(this, if (added) "Added to My Favorites" else "Removed from My Favorites", android.widget.Toast.LENGTH_SHORT).show()
                updateFav()
            }
        }
        updateFav()
        hrow.addView(favBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(12) })
        hrow.addView(ClockView(this).also { it.setPadding(0, 0, dp(16), 0) })
        root.addView(hrow)
        root.addView(status)
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        list.setOnItemClickListener { _, _, pos, _ -> onPick(pos) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (level == 1) {
                    level = 0
                    season = null
                    load()
                } else finish()
            }
        })
        load()
    }

    private fun load() {
        val s = series ?: return
        status.text = "Loading..."
        heading.text = if (level == 1) s.name + "  -  " + (season?.optString("name") ?: "") else s.name
        // A season kept the classic way (one entry with a list of episode numbers, as IPGuys does): show those
        // numbers straight away, as STBEmu's episode picker does. Asking the portal for children here returns an
        // unrelated list on such portals.
        // Only for items the portal does not flag as a series (is_series=1 series, like TIPTOP's and FIERCE's, keep
        // their seasons and episodes exactly as before).
        val flagged = try { JSONObject(s.raw).optString("is_series") == "1" } catch (e: Exception) { false }
        if (level == 0 && !flagged) {
            val arr: JSONArray? = try { JSONObject(s.raw).optJSONArray("series") } catch (e: Exception) { null }
            if (arr != null && arr.length() > 0) {
                val l = ArrayList<JSONObject>()
                for (i in 0 until arr.length()) l.add(JSONObject().put("name", "Episode " + arr.optString(i)).put("n", arr.optString(i)))
                oldStyle = true
                items = inOrder(l)
                adapter.notifyDataSetChanged()
                status.text = ""
                list.requestFocus()
                return
            }
        }
        lifecycleScope.launch {
            val q = "movie_id=${s.id}&season_id=${season?.optString("id") ?: "0"}&episode_id=0"
            val res = withContext(Dispatchers.IO) {
                try { Store.api?.vodChildren(q) } catch (e: Exception) { null }
            }
            var found: List<JSONObject> = res ?: emptyList()
            oldStyle = false
            if (found.isEmpty() && level == 0) {
                // Older portals: the series entry itself carries a list of episode numbers.
                try {
                    val arr: JSONArray? = JSONObject(s.raw).optJSONArray("series")
                    if (arr != null && arr.length() > 0) {
                        val l = ArrayList<JSONObject>()
                        for (i in 0 until arr.length()) {
                            l.add(JSONObject().put("name", "Episode " + arr.optString(i)).put("n", arr.optString(i)))
                        }
                        found = l
                        oldStyle = true
                    }
                } catch (e: Exception) {
                }
            }
            items = inOrder(found)
            adapter.notifyDataSetChanged()
            status.text = if (found.isEmpty())
                "Nothing found. Portal said: " + Profiles.scrub(this@SeriesActivity, Store.api?.lastRaw ?: "")
            else ""
            list.requestFocus()
        }
    }

    private fun inOrder(l: List<JSONObject>): List<JSONObject> = Episodes.inOrder(l)

    private fun onPick(pos: Int) {
        val o = items[pos]
        val s = series ?: return
        if (level == 0 && !oldStyle && (o.optString("is_season") == "1" || o.optString("is_season") == "true" || o.optBoolean("is_season", false))) {
            level = 1
            season = o
            load()
            return
        }
        val all = ArrayList<Channel>()
        for (i in items.indices) all.add(chFor(s, items[i], i))
        Store.playlist = all
        Store.playIndex = pos
        startActivity(android.content.Intent(this, PlayerActivity::class.java))
    }

    private fun chFor(s: Channel, o: JSONObject, pos: Int): Channel =
        Episodes.chFor(s, season, o, pos, oldStyle, level == 0 && !oldStyle, items)

}
