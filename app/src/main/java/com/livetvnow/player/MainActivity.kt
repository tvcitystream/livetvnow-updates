package com.livetvnow.player

import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/** Channel logo that sits against the left edge (vertically centred), so it hugs the channel number. */
class StartLogoView(ctx: Context) : ImageView(ctx) {
    private val m = android.graphics.Matrix()
    init { scaleType = ScaleType.MATRIX }
    private fun fit() {
        val d = drawable ?: return
        val vw = (width - paddingLeft - paddingRight).toFloat()
        val vh = (height - paddingTop - paddingBottom).toFloat()
        val dw = d.intrinsicWidth.toFloat(); val dh = d.intrinsicHeight.toFloat()
        if (vw <= 0 || vh <= 0 || dw <= 0 || dh <= 0) return
        val s = minOf(vw / dw, vh / dh)
        m.setScale(s, s)
        m.postTranslate(0f, (vh - dh * s) / 2f)
        imageMatrix = m
    }
    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) { super.setImageDrawable(drawable); fit() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); fit() }
}

class RowHolder(ctx: Context, vod: Boolean = false, val style: Int = 0) {
    val root = LinearLayout(ctx)
    val num = TextView(ctx)
    val logo: ImageView = if (vod) ImageView(ctx) else StartLogoView(ctx)
    val name = TextView(ctx)
    val now = TextView(ctx)
    val next = TextView(ctx)
    val star = TextView(ctx)
    val catchup = TextView(ctx)
    /** Live rows: small start times above the titles, and a thin line between what's on now and next. */
    val nowTime = TextView(ctx)
    val nextTime = TextView(ctx)
    val divider = android.view.View(ctx)
    val line = LinearLayout(ctx)
    val nextBox = LinearLayout(ctx)

    init {
        root.orientation = LinearLayout.HORIZONTAL
        root.gravity = Gravity.CENTER_VERTICAL
        root.minimumHeight = ctx.dp(if (vod) 150 else when (style) { 2 -> 40; 1 -> 50; else -> 62 })
        root.setPadding(ctx.dp(if (vod) 8 else 2), ctx.dp(if (vod) 4 else 3), ctx.dp(8), ctx.dp(if (vod) 4 else 3))
        (if (vod) Ui.rowBg(ctx) else Ui.rowBgLine(ctx))?.let { root.background = it }
        num.setTextColor(Ui.MUTED)
        num.textSize = if (vod) 20f else 18f
        num.gravity = if (vod) Gravity.CENTER else (Gravity.CENTER_VERTICAL or Gravity.END)
        if (!vod) num.setPadding(0, 0, ctx.dp(4), 0)
        root.addView(num, LinearLayout.LayoutParams(ctx.dp(if (vod) 64 else 46), ViewGroup.LayoutParams.WRAP_CONTENT))
        if (vod) logo.scaleType = ImageView.ScaleType.CENTER_CROP
        val lp = if (vod) LinearLayout.LayoutParams(ctx.dp(100), ctx.dp(150)) else if (style == 2) LinearLayout.LayoutParams(ctx.dp(50), ctx.dp(30)) else if (style == 1) LinearLayout.LayoutParams(ctx.dp(56), ctx.dp(34)) else LinearLayout.LayoutParams(ctx.dp(62), ctx.dp(40))
        lp.marginEnd = ctx.dp(if (vod) 14 else 10)
        root.addView(logo, lp)
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        name.setTextColor(Ui.WHITE); name.textSize = if (vod) 23f else if (style == 2) 20f else if (style == 1) 19f else 18f
        if (!vod) name.includeFontPadding = false
        name.setSingleLine(true); name.ellipsize = TextUtils.TruncateAt.END
        if (vod) {
            now.setTextColor(Ui.MUTED); now.textSize = 16f
            now.maxLines = 4; now.ellipsize = TextUtils.TruncateAt.END
        } else {
            now.setTextColor(Ui.GREEN); now.textSize = if (style == 1) 16.5f else 15f
            now.setSingleLine(true); now.ellipsize = TextUtils.TruncateAt.END
            now.includeFontPadding = false
        }
        next.setTextColor(if (vod) Ui.MUTED else Ui.TEXT2); next.textSize = if (style == 1) 16.5f else 15f
        if (vod) next.textSize = 16f
        next.setSingleLine(true); next.ellipsize = TextUtils.TruncateAt.END
        if (!vod) next.includeFontPadding = false
        if (!vod && style == 1) {
            // Compact rows: the next program's start time sits at the right end of the channel name line, above the
            // next title, in the space that is free there. A long channel name is shortened with "..." before it.
            val nameRow = LinearLayout(ctx)
            nameRow.orientation = LinearLayout.HORIZONTAL
            nameRow.gravity = Gravity.CENTER_VERTICAL
            nameRow.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val tlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            tlp.marginStart = ctx.dp(10)
            nameRow.addView(nextTime, tlp)
            col.addView(nameRow)
        } else col.addView(name)
        if (vod) {
            col.addView(now); col.addView(next)
        } else {
            // Live rows: what's on now (green) and, to its right on the same line, what's on next (time + title, grey).
            line.orientation = LinearLayout.HORIZONTAL
            //   CTV 4K cc
            //   1:00 – 3:30 AM   |  3:30 AM
            //   Die Hard         |  Cash Cab
            // What's on now takes only the room it needs (up to 62% of the line); next starts after the divider.
            for (t in listOf(nowTime, nextTime)) {
                t.textSize = 11.5f
                t.includeFontPadding = false
                t.setSingleLine(true)
                t.setTextColor(Ui.MUTED)
            }
            // Compact rows: no time above "now" (the next program's time goes on the name line instead), so the row stays short.
            if (style == 1) nowTime.visibility = android.view.View.GONE
            line.orientation = LinearLayout.HORIZONTAL
            line.setPadding(0, ctx.dp(1), 0, 0)
            val nowBox = LinearLayout(ctx)
            nowBox.orientation = LinearLayout.VERTICAL
            nowBox.addView(nowTime)
            nowBox.addView(now)
            // Now and next in two even columns, so every "next" lines up and they never crowd each other.
            line.addView(nowBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.46f))
            divider.setBackgroundColor((Ui.MUTED and 0x00FFFFFF) or 0x88000000.toInt())
            val dlp = LinearLayout.LayoutParams(ctx.dp(2), ViewGroup.LayoutParams.MATCH_PARENT)
            dlp.marginStart = ctx.dp(20); dlp.marginEnd = ctx.dp(20)
            dlp.topMargin = ctx.dp(2); dlp.bottomMargin = ctx.dp(2)
            line.addView(divider, dlp)
            nextBox.orientation = LinearLayout.VERTICAL
            if (style != 1) nextBox.addView(nextTime)
            nextBox.addView(next)
            line.addView(nextBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.54f))
            if (style != 2) col.addView(line)
        }
        root.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (Ui.STB) {
            // STBEmu look: white number box with dark digits, text that turns dark on the silver highlight.
            // The box follows its row: white normally, blue (white digits) when the row is highlighted.
            num.isDuplicateParentStateEnabled = true
            num.setTextColor(Ui.numText())
            num.background = Ui.numBox(ctx)
            name.setTextColor(Ui.rowText(Ui.WHITE))
            now.setTextColor(Ui.rowText(if (vod) Ui.MUTED else Ui.GREEN))
            next.setTextColor(Ui.rowText(Ui.MUTED))
            nowTime.setTextColor(Ui.rowText(Ui.MUTED))
            nextTime.setTextColor(Ui.rowText(Ui.MUTED))
        }
        catchup.text = "\u21BA"
        catchup.setTextColor(android.graphics.Color.parseColor("#FF9800"))   // orange, like the catch-up mark on other STB apps
        catchup.textSize = if (vod) 24f else 18f
        catchup.setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
        catchup.visibility = android.view.View.GONE
        root.addView(catchup)
        star.text = "★"
        star.setTextColor(Ui.YELLOW)
        star.textSize = if (vod) 24f else 18f
        star.setPadding(ctx.dp(4), 0, ctx.dp(8), 0)
        root.addView(star)
    }
}

class MainActivity : AppCompatActivity() {
    private val swipe by lazy { PanelSwipe(this, { try { openCats() } catch (e: Exception) { } }, { try { closeCats() } catch (e: Exception) { } }) }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        swipe.feed(ev)
        return super.dispatchTouchEvent(ev)
    }

    /** Applies the customer's custom remote buttons (Settings > Remote buttons). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = super.dispatchKeyEvent(KeyMap.translate(this, event))

    private lateinit var catList: ListView
    private lateinit var catUp: TextView
    private lateinit var catDown: TextView
    private lateinit var chList: ListView
    private var cats: List<Pair<String, String>> = emptyList()
    private var catIndex = 0
    private var shown: List<Channel> = emptyList()
    /** The group the last previewed channel was shown in (for Previous Channel after a group change). */
    private var lastPreviewList: List<Channel> = emptyList()
    private var lastUpRepeat = 0L
    // Main Page Layout (default): the channel list sits on the left and the preview and info on the right.
    private lateinit var bodyRow: LinearLayout
    private lateinit var leftPanel: LinearLayout
    private lateinit var listWrap: FrameLayout
    private var basePw = 0
    private var swapped = false
    private var numW = 0
    private var favSet: Set<String> = emptySet()
    private lateinit var banner: TextView
    // Preview window (left side) and the slide-over category menu
    private lateinit var pv: PlayerView
    private lateinit var catPanel: LinearLayout
    private lateinit var numBox: TextView
    private lateinit var pvName: TextView
    private lateinit var pvNow: TextView
    private lateinit var pvTime: TextView
    private lateinit var pvBar: android.widget.ProgressBar
    private lateinit var pvDesc: TextView
    private lateinit var pvHint: TextView
    private lateinit var catLabel: TextView
    /** Boxes in the name, now/next, description and hint under "All Channels," down to the bottom of the screen. */
    private lateinit var infoBox: LinearLayout
    /** Small line under the date, on the "by Andrellicom" line: which channel is playing while you scroll. */
    private lateinit var pvPlaying: TextView
    /** Shown in place of the list when a category has no channels (e.g. Favorites before any are added). */
    private lateinit var emptyMsg: TextView
    private var player: ExoPlayer? = null
    private var previewId = ""
    private var previewJob: kotlinx.coroutines.Job? = null
    private lateinit var guideBtn: TextView
    private val chAdapter = ChAdapter()
    private val catAdapter = CatAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Stalker.model = Prefs.stbModel(this)
        Ui.load(this)
        if (Store.channels.isEmpty() || Store.api == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        Updater.checkOnStart(this)
        buildCats()

        favSet = HashSet(Prefs.favs(this))
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = Ui.bg()

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        // Extra top/side padding keeps the header clear of TV overscan and the phone status bar.
        top.setPadding(dp(20), dp(16), dp(20), dp(8))
        val brand = LinearLayout(this)
        brand.orientation = LinearLayout.VERTICAL
        val title = TextView(this)
        title.text = "LiveTVNow"
        title.setTextColor(Ui.WHITE)
        title.textSize = 24f
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        title.setSingleLine(true)
        title.includeFontPadding = true
        brand.addView(title)
        val by = TextView(this)
        by.text = "by Andrellicom"
        by.setTextColor(Ui.MUTED)
        by.textSize = 12f
        by.setSingleLine(true)
        brand.addView(by)
        // Title keeps its full width; the space after it absorbs any shortage instead.
        // The date lines up with the "LiveTVNow" title (same baseline), not with the middle of the two lines.
        brand.baselineAlignedChildIndex = 0
        top.addView(brand, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.gravity = Gravity.TOP })
        // Date and time beside the name (the old search box is gone: the Search button searches everything).
        val clk = ClockView(this)
        val cl0 = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        cl0.gravity = Gravity.TOP
        cl0.marginStart = dp(22)
        top.addView(clk, cl0)
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val bl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        // Five header buttons: a little less space around each (same text size) so Remind fits beside the date.
        bl.marginStart = dp(6)
        guideBtn = btn(this, "Live TV Guide") { openGuide() }
        top.addView(guideBtn, bl)
        val vodBtn = btn(this, "Video on Demand") {
            // Settings > Appearance > Movie screen: grid (TiviMate style, default) or rows (classic).
            startActivity(Intent(this, if (Prefs.vodStyle(this) == 0) VodGridActivity::class.java else VodHomeActivity::class.java))
        }
        top.addView(vodBtn, bl)
        val searchBtn = btn(this, "Search") { startActivity(Intent(this, SearchActivity::class.java)) }
        top.addView(searchBtn, bl)
        val remindBtn = btn(this, "Remind") { openReminders() }
        top.addView(remindBtn, bl)
        val settingsBtn = btn(this, "Settings") { SettingsDialog.show(this, null, null) }
        top.addView(settingsBtn, bl)
        for (i in 0 until top.childCount) {
            val v = top.getChildAt(i)
            if (v is TextView && v.isFocusable) v.setPadding(dp(12), v.paddingTop, dp(12), v.paddingBottom)
        }
        // Down from any of the header buttons goes straight to the channel list, whichever side it's on, instead of
        // Android's default focus search (which, for a button not directly above the list, needed Left pressed first).
        val toList = View.OnKeyListener { _, code, ev ->
            if (code != KeyEvent.KEYCODE_DPAD_DOWN || ev.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
            chList.requestFocus()
        }
        for (b in listOf(guideBtn, vodBtn, searchBtn, remindBtn, settingsBtn)) b.setOnKeyListener(toList)
        // Search is the most used button: wider than the others so it stands out.
        searchBtn.setPadding(dp(24), searchBtn.paddingTop, dp(24), searchBtn.paddingBottom)
        // "Playing: ..." floats under the date (on the "by Andrellicom" line), right-aligned to the date's end. It sits on
        // top of the header rather than inside it, so the header, the date and the preview keep their exact places.
        val topWrap = FrameLayout(this)
        topWrap.addView(top, FrameLayout.LayoutParams(-1, -2))
        pvPlaying = TextView(this)
        pvPlaying.setTextColor(Ui.GREEN)
        pvPlaying.textSize = 12f
        pvPlaying.setSingleLine(true)
        pvPlaying.ellipsize = TextUtils.TruncateAt.END
        pvPlaying.gravity = Gravity.END
        topWrap.addView(pvPlaying, FrameLayout.LayoutParams(0, -2, Gravity.TOP or Gravity.START))
        root.addView(topWrap)

        banner = TextView(this)
        banner.setTextColor(Ui.GREEN)
        banner.textSize = 14f
        banner.setPadding(dp(16), 0, dp(16), dp(4))
        banner.text = "Updating channels and guide..."
        banner.visibility = View.GONE
        root.addView(banner)

        // ---- body: preview + info on the left, channels on the right, categories slide over from the left ----
        val frame = FrameLayout(this)
        val body = LinearLayout(this)
        body.orientation = LinearLayout.HORIZONTAL
        catList = ListView(this)
        chList = ListView(this)
        for (lv in listOf(catList, chList)) {
            lv.divider = null
            lv.selector = Ui.listSelector()
            lv.setBackgroundColor(Ui.listBg())
        }
        catList.setBackgroundColor(Ui.PANEL)
        catList.adapter = catAdapter
        chList.adapter = chAdapter

        val left = LinearLayout(this)
        left.orientation = LinearLayout.VERTICAL
        // No gap under the info box: its bottom edge now sits level with the bottom border of the last row beside it.
        left.setPadding(dp(16), dp(4), dp(6), 0)
        val pw = minOf(dp(440), resources.displayMetrics.widthPixels * 40 / 100)
        // Previews never switch the TV into HDR mode (that blanks the screen while you browse).
        pv = layoutInflater.inflate(R.layout.sdr_player, null) as PlayerView
        pv.useController = false
        pv.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        pv.setBackgroundColor(android.graphics.Color.BLACK)
        pv.setOnClickListener { openPreviewFull() }
        left.addView(pv, LinearLayout.LayoutParams(pw, pw * 9 / 16))
        catLabel = TextView(this)
        catLabel.setTextColor(Ui.MUTED)
        catLabel.textSize = 14f
        catLabel.setPadding(0, dp(10), 0, dp(2))
        catLabel.setOnClickListener { openCats() }
        left.addView(catLabel)
        pvName = TextView(this); pvName.setTextColor(Ui.GREEN); pvName.textSize = 22f
        pvName.setTypeface(null, android.graphics.Typeface.BOLD); pvName.setSingleLine(true); pvName.ellipsize = TextUtils.TruncateAt.END
        pvNow = TextView(this); pvNow.setTextColor(Ui.WHITE); pvNow.textSize = 18f; pvNow.maxLines = 2
        pvTime = TextView(this); pvTime.setTextColor(Ui.MUTED); pvTime.textSize = 14f
        pvBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        pvBar.max = 100
        pvBar.progressTintList = android.content.res.ColorStateList.valueOf(Ui.GREEN)
        pvBar.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Ui.PANEL2)
        pvDesc = TextView(this); pvDesc.setTextColor(Ui.TEXT2); pvDesc.textSize = 14f
        pvDesc.maxLines = 4; pvDesc.ellipsize = TextUtils.TruncateAt.END
        pvDesc.setPadding(dp(8), dp(6), dp(8), dp(6))
        // Everything from here down to the bottom of the screen sits in one boxed area (Row Borders toggle;
        // the box itself refreshes in showInfo(), same as the description's own border used to).
        infoBox = LinearLayout(this)
        infoBox.orientation = LinearLayout.VERTICAL
        infoBox.setPadding(dp(6), dp(10), dp(6), dp(4))
        infoBox.addView(pvName); infoBox.addView(pvNow); infoBox.addView(pvTime)
        infoBox.addView(pvBar, LinearLayout.LayoutParams(pw, dp(5)).also { it.topMargin = dp(4); it.bottomMargin = dp(6) })
        infoBox.addView(pvDesc, LinearLayout.LayoutParams(pw, ViewGroup.LayoutParams.WRAP_CONTENT))
        val hint = TextView(this)
        pvHint = hint
        hint.text = "OK: preview     OK again: full screen     Hold OK: favorite\n\u25C0 Left: categories     Right \u25B6: catch-up     Back: full screen"
        hint.setTextColor(Ui.MUTED)
        hint.textSize = 12f
        hint.setPadding(0, dp(10), 0, 0)
        infoBox.addView(hint)
        left.addView(infoBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        body.addView(left, LinearLayout.LayoutParams(pw + dp(28), ViewGroup.LayoutParams.MATCH_PARENT))
        // Once the header is laid out, size the preview so its right edge lines up with where the date starts.
        clk.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                // Playing line: same width as the date, just under it (only changed when the date moved or resized).
                if (clk.width > 0) {
                    val plp = pvPlaying.layoutParams as FrameLayout.LayoutParams
                    if (plp.width != clk.width || plp.leftMargin != clk.left || plp.topMargin != clk.bottom) {
                        plp.width = clk.width; plp.leftMargin = clk.left; plp.topMargin = clk.bottom
                        pvPlaying.layoutParams = plp
                    }
                }
                if (swapped) return   // on the right the preview keeps its own fixed size
                val at = IntArray(2); clk.getLocationOnScreen(at)
                val lat = IntArray(2); left.getLocationOnScreen(lat)
                if (at[0] <= 0 || left.width <= 0) return
                // Keeps listening: the date's position moves a little as the clock text changes width.
                val aligned = (at[0] - lat[0] - left.paddingLeft - dp(4)).coerceIn(dp(240), dp(520))
                // Half way between the original size and the date line (half of what was taken off, given back).
                val npw = if (aligned < pw) aligned + (pw - aligned) / 2 else aligned
                if (Math.abs(npw - pv.layoutParams.width) < dp(6)) return
                (pv.layoutParams as LinearLayout.LayoutParams).let { it.width = npw; it.height = npw * 9 / 16; pv.layoutParams = it }
                (pvBar.layoutParams as LinearLayout.LayoutParams).let { it.width = npw; pvBar.layoutParams = it }
                (pvDesc.layoutParams as LinearLayout.LayoutParams).let { it.width = npw; pvDesc.layoutParams = it }
                (left.layoutParams as LinearLayout.LayoutParams).let { it.width = npw + left.paddingLeft + left.paddingRight; left.layoutParams = it }
            }
        })
        val chWrap = FrameLayout(this)
        chWrap.addView(chList, FrameLayout.LayoutParams(-1, -1))
        emptyMsg = TextView(this)
        emptyMsg.setTextColor(Ui.rowText(Ui.WHITE))
        emptyMsg.textSize = 18f
        emptyMsg.setPadding(dp(20), dp(16), dp(20), dp(16))
        emptyMsg.isFocusable = true
        emptyMsg.isClickable = true
        emptyMsg.background = focusBg(this, Ui.PANEL2, 10)
        emptyMsg.setOnClickListener { openCats() }
        emptyMsg.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) { if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) openCats(); true } else false
        }
        emptyMsg.visibility = View.GONE
        chWrap.addView(emptyMsg, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).also { it.setMargins(dp(8), dp(8), dp(8), 0) })
        body.addView(chWrap, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        bodyRow = body; leftPanel = left; listWrap = chWrap; basePw = pw
        applySide()
        frame.addView(body, FrameLayout.LayoutParams(-1, -1))

        // Category menu: hidden until Left is pressed, then slides over the preview side.
        catPanel = LinearLayout(this)
        catPanel.orientation = LinearLayout.VERTICAL
        catPanel.setBackgroundColor(Ui.PANEL)
        catPanel.elevation = dp(12).toFloat()
        val ct = TextView(this)
        ct.text = "Categories"
        ct.setTextColor(Ui.WHITE)
        ct.textSize = 18f
        ct.setTypeface(null, android.graphics.Typeface.BOLD)
        ct.setPadding(dp(16), dp(12), dp(16), dp(8))
        catPanel.addView(ct)
        catUp = ListHints.marker(this, true)
        catDown = ListHints.marker(this, false)
        catPanel.addView(catUp)
        catPanel.addView(catList, LinearLayout.LayoutParams(-1, 0, 1f))
        catPanel.addView(catDown)
        ListHints.bind(catList, catUp, catDown)
        catPanel.visibility = View.GONE
        frame.addView(catPanel, FrameLayout.LayoutParams(dp(300), -1, Gravity.START))
        numBox = TextView(this)
        numBox.setTextColor(Ui.WHITE)
        numBox.textSize = 26f
        numBox.setTypeface(null, android.graphics.Typeface.BOLD)
        numBox.setBackgroundColor(0xDD000000.toInt())
        numBox.setPadding(dp(18), dp(10), dp(18), dp(10))
        numBox.elevation = dp(16).toFloat()
        numBox.visibility = View.GONE
        frame.addView(numBox, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(12), dp(16), 0) })
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        catList.setOnItemClickListener { _, _, pos, _ ->
            // Like a MAG box / STBEmu: leaving a locked category locks it again (the password is asked every time).
            val cu0 = Cust(this, "l")
            if (!cu0.isLocked(cats[pos].first)) Parental.unlocked = false
            val go = {
                catIndex = pos
                Prefs.setLastCat(this, cats[pos].first)
                catAdapter.notifyDataSetChanged()
                refresh()
                closeCats()
                val t = startRow()
                chList.setSelection(t)
                // The list re-lays itself out after the change and as focus returns: make sure it ends on that row.
                chList.post { if (chList.selectedItemPosition != t && t < shown.size) chList.setSelection(t) }
            }
            if (Cust(this, "l").closed(cats[pos].first)) Parental.ask(this, true) { go() } else go()
        }
        // First OK plays the channel in the preview; OK again on the same channel opens it full screen.
        chList.setOnItemClickListener { _, _, pos, _ ->
            val ch = shown.getOrNull(pos) ?: return@setOnItemClickListener
            if (ch.id == previewId && player != null) openPreviewFull() else preview(pos)
        }
        chList.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                showInfo(shown.getOrNull(pos))
                // Remember where you were in this category (saved when the screen pauses).
                shown.getOrNull(pos)?.let { ch -> cats.getOrNull(catIndex)?.first?.let { catCh[it] = ch.id } }
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        // Left on a channel = slide the categories in; Right = catch-up for that channel.
        chList.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) openCats()
                true
            } else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) {
                    val pos = chList.selectedItemPosition
                    val ch = shown.getOrNull(pos)
                    if (ch != null) Catchup.pick(this, ch) { p -> watchArchive(pos, p) }
                }
                true
            } else false
        }
        catList.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && ev.action == KeyEvent.ACTION_DOWN) { closeCats(); true }
            // Holding Up stops on the first group instead of racing into the buttons at the top (the panel then
            // couldn't be closed); letting go and pressing Up again (even right away) goes up to the menu.
            else if (code == KeyEvent.KEYCODE_DPAD_UP && catList.selectedItemPosition <= 0) {
                if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount > 0) lastUpRepeat = ev.eventTime
                // A fresh press goes straight to the top buttons (Android's own search would stop first on
                // something hidden behind the panel, which took two presses).
                if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0 && ev.eventTime - lastUpRepeat >= 150) guideBtn.requestFocus()
                true
            }
            else if (code == KeyEvent.KEYCODE_DPAD_DOWN && catList.selectedItemPosition >= catList.count - 1) true
            else false
        }
        // If focus still ends up outside the open panel, the panel closes so it never gets stuck.
        frame.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (catPanel.visibility == View.VISIBLE && now != null && !isInside(now, catPanel)) closeCats(false)
        }
        // Back: closes the categories if they're open, otherwise goes full screen on the channel you were watching full
        // screen before you came to this page. A preview alone never changes it (only OK again, which opens full screen).
        // Before anything was watched full screen it uses the preview, then the last one watched. Never the highlighted row.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (catPanel.visibility == View.VISIBLE) { closeCats(); return }
                // Empty category (nothing to go full screen on): open the categories so you can leave it.
                if (shown.isEmpty()) { openCats(); return }
                val target = Prefs.fullCh(this@MainActivity).ifEmpty { previewId }.ifEmpty { Prefs.lastCh(this@MainActivity) }
                val list = listOf(shown, lastPreviewList, Store.playlist, Store.channels).firstOrNull { l -> l.any { it.id == target } } ?: return
                if (target == previewId && player != null) { openPreviewFull(list); return }
                // The channel you were previewing becomes the "previous channel", so Previous Channel jumps to it.
                if (previewId.isNotEmpty() && previewId != target) { Store.prevId = previewId; Store.prevList = lastPreviewList }
                Store.playlist = list
                Store.playIndex = list.indexOfFirst { it.id == target }
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java))
            }
        })
        chList.setOnItemLongClickListener { _, _, pos, _ ->
            val added = Prefs.toggleFav(this, shown[pos].id)
            favSet = HashSet(Prefs.favs(this))
            Toast.makeText(this, if (added) "Added to Favorites" else "Removed from Favorites", Toast.LENGTH_SHORT).show()
            chAdapter.notifyDataSetChanged()
            true
        }

        val lc = Prefs.lastCat(this)
        val ci = cats.indexOfFirst { it.first == lc }
        if (ci > 0 && !Cust(this, "l").closed(lc)) catIndex = ci
        refresh()
        focusList()
        // Start on the channel you were last on in this category (otherwise the first row would overwrite that memory).
        startRow().let { t -> if (t > 0) chList.setSelection(t) }
        val rc = intent.getStringExtra("remind_ch") ?: ""
        if (rc.isNotEmpty() || (intent.getBooleanExtra("autostart", false) && Prefs.autostart(this))) {
            val last = if (rc.isNotEmpty()) rc else Prefs.lastCh(this)
            val idx = Store.channels.indexOfFirst { it.id == last }
            if (last.isNotEmpty() && idx >= 0) {
                Store.playlist = Store.channels
                Store.playIndex = idx
                startActivity(Intent(this, PlayerActivity::class.java))
            }
        }
        lifecycleScope.launch {
            banner.visibility = View.VISIBLE
            if (Store.maybeRefreshChannels(applicationContext)) {
                refresh()
                catAdapter.notifyDataSetChanged()
            }
            // Profiles set up before adult locking existed: read the portal's adult categories once, so they lock now
            // instead of only after the next full channel refresh.
            if (!Prefs.censoredKnown(this@MainActivity)) {
                val a = Store.api
                val ok = a != null && withContext(Dispatchers.IO) {
                    try { a.ensure() && a.genres().isNotEmpty() } catch (e: Exception) { false }
                }
                if (ok && a != null && Store.api === a) {
                    Prefs.setCensored(this@MainActivity, a.censoredIds)
                    Prefs.setPortalPin(this@MainActivity, a.parentPassword)
                    // An adult category with no channels yet (TIPTOP sends them separately): reload the list now.
                    val have = Store.channels.map { it.genreId }.toHashSet()
                    if (a.censoredIds.any { it !in have }) { Store.cacheAt = 0L; Store.maybeRefreshChannels(applicationContext) }
                    refresh()
                    catAdapter.notifyDataSetChanged()
                }
            }
            banner.text = "Loading TV guide..."
            Store.refreshEpg(applicationContext)
            chAdapter.notifyDataSetChanged()
            banner.visibility = View.GONE
        }
    }


    private val tick = Handler(Looper.getMainLooper())
    private val tickRun = object : Runnable {
        override fun run() {
            Reminders.showDue(this@MainActivity) {
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java))
            }
            tick.postDelayed(this, 20000)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::bodyRow.isInitialized) applySide()
        // Activated profiles: is the code still on, and when does the subscription end (once per app start).
        Sub.check(this)
        Tips.maybeShow(this)
        if (Store.channels.isNotEmpty()) {
            favSet = HashSet(Prefs.favs(this))
            // Group changes made anywhere (custom groups, merges, moves, hidden or locked groups) show straight away.
            if (::catPanel.isInitialized) reloadList()
            chAdapter.notifyDataSetChanged()
            val li = shown.indexOfFirst { it.id == Prefs.lastCh(this) }
            if (li >= 0) chList.setSelection(li)
        }
        tick.post(tickRun)
        Store.guideListeners.add(guideArrived)
    }

    /** A channel's guide arrived (portals that give it channel by channel): show it. */
    private val guideArrived: () -> Unit = {
        chAdapter.notifyDataSetChanged()
        showInfo(shown.getOrNull(chList.selectedItemPosition))
    }

    /** Last channel on in each category (category id -> channel id). */
    private val catCh: MutableMap<String, String> by lazy { Prefs.catChannels(this) }

    /** Row to land on when a category opens: the channel you were last on there, else the playing one, else the first. */
    private fun startRow(): Int {
        if (!Prefs.catMemory(this)) return 0
        val last = cats.getOrNull(catIndex)?.first?.let { catCh[it] }
        if (last != null) shown.indexOfFirst { it.id == last }.let { if (it >= 0) return it }
        if (previewId.isNotEmpty()) shown.indexOfFirst { it.id == previewId }.let { if (it >= 0) return it }
        return 0
    }

    override fun onPause() {
        super.onPause()
        Prefs.setCatChannels(this, catCh)
        tick.removeCallbacks(tickRun)
        Store.guideListeners.remove(guideArrived)
    }

    /** The list style (full / smaller rows) changed in Settings: rebuild the rows, keeping the highlighted channel. */
    /**
     * Main Page Layout: list on the left and preview and info on the right (default, every row style), or the
     * old way round if the customer chose that. Does nothing when the side is already right.
     */
    private fun applySide() {
        val want = Prefs.listLeft(this)
        if (want == swapped) return
        swapped = want
        val hadFocus = chList.hasFocus()
        val leftW = basePw + dp(28)
        bodyRow.removeAllViews()
        if (want) {
            // Back to the fixed preview size (the date-aligned sizing only makes sense on the left).
            (pv.layoutParams as LinearLayout.LayoutParams).let { it.width = basePw; it.height = basePw * 9 / 16; pv.layoutParams = it }
            (pvBar.layoutParams as LinearLayout.LayoutParams).let { it.width = basePw; pvBar.layoutParams = it }
            (pvDesc.layoutParams as LinearLayout.LayoutParams).let { it.width = basePw; pvDesc.layoutParams = it }
            leftPanel.setPadding(dp(6), dp(4), dp(16), dp(8))
            bodyRow.addView(listWrap, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            bodyRow.addView(leftPanel, LinearLayout.LayoutParams(leftW, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            leftPanel.setPadding(dp(16), dp(4), dp(6), dp(8))
            bodyRow.addView(leftPanel, LinearLayout.LayoutParams(leftW, ViewGroup.LayoutParams.MATCH_PARENT))
            bodyRow.addView(listWrap, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        if (hadFocus) chList.requestFocus()
    }

    fun relayoutList() {
        val p = chList.selectedItemPosition
        applySide()
        chList.adapter = chAdapter
        if (p > 0) chList.setSelection(p)
        showInfo(shown.getOrNull(chList.selectedItemPosition))
    }

    fun reloadList() {
        refresh()
        catAdapter.notifyDataSetChanged()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 && numBuf.length < 5) {
            numBuf += (keyCode - KeyEvent.KEYCODE_0).toString()
            numBox.text = "Channel  $numBuf"
            numBox.visibility = View.VISIBLE
            numHandler.removeCallbacks(numRun)
            numHandler.postDelayed(numRun, 1500)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            guideBtn.requestFocus()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** Plays a past program of the channel at pos full screen. */
    /** Remind button: the Reminders page (see, watch, tick and delete reminders; Find a Program sets new ones). */
    private fun openReminders() {
        startActivity(Intent(this, ReminderActivity::class.java))
    }

    /** Search the guide on all channels (past 2 hours, on now, coming up). */
    private fun searchGuide() {
        GuideSearch.show(this, { ch -> openFound(ch, null) }, { ch, p -> openFound(ch, p) })
    }

    /** A channel picked in Search: show it in the list (All Channels if it isn't in this category) and open it. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val id = intent.getStringExtra("open_ch") ?: return
        val p = Store.pendingArchive
        val ch = Store.channels.firstOrNull { it.id == id } ?: return
        if (shown.none { it.id == id }) {
            val ai = cats.indexOfFirst { it.first == "all" }
            if (ai >= 0) {
                catIndex = ai
                Prefs.setLastCat(this, "all")
                catAdapter.notifyDataSetChanged()
                refresh()
            }
        }
        closeCats(false)
        val i = shown.indexOfFirst { it.id == id }
        if (i >= 0) { chList.setSelection(i); chList.requestFocus() }
        openFound(ch, p)
    }

    private fun openFound(ch: Channel, p: Program?) {
        val list = if (shown.any { it.id == ch.id }) shown else Store.channels
        Store.playlist = list
        Store.playIndex = list.indexOfFirst { it.id == ch.id }.coerceAtLeast(0)
        Store.pendingArchive = p
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun watchArchive(pos: Int, p: Program) {
        Store.playlist = shown
        Store.playIndex = pos
        Store.pendingArchive = p
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun openCats() {
        if (catPanel.visibility == View.VISIBLE) return
        catPanel.visibility = View.VISIBLE
        catPanel.translationX = -dp(300).toFloat()
        catPanel.animate().translationX(0f).setDuration(180).start()
        catList.requestFocus()
        ListHints.openAt(catList, catIndex, catUp, catDown)
    }

    private fun closeCats(refocus: Boolean = true) {
        if (catPanel.visibility != View.VISIBLE) return
        catPanel.animate().translationX(-dp(300).toFloat()).setDuration(150).withEndAction { catPanel.visibility = View.GONE }.start()
        if (refocus) focusList()
    }

    /** Focus on the channel list, or on the "no channels" message when the category is empty. */
    private fun focusList() {
        if (shown.isEmpty() && ::emptyMsg.isInitialized) emptyMsg.requestFocus() else chList.requestFocus()
    }

    /** "Playing: 5  CTV" under the date while something plays in the preview. */
    private fun updatePlaying() {
        if (!::pvPlaying.isInitialized) return
        val ch = if (previewId.isNotEmpty() && player != null) Store.channels.firstOrNull { it.id == previewId } else null
        pvPlaying.text = if (ch != null) "Playing:  " + Num.of(this, ch) + "  " + Num.name(this, ch) else ""
    }

    private fun isInside(v: View, parent: View): Boolean {
        var p: android.view.ViewParent? = v.parent
        if (v === parent) return true
        while (p != null) { if (p === parent) return true; p = p.parent }
        return false
    }

    // ----- Channel number: number keys on the remote jump to that channel -----
    private var numBuf = ""
    private val numHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val numRun = Runnable {
        val n = numBuf.toIntOrNull()
        numBuf = ""
        numBox.visibility = View.GONE
        if (n != null) goToNumber(n)
    }

    /** Selects and previews channel n in the list (or opens it full screen if it is in another group). */
    private fun goToNumber(n: Int) {
        // Two channels with the same number (a renumbered group overlapping the provider's numbers): asks which one.
        Num.pick(this, n, shown, { android.widget.Toast.makeText(this, "No Channel $n", android.widget.Toast.LENGTH_SHORT).show() }) { ch ->
            val i = shown.indexOfFirst { it.id == ch.id }
            if (i >= 0) {
                closeCats()
                chList.setSelection(i)
                chList.requestFocus()
                preview(i)
            } else {
                val cu = Cust(this, "l")
                val g = cu.groupOf(ch)
                if (cu.closed(g) || cu.closed(ch.genreId)) Parental.ask(this, true) { openFound(ch, null) } else openFound(ch, null)
            }
        }
    }

    /** Shows the focused channel's program info under the preview. */
    private fun showInfo(ch: Channel?) {
        if (ch == null) return
        // Same outline as Row Borders on the channel list; follows that toggle (null/no border when it's off).
        // One box now, from under "All Channels" to the bottom of the screen, instead of just the description.
        infoBox.background = Ui.boxLine(this)
        pvName.text = InfoPanel.withStar(Num.of(this, ch).toString() + "   " + Num.name(this, ch), favSet.contains(ch.id))
        val n = Store.nowNext(ch).first
        if (n != null) {
            val now = System.currentTimeMillis() / 1000
            pvNow.text = n.title
            pvTime.text = Ui.fmtTime(n.start) + " - " + Ui.fmtTime(n.stop) + "     " + maxOf(0L, (n.stop - now) / 60) + " min left"
            pvBar.progress = (((now - n.start) * 100) / maxOf(1L, n.stop - n.start)).toInt()
            pvBar.visibility = View.VISIBLE
            pvDesc.text = n.desc
        } else {
            pvNow.text = "No program information"
            pvTime.text = ""
            pvBar.visibility = View.INVISIBLE
            pvDesc.text = ""
        }
        if (Prefs.listStyle(this) == 2) {
            // Smallest rows: instead of the description, what's on and coming up on this channel (6 lines).
            val nowS = System.currentTimeMillis() / 1000
            val up = (Store.epg[ch.id] ?: emptyList()).filter { it.stop > nowS }.sortedBy { it.start }.take(6)
            if (up.size < 6) Store.wantShort(ch.id)
            pvDesc.maxLines = 6
            pvDesc.textSize = 16f
            pvDesc.text = up.joinToString("\n") { Ui.fmtTime(it.start) + " - " + (if (it.title.length > 30) it.title.take(29) + "\u2026" else it.title) }
            pvHint.visibility = View.GONE
            // The schedule list above stays full size; everything above it gives up a little room instead - the
            // channel number/name shrinks a bit (not as much as before), the now-playing title shrinks a bit and
            // is capped to one line, and the padding/gaps around them are trimmed - so all 6 lines still fit.
            pvName.textSize = 19f
            pvNow.textSize = 15f
            pvNow.maxLines = 1
            pvDesc.setPadding(dp(8), dp(2), dp(8), dp(2))
            infoBox.setPadding(dp(6), dp(4), dp(6), dp(4))
            (pvBar.layoutParams as? LinearLayout.LayoutParams)?.let { it.topMargin = dp(2); pvBar.layoutParams = it }
        } else {
            pvDesc.maxLines = 4
            pvDesc.textSize = 14f
            pvHint.visibility = View.VISIBLE
            pvName.textSize = 22f
            pvNow.textSize = 18f
            pvNow.maxLines = 2
            pvDesc.setPadding(dp(8), dp(6), dp(8), dp(6))
            infoBox.setPadding(dp(6), dp(10), dp(6), dp(4))
            (pvBar.layoutParams as? LinearLayout.LayoutParams)?.let { it.topMargin = dp(4); pvBar.layoutParams = it }
        }
    }

    private fun newPlayer(): ExoPlayer {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Stalker.UA)
            .setAllowCrossProtocolRedirects(true)
        val p = ExoPlayer.Builder(this).setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000).setMediaSourceFactory(DefaultMediaSourceFactory(http)).build()
        pv.player = p
        player = p
        ScreenOn.set(this, true)
        return p
    }

    /** Plays a channel in the preview window. */
    private fun preview(pos: Int) {
        val ch = shown.getOrNull(pos) ?: return
        val old = Store.channels.firstOrNull { it.id == previewId }
        if (old != null && old.id != ch.id) { Store.prevId = old.id; Store.prevList = lastPreviewList }
        lastPreviewList = shown
        previewId = ch.id
        Prefs.setLastCh(this, ch.id)
        chAdapter.notifyDataSetChanged()
        showInfo(ch)
        val pl = player ?: newPlayer()
        updatePlaying()
        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            val url = withContext(Dispatchers.IO) {
                try { Store.api?.createLink(ch.cmd, false, ch.id) } catch (e: Exception) { null }
            }
            if (url != null && player === pl) {
                pl.setMediaItem(MediaItem.fromUri(url))
                pl.prepare()
                pl.playWhenReady = true
            } else if (url == null) {
                Toast.makeText(this@MainActivity, "Could not start " + ch.name, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Opens the previewed channel full screen without restarting the picture. */
    private fun openPreviewFull(list: List<Channel> = shown) {
        val idx = list.indexOfFirst { it.id == previewId }
        if (idx < 0) return
        Store.playlist = list
        Store.playIndex = idx
        val pl = player
        if (pl != null && pl.mediaItemCount > 0) {
            pv.player = null
            Store.handoff = Pair(pl, previewId)
            player = null
            previewJob?.cancel()
        }
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    override fun onStart() {
        super.onStart()
        if (!::pv.isInitialized) return
        // Coming back from full screen: keep watching the same channel in the preview.
        val hand = Store.handoff
        Store.handoff = null
        if (hand != null) {
            val idx = shown.indexOfFirst { it.id == hand.second }
            if (idx >= 0 && hand.first.mediaItemCount > 0) {
                player = hand.first
                pv.player = hand.first
                previewId = hand.second
                ScreenOn.set(this, true)
                chList.setSelection(idx)
                showInfo(shown[idx])
                updatePlaying()
                return
            }
            hand.first.release()
        }
        if (previewId.isNotEmpty() && player == null) {
            val idx = shown.indexOfFirst { it.id == previewId }
            if (idx >= 0) preview(idx)
        }
        updatePlaying()
    }

    override fun onStop() {
        super.onStop()
        if (!::pv.isInitialized) return
        previewJob?.cancel()
        pv.player = null
        player?.release()
        player = null
        ScreenOn.set(this, false)
    }

    private fun buildCats() {
        val cu = Cust(this, "l")
        cats = listOf("all" to "All Channels", "fav" to "Favorites") +
            cu.visibleGroups(Store.genres).map { it.id to (it.title + (if (cu.isLocked(it.id)) "  [locked]" else "")) }
        if (catIndex >= cats.size) catIndex = 0
    }

    private fun refresh() {
        buildCats()
        val q = ""
        val c = cats[catIndex].first
        val fav = favSet
        val cu = Cust(this, "l")
        shown = Store.channels.filter { ch ->
            val g = cu.groupOf(ch)
            // Locks follow the channel's own group too, so moving a channel can't get around a lock.
            if (cu.isHidden(g) || cu.closed(g) || cu.closed(ch.genreId)) return@filter false
            val inCat = c == "all" || (c == "fav" && fav.contains(ch.id)) || g == c
            inCat && (q.isEmpty() || ch.name.lowercase().contains(q) || ch.number.toString() == q)
        }
        // Your order and duplicate removal for the group you're in.
        if (c != "all" && c != "fav") shown = cu.arrange(c, shown)
        // All Channels in number order when a group has its own numbers (they sit where their numbers are).
        if (c == "all" && Num.active(this)) shown = shown.sortedBy { Num.of(this, it) }
        val digits = (shown.maxOfOrNull { Num.of(this, it) } ?: 0).toString().length.coerceAtLeast(1)
        numW = dp(digits * 11 + 6)
        chAdapter.notifyDataSetChanged()
        if (::catLabel.isInitialized) catLabel.text = "\u25C0  " + cats[catIndex].second + "   (" + shown.size + " channels)"
        if (::emptyMsg.isInitialized) {
            emptyMsg.text = (if (c == "fav") "No favorites yet. Hold OK on a channel to add it." else "No channels in this category.") +
                "\n\u25C0  Left, OK or Back: categories"
            val wasEmpty = emptyMsg.visibility == View.VISIBLE
            emptyMsg.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            // The list emptied while you were on it (or filled again): keep the focus somewhere you can move from.
            if (shown.isEmpty() && chList.hasFocus()) emptyMsg.requestFocus()
            else if (!shown.isEmpty() && wasEmpty && emptyMsg.hasFocus()) chList.requestFocus()
        }
        updatePlaying()
    }

    private fun openGuide() {
        Store.playlist = if (shown.isEmpty()) Store.channels else shown
        val li = Store.playlist.indexOfFirst { it.id == Prefs.lastCh(this) }
        Store.playIndex = (if (li >= 0) li else chList.selectedItemPosition).coerceIn(0, maxOf(0, Store.playlist.size - 1))
        // One player for all screens: hand the running preview to the guide, so the picture keeps going and there is
        // never a second video player (two at once can run a Fire Stick out of memory). If the guide opens on a
        // different channel it releases this one before starting its own.
        previewJob?.cancel()
        val pl = player
        if (::pv.isInitialized) pv.player = null
        player = null
        if (pl != null) {
            if (pl.mediaItemCount > 0 && previewId.isNotEmpty()) Store.handoff = Pair(pl, previewId) else pl.release()
        }
        startActivity(Intent(this, GuideActivity::class.java))
    }

    private inner class ChAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val h: RowHolder
            val v: View
            if (convertView == null) {
                h = RowHolder(this@MainActivity, false, Prefs.listStyle(this@MainActivity))
                v = h.root
                v.tag = h
            } else {
                v = convertView
                h = convertView.tag as RowHolder
            }
            val ch = shown[position]
            h.num.text = Num.of(this@MainActivity, ch).toString()
            // The channel in the preview (or last watched) gets a ▶ and a highlighted name.
            val on = ch.id == (if (previewId.isNotEmpty()) previewId else Prefs.lastCh(this@MainActivity))
            val nm = Num.name(this@MainActivity, ch)
            h.name.text = if (on) "\u25B6  " + nm else nm
            if (Ui.STB) h.name.setTextColor(Ui.rowText(if (on) Ui.GREEN else Ui.WHITE)) else h.name.setTextColor(if (on) Ui.GREEN else Ui.WHITE)
            Logos.load(h.logo, Store.api?.logoUrl(ch.logo), 140)
            val (n, x) = Store.nowNext(ch)
            if (n == null && h.style != 2) Store.wantShort(ch.id)
            h.now.text = n?.title ?: ""
            h.next.text = x?.title ?: ""
            h.nowTime.text = if (n != null) Ui.fmtTime(n.start) + " \u2013 " + Ui.fmtTime(n.stop) else ""
            h.nextTime.text = if (x != null) Ui.fmtTime(x.start) else ""
            h.line.visibility = if (n != null && h.style != 2) View.VISIBLE else View.GONE
            val hasNext = n != null && x != null
            h.divider.visibility = if (hasNext) View.VISIBLE else View.INVISIBLE
            h.nextBox.visibility = if (hasNext) View.VISIBLE else View.INVISIBLE
            // Number box just wide enough for the longest channel number in this list (less empty space).
            if (numW > 0 && h.num.layoutParams.width != numW) { h.num.layoutParams = h.num.layoutParams.also { it.width = numW } }
            h.star.visibility = if (favSet.contains(ch.id)) View.VISIBLE else View.GONE
            h.catchup.visibility = if (ch.archiveDays > 0) View.VISIBLE else View.GONE
            return v
        }
    }

    private inner class CatAdapter : BaseAdapter() {
        override fun getCount() = cats.size
        override fun getItem(position: Int) = cats[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val t = (convertView as? TextView) ?: TextView(this@MainActivity)
            t.text = cats[position].second
            t.textSize = 19f
            t.setSingleLine(true)
            t.ellipsize = TextUtils.TruncateAt.END
            t.setPadding(dp(16), dp(14), dp(12), dp(14))
            t.setTextColor(Ui.rowText(if (position == catIndex) Ui.GREEN else Ui.WHITE))
            Ui.rowBgLine(this@MainActivity)?.let { t.background = it }
            return t
        }
    }
}
