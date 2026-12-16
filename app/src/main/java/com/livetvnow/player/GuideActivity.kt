package com.livetvnow.player

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** TV guide with a small live preview (picture-in-picture) of the current channel, top-left. */
class GuideActivity : AppCompatActivity() {
    /** Applies the customer's custom remote buttons (Settings > Remote buttons). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = super.dispatchKeyEvent(KeyMap.translate(this, event))

    private var player: ExoPlayer? = null
    private lateinit var pv: PlayerView
    private lateinit var tvCh: TextView
    private lateinit var tvNow: TextView
    private lateinit var tvNext: TextView
    private var job: Job? = null
    private var list: List<Channel> = emptyList()
    private var playRow = 0
    private var handBack = false
    private var selRow = 0
    private var selProg: Program? = null
    private lateinit var tvDesc: TextView
    /** Time left on a show that's on now: a small bar and "12 min left" (like TiviMate). */
    private lateinit var leftRow: LinearLayout
    private lateinit var leftBar: android.widget.ProgressBar
    private lateinit var leftText: TextView
    /** Every 30 seconds: the time left, the clock on the time line and the now line move on. */
    private val tickH = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (isFinishing || !::leftRow.isInitialized) return
            epg?.invalidate(); updateInfo(); tickH.postDelayed(this, 30_000L)
        }
    }
    /** Small "now playing" line at the top, shown while you browse other channels. */
    private lateinit var tvPlaying: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)
        list = if (Store.playlist.isEmpty()) Store.channels else Store.playlist
        if (list.isEmpty()) { finish(); return }
        Store.playlist = list
        playRow = Store.playIndex.coerceIn(0, list.size - 1)
        selRow = playRow

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = Ui.bg()

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(8), dp(8), dp(8), dp(6))

        // Previews never switch the TV into HDR mode (that blanks the screen while you browse).
        pv = layoutInflater.inflate(R.layout.sdr_player, null) as PlayerView
        pv.useController = false
        pv.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        pv.setBackgroundColor(Color.BLACK)
        pv.isClickable = true
        pv.setOnClickListener { openFull(playRow) }
        val w = minOf(dp(460), resources.displayMetrics.widthPixels * 45 / 100)
        top.addView(pv, LinearLayout.LayoutParams(w, w * 9 / 16))

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        tvCh = TextView(this); tvCh.setTextColor(Ui.GREEN); tvCh.textSize = 26f; tvCh.setTypeface(null, android.graphics.Typeface.BOLD)
        tvNow = TextView(this); tvNow.setTextColor(Ui.WHITE); tvNow.textSize = 20f
        tvNext = TextView(this); tvNext.setTextColor(Ui.MUTED); tvNext.textSize = 16f
        tvDesc = TextView(this); tvDesc.setTextColor(Ui.WHITE); tvDesc.textSize = 14f
        tvDesc.maxLines = 5; tvDesc.ellipsize = android.text.TextUtils.TruncateAt.END
        // Top line: small "Playing" note on the left and the clock on the right, sharing one line (no extra space).
        val topLine = LinearLayout(this)
        topLine.orientation = LinearLayout.HORIZONTAL
        topLine.gravity = Gravity.CENTER_VERTICAL
        tvPlaying = TextView(this)
        tvPlaying.setTextColor(Ui.GREEN)
        tvPlaying.textSize = 12f
        tvPlaying.setSingleLine(true)
        tvPlaying.ellipsize = android.text.TextUtils.TruncateAt.END
        topLine.addView(tvPlaying, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val clk = ClockView(this)
        clk.gravity = Gravity.END
        val clp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        clp.marginStart = dp(12)
        topLine.addView(clk, clp)
        col.addView(topLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        leftRow = LinearLayout(this)
        leftRow.orientation = LinearLayout.HORIZONTAL
        leftRow.gravity = Gravity.CENTER_VERTICAL
        leftBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        leftBar.max = 1000
        leftBar.progressTintList = android.content.res.ColorStateList.valueOf(Ui.GREEN)
        leftRow.addView(leftBar, LinearLayout.LayoutParams(dp(150), dp(6)))
        leftText = TextView(this); leftText.setTextColor(Ui.MUTED); leftText.textSize = 15f
        leftRow.addView(leftText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginStart = dp(10) })
        leftRow.setPadding(0, dp(2), 0, dp(2))
        col.addView(tvCh); col.addView(tvNow); col.addView(leftRow); col.addView(tvNext); col.addView(tvDesc)
        val cl = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        cl.marginStart = dp(20)
        // Info column starts at the top (date/clock line up high, more room for long descriptions).
        cl.gravity = Gravity.TOP
        top.addView(col, cl)
        root.addView(top)

        val v = EpgView(this)
        epg = v
        Store.guideListeners.add(guideArrived)
        v.setData(list, playRow)
        v.onOpen = { row -> openFull(row) }
        v.setReminders(Reminders.keys(this))
        v.onSelect = { row, pr -> selRow = row; selProg = pr; updateInfo() }
        v.onNeedPast = { row, t -> loadPast(v, row, t) }
        v.onProgram = { row, p ->
            val ch = list[row]
            val now = System.currentTimeMillis() / 1000
            if (p == null || (p.start <= now && p.stop > now)) {
                if (row == playRow) openFull(row) else switchPreview(row)
            }
            else if (p.start > now) reminderDialog(v, ch, p)
            else if (ch.archiveDays > 0 && p.id.isNotEmpty()) pastDialog(row, p)
            else openFull(row)
        }
        root.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        v.isFocusable = true
        v.isFocusableInTouchMode = true
        v.requestFocus()
        updateInfo()
        lifecycleScope.launch {
            Store.refreshEpg(applicationContext)
            v.invalidate()
            updateInfo()
        }
    }

    private fun updateInfo() {
        // While you're on another channel, a small line says what's still playing in the preview.
        val pc = list.getOrNull(playRow)
        if (::tvPlaying.isInitialized) {
            if (pc != null && selRow != playRow) {
                val pn = Store.nowNext(pc).first
                tvPlaying.text = "\u25B6  Playing:  " + Num.of(this, pc) + "  " + Num.name(this, pc) + (if (pn != null) "  \u2022  " + pn.title else "")
                tvPlaying.visibility = View.VISIBLE
            } else tvPlaying.visibility = View.INVISIBLE
        }
        val ch = list.getOrNull(selRow) ?: return
        tvCh.text = Num.of(this, ch).toString() + "   " + Num.name(this, ch)
        val (n, x) = Store.nowNext(ch)
        val p = selProg ?: n
        if (p != null) {
            tvNow.text = p.title + "\n" + Ui.fmtDT(p.start) + " - " + Ui.fmtTime(p.stop) + (if (p === n) "   (on now)" else "")
            tvDesc.text = if (p.desc.isNotBlank()) p.desc else "No description available"
        } else {
            tvNow.text = "No information"
            tvDesc.text = ""
        }
        // On now: how far along it is and the minutes left.
        val nowS = System.currentTimeMillis() / 1000
        if (p != null && p.start <= nowS && p.stop > nowS && p.stop > p.start) {
            leftBar.progress = ((nowS - p.start) * 1000 / (p.stop - p.start)).toInt()
            val mins = ((p.stop - nowS + 59) / 60).toInt()
            leftText.text = if (mins >= 60) "${mins / 60} h ${mins % 60} min left" else "$mins min left"
            leftRow.visibility = View.VISIBLE
        } else leftRow.visibility = View.GONE
        tvNext.text = if (x != null && p === n) "Next   ${x.title}   ${Ui.fmtTime(x.start)}" else ""
        tvNow.visibility = View.VISIBLE
        tvNext.visibility = if (tvNext.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private var pastJob: kotlinx.coroutines.Job? = null
    private val pastHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pastRun: Runnable? = null

    /**
     * Loads one day of catch-up programs for the selected channel only, and only when you are looking at past times.
     * Waits until you stop on a channel for half a second, so scrolling quickly through channels doesn't ask the portal for each one.
     */
    private fun loadPast(v: EpgView, row: Int, t: Long) {
        pastRun?.let { pastHandler.removeCallbacks(it) }
        val r = Runnable { fetchPast(v, row, t) }
        pastRun = r
        pastHandler.postDelayed(r, 500)
    }

    private fun fetchPast(v: EpgView, row: Int, t: Long) {
        val ch = list.getOrNull(row) ?: return
        if (ch.archiveDays <= 0 || ch.vod) return
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(t * 1000))
        val key = ch.id + "|" + date
        if (Store.pastLoaded.contains(key)) return
        pastJob?.cancel()
        pastJob = lifecycleScope.launch {
            Store.pastLoaded.add(key)
            val l = try {
                withContext(Dispatchers.IO) {
                    try { Store.api?.archiveDay(ch.id, date) } catch (e: Exception) { null }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                Store.pastLoaded.remove(key) // moved to another channel before it finished: allow a reload later
                throw e
            }
            if (l == null) { Store.pastLoaded.remove(key); return@launch }
            Store.addPast(ch.id, l)
            v.pastLoaded()
            updateInfo()
        }
    }

    private fun askNotifyPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    private fun reminderDialog(v: EpgView, ch: Channel, p: Program) {
        val has = Reminders.has(this, ch.id, p.start)
        val label = if (has) "Remove reminder" else "Remind me at " + Ui.fmtTime(p.start)
        TvDialog(this)
            .setTitle(p.title)
            .setMessage(ch.name + "   " + Ui.fmtTime(p.start) + " - " + Ui.fmtTime(p.stop))
            .setPositiveButton(label) { _, _ ->
                if (has) {
                    Reminders.remove(this, ch.id, p.start)
                    Toast.makeText(this, "Reminder removed", Toast.LENGTH_SHORT).show()
                    v.setReminders(Reminders.keys(this))
                } else {
                    askNotifyPermission()
                    Reminders.askRemind(this, ch, p) { v.setReminders(Reminders.keys(this)) }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pastDialog(row: Int, p: Program) {
        TvDialog(this)
            .setTitle(p.title)
            .setItems(arrayOf("Watch from the start (catch-up)", "Open channel (live)")) { _, w ->
                if (w == 0) Store.pendingArchive = p
                openFull(row)
            }
            .show()
    }

    /** First OK on a channel shows it in the preview; a second OK opens it full screen. */
    private var epg: EpgView? = null

    private fun switchPreview(row: Int) {
        val ch = list.getOrNull(row) ?: return
        val old = list.getOrNull(playRow)
        if (old != null && old.id != ch.id) { Store.prevId = old.id; Store.prevList = list }
        playRow = row
        epg?.setPlaying(row)
        updateInfo()
        job?.cancel()
        val pl = player ?: return
        job = lifecycleScope.launch {
            val url = withContext(Dispatchers.IO) {
                try { Store.api?.createLink(ch.cmd, false, ch.id) } catch (e: Exception) { null }
            }
            if (url != null) {
                pl.setMediaItem(MediaItem.fromUri(url))
                pl.prepare()
                pl.playWhenReady = true
            }
        }
    }

    private fun openFull(row: Int) {
        handBack = true
        Store.playIndex = row
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }

    override fun onStart() {
        super.onStart()
        // Take any handed-over player first, so one is never left playing unseen in the background.
        val hand = Store.handoff
        Store.handoff = null
        val ch = list.getOrNull(playRow)
        if (ch == null || ch.vod) { hand?.first?.release(); return }
        if (hand != null) {
            if (hand.second == ch.id && hand.first.mediaItemCount > 0) {
                player = hand.first
                pv.player = hand.first
                ScreenOn.set(this, true)
                return
            }
            hand.first.release()
        }
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Stalker.UA)
            .setAllowCrossProtocolRedirects(true)
        val p = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .build()
        pv.player = p
        player = p
        ScreenOn.set(this, true)
        job = lifecycleScope.launch {
            val url = withContext(Dispatchers.IO) {
                try { Store.api?.createLink(ch.cmd, false, ch.id) } catch (e: Exception) { null }
            }
            if (url != null) {
                player?.setMediaItem(MediaItem.fromUri(url))
                player?.prepare()
                player?.playWhenReady = true
            }
        }
    }

    /** A channel's guide arrived (portals that give it channel by channel): redraw. */
    private val guideArrived: () -> Unit = {
        epg?.setReminders(Reminders.keys(this))
        epg?.invalidate(); updateInfo()
    }

    override fun onDestroy() {
        Store.guideListeners.remove(guideArrived)
        super.onDestroy()
    }

    /** The remote's Menu / Settings button opens Settings here too (it did nothing in the guide). */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_MENU) {
            SettingsDialog.show(this, null, null)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        tickH.removeCallbacks(tick)
        tickH.postDelayed(tick, 30_000L)
    }

    override fun onPause() {
        super.onPause()
        tickH.removeCallbacks(tick)
        ScreenOn.set(this, false)
        val pl = player
        // Leaving the guide: always hand the running picture back (to the main screen or full screen), one player only.
        if (isFinishing && pl != null) {
            val id = list.getOrNull(playRow)?.id
            if (id != null && pl.mediaItemCount > 0) {
                pv.player = null
                Store.handoff = Pair(pl, id)
                player = null
            }
        }
    }

    override fun onStop() {
        super.onStop()
        pastRun?.let { pastHandler.removeCallbacks(it) }
        job?.cancel()
        if (::pv.isInitialized) pv.player = null
        player?.release()
        player = null
    }
}
