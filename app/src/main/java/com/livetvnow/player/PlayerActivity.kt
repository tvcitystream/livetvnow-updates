package com.livetvnow.player

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DETAILS_HINT = "\n\n(OK > Error Details shows the technical details.)"

class PlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private var plListener: Player.Listener? = null
    private lateinit var view: PlayerView
    // Holding Left/Right in catch-up, movies and episodes: where it's heading, since when, and last jump time.
    private var seekDir = 0
    private var seekHoldStart = 0L
    private var seekTarget = 0L
    private var seekLastJump = 0L
    /** TV remote hint line under the channel info (null on touch screens). */
    private var tvHint: TextView? = null
    private lateinit var overlay: LinearLayout
    private lateinit var tvName: TextView
    private lateinit var tvNow: TextView
    private lateinit var tvNext: TextView
    private lateinit var tvMsg: TextView
    private lateinit var tvTrail: TextView
    private val trailHide = Runnable { tvTrail.visibility = View.GONE }
    private lateinit var tvNum: TextView
    private lateinit var spinner: ProgressBar
    private val handler = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private var retried = false
    // Live channel recovery, matching what STBEmu does when a stream won't play: try the same address a
    // couple more times first, then ask the portal for a fresh link once, then give that fresh link a few
    // tries too before finally giving up (seen in a traffic recording of STBEmu recovering a failed channel).
    private var liveSameTries = 0
    private var liveFreshTries = 0
    private var numBuf = ""
    private var archive = false
    /** Video connection for non-FIERCE portals; its device name is set per item in play(). */
    private var okSource: androidx.media3.datasource.okhttp.OkHttpDataSource.Factory? = null
    /** FIERCE's video connection (build 42 style). */
    private var oldSource: DefaultHttpDataSource.Factory? = null
    private fun fierceLiveHeaders() = mapOf("X-User-Agent" to "Model: MAG250; Link: WiFi",
        "Cookie" to "mac=${Store.api?.mac ?: Prefs.mac(this)}; stb_lang=en; timezone=America/Toronto")
    private var leftDown = false
    private var vodRetryId = ""
    private var lastUrl = ""
    /** Technical details of the last failed play, shown only from OK > Error Details (customers see a plain message). */
    private var errDetails = ""
    /** Shown when a movie has a link but the video server hasn't started sending after 25 seconds. */
    private var stuckTries = 0
    private var directTriedId = ""
    private var cutTriedId = ""

    /**
     * The portal's link exactly as the first word after "ffmpeg ", with nothing after it. Some providers add text after
     * the address (separated by a space); keeping that text made the address wrong and the video server answered 404.
     */
    private fun cutLink(): String? {
        val raw = Store.api?.lastLinkRaw ?: return null
        return Regex("https?://\\S+").find(raw)?.value
    }

    /** Plays a known address directly (no portal request), e.g. the file's own address. */
    private fun playDirect(ch: Channel, url: String) {
        lastUrl = url
        showMsg("Trying the file's direct address...")
        spinner.visibility = View.VISIBLE
        handler.removeCallbacks(stuckRun)
        handler.postDelayed(stuckRun, if (Store.api?.keepOldConn == true) 25000L else 12000L)
        val mb = MediaItem.Builder().setUri(url)
        if ((Store.api?.lastWasHls == true || url.contains(".m3u8")) && !url.contains(".ts")) mb.setMimeType(MimeTypes.APPLICATION_M3U8)
        player?.setMediaItem(mb.build(), 0L)
        player?.prepare()
        player?.playWhenReady = true
    }

    /** Live channel recovery step: just tries the same address again (no new portal request). */
    private fun retryLiveUrl() {
        val url = lastUrl
        if (url.isEmpty()) return
        val mb = MediaItem.Builder().setUri(url)
        if (!url.contains(".ts")) mb.setMimeType(MimeTypes.APPLICATION_M3U8)
        player?.setMediaItem(mb.build())
        player?.prepare()
        player?.playWhenReady = true
    }

    /** Hands the current movie/episode to VLC, MX Player or another video app (they decode in software). */
    private fun openExternal() {
        val url = lastUrl
        if (url.isBlank()) { Toast.makeText(this, "Nothing to open yet", Toast.LENGTH_SHORT).show(); return }
        val type = if (url.contains(".m3u8") || Store.api?.lastWasHls == true) "application/x-mpegURL" else "video/*"
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse(url), type)
        i.putExtra("title", Store.playlist.getOrNull(Store.playIndex)?.name ?: "")
        val apps = try { packageManager.queryIntentActivities(i, 0).filter { it.activityInfo.packageName != packageName } } catch (e: Exception) { emptyList() }
        if (apps.isEmpty()) {
            TvDialog(this).setTitle("No Other Video Player")
                .setMessage("Install VLC (free) from the app store, then try again.")
                .setPositiveButton("OK", null).show()
            return
        }
        player?.pause()
        try { startActivity(Intent.createChooser(i, "Open with")) } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open another player", Toast.LENGTH_LONG).show()
        }
    }
    private var statusText = ""
    private val statusRun = Runnable { if (player?.playbackState != Player.STATE_READY) showMsg(statusText) }
    // The watchdog's work is in stuckCheck() (a normal function) so it can reschedule stuckRun without
    // stuckRun having to refer to itself while it is being created.
    private val stuckRun = Runnable { stuckCheck() }
    private fun stuckCheck() {
        if (!isVodNow && !archive && player?.playbackState != Player.STATE_READY) {
            // Live, frozen or black with no error ever firing: the same recovery chain as a live channel
            // that errors out (see onPlayerError), just triggered by a timeout instead of an error.
            val again = if (Store.api?.keepOldConn == true) 25000L else 12000L
            if (liveSameTries < 2 && lastUrl.isNotEmpty()) {
                liveSameTries++
                retryLiveUrl()
                handler.postDelayed(stuckRun, again)
            } else if (!retried) {
                retried = true
                liveFreshTries = 0
                play(Store.playIndex, true)
                handler.postDelayed(stuckRun, again)
            } else if (liveFreshTries < 5) {
                liveFreshTries++
                retryLiveUrl()
                handler.postDelayed(stuckRun, again)
            }
        } else if (isVodNow && !archive && player?.playbackState != Player.STATE_READY) {
            val cur = Store.playlist.getOrNull(Store.playIndex)
            val cut = cutLink()
            if (cur != null && cutTriedId != cur.id && cut != null && cut != lastUrl) {
                cutTriedId = cur.id
                playDirect(cur, cut)
                return
            }
            val direct = Store.api?.recDirect ?: ""
            if (cur != null && directTriedId != cur.id && direct.startsWith("http") && direct != lastUrl) {
                directTriedId = cur.id
                playDirect(cur, direct)
                return
            }
            // Ask the portal the other way (as TiviMate / OTT Navigator do) and try that link.
            if (cur != null && vodRetryId != cur.id) {
                vodRetryId = cur.id
                showMsg("Trying another way to get the video...")
                play(Store.playIndex)
                return
            }
            val noExt = !Regex("\\.(mp4|mkv|avi|ts|m3u8|mov|mpg)(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(lastUrl)
            if (stuckTries == 0 && noExt) {
                // Link with no file type (e.g. a token like /8be12...): it may be a live-style HLS stream the player
                // didn't recognise. Get a fresh link and open it as HLS.
                stuckTries = 1
                showMsg("Trying another way to open the video...")
                play(Store.playIndex, true)
            } else {
                showMsg("Still waiting for the video server...\nPress Back to stop.")
                probeLink()
            }
        }
    }

    /**
     * Asks the video server for the start of the file ourselves and shows what comes back
     * (status, type, first bytes), so we can see why the player isn't starting.
     */
    private fun probeLink(heading: String = "Still waiting for the video server...") {
        val url = lastUrl
        val raw = Store.api?.lastLinkRaw ?: ""
        val mac = Store.api?.mac ?: ""
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                val sb = StringBuilder()
                var u = url
                val c0 = Net.client.newBuilder().followRedirects(false).followSslRedirects(false)
                    .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
                // Follows each hop. For the last server (the one that answers instead of forwarding), it asks twice:
                // once through secure DNS and once through the device's own DNS, and shows what each address said
                // plus the title/text of any error page, so we can see exactly why it refuses.
                fun ask(cl: okhttp3.OkHttpClient, url: String): okhttp3.Response {
                    // Same as the real video request (STBEmu-style), so the check shows the server we actually get.
                    val rb = okhttp3.Request.Builder().url(url).header("User-Agent", Net.FFMPEG_UA).header("Range", "bytes=0-511")
                    return cl.newCall(rb.build()).execute()
                }
                fun pageText(r: okhttp3.Response): String {
                    val b = try { r.body?.byteStream()?.let { s -> val x = ByteArray(4096); var n = 0; while (n < x.size) { val k = s.read(x, n, x.size - n); if (k <= 0) break; n += k }; String(x, 0, n) } ?: "" } catch (e: Exception) { "" }
                    val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(b)?.groupValues?.get(1)?.trim() ?: ""
                    val body = b.replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), " ").replace(Regex("<[^>]+>"), " ")
                        .replace(Regex("\\s+"), " ").trim()
                    return (if (title.isNotEmpty()) "title: " + title.take(60) + " | " else "") + body.replace(Regex("[^\\x20-\\x7E]"), ".").take(160)
                }
                for (hop in 0 until 5) {
                    val host = try { java.net.URL(u).host } catch (e: Exception) { "?" }
                    try {
                        ask(c0, u).use { r ->
                            val loc = r.header("Location")
                            sb.append("[" + host + "] HTTP " + r.code + " " + (r.header("Content-Type") ?: "") + " server=" + (r.header("Server") ?: "?"))
                            if (r.code in 300..399 && loc != null) {
                                sb.append(" -> moved\n")
                                u = java.net.URL(java.net.URL(u), loc).toString()
                            } else {
                                if (r.code >= 400) sb.append("\n  page: " + pageText(r)) else {
                                    val b = r.body?.byteStream()?.let { s -> val x = ByteArray(32); val n = s.read(x); if (n > 0) x.copyOf(n) else ByteArray(0) } ?: ByteArray(0)
                                    sb.append("  starts: " + String(b).replace(Regex("[^\\x20-\\x7E]"), ".").take(30))
                                }
                                if (!Regex("^[0-9.]+$").matches(host)) {
                                    sb.append("\n  addresses: " + Net.addresses(host))
                                    // (No second request: extra hits on a refusing server can get the box blocked for a while.)
                                }
                                return@withContext sb.toString()
                            }
                        }
                    } catch (e: Exception) {
                        sb.append("[" + host + " = " + Net.addresses(host) + "] FAILED: " + (e.javaClass.simpleName + " " + (e.message ?: "")).take(70))
                        return@withContext sb.toString()
                    }
                }
                sb.toString()
            }
            if (isVodNow && player?.playbackState != Player.STATE_READY) {
                errDetails = (errDetails.ifEmpty { heading }) + "\n\nLink (" + url.length + " chars): ..." + url.takeLast(70) +
                    "\nPortal gave (" + raw.length + " chars): ..." + raw.takeLast(70) + "\nServer check: " + res +
                    (if (heading.startsWith("Can't")) "\nEvery way we asked the portal, and its answer:\n" +
                        (Store.api?.vodTrail ?: "").replace(" || ", "\n").replace(" | ", "\n").trim().takeLast(1000) else "")
            }
        }
    }

    private var archiveProg: Program? = null
    private var leftLong = false
    private lateinit var chipPrev: TextView
    private lateinit var chipGuide: TextView
    private lateinit var chipNext: TextView
    private lateinit var chipNum: TextView
    private lateinit var chipCatch: TextView
    private lateinit var chipLive: TextView
    private lateinit var optScroll: HorizontalScrollView
    private lateinit var optRow: LinearLayout
    private val isVodNow: Boolean get() = Store.playlist.getOrNull(Store.playIndex)?.vod == true

    private val hideRun = Runnable { overlay.visibility = View.GONE }
    private val vodRec = object : Runnable {
        override fun run() {
            saveVodPos()
            handler.postDelayed(this, 10000)
        }
    }
    private val remRun = object : Runnable {
        override fun run() {
            Reminders.showDue(this@PlayerActivity) { play(Store.playIndex) }
            handler.postDelayed(this, 20000)
        }
    }
    private val numRun = Runnable {
        val n = numBuf.toIntOrNull()
        numBuf = ""
        tvNum.visibility = View.GONE
        if (n != null) goToNumber(n)
    }

    /** Channel n: in the current list if it's there, otherwise from all channels (e.g. from 2983 straight to 34). */
    private fun goToNumber(n: Int) {
        // Two channels with the same number (a renumbered group overlapping the provider's numbers): asks which one.
        Num.pick(this, n, Store.playlist, { Toast.makeText(this, "No Channel $n", Toast.LENGTH_SHORT).show() }) { ch ->
            val i = Store.playlist.indexOfFirst { it.id == ch.id }
            if (i >= 0) play(i)
            else {
                val all = Store.channels
                val j = all.indexOfFirst { it.id == ch.id }
                if (j >= 0) {
                    val cu = Cust(this, "l")
                    val g = cu.groupOf(ch)
                    val go = { leaveTo(all); play(j) }
                    if (cu.closed(g) || cu.closed(ch.genreId)) Parental.ask(this, true) { go() } else go()
                }
            }
        }
    }

    /** Touch screens: a number pad for typing a channel number (same as the remote's number keys). */
    private fun numberPad() {
        var typed = ""
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(8), dp(16), dp(8))
        val shown = TextView(this)
        shown.setTextColor(Color.WHITE)
        shown.textSize = 34f
        shown.gravity = Gravity.CENTER
        shown.setPadding(0, dp(4), 0, dp(10))
        shown.text = "-"
        box.addView(shown, LinearLayout.LayoutParams(-1, -2))
        val d = TvDialog(this).setTitle("Channel Number").setView(box).setNegativeButton("Cancel", null).create()
        val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("Delete", "0", "Go"))
        for (row in keys) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            for (k in row) {
                val b = btn(this, k) {
                    when (k) {
                        "Delete" -> typed = typed.dropLast(1)
                        "Go" -> { typed.toIntOrNull()?.let { n -> d.dismiss(); goToNumber(n) }; return@btn }
                        else -> if (typed.length < 5) typed += k
                    }
                    shown.text = if (typed.isEmpty()) "-" else typed
                }
                b.textSize = if (k.length == 1) 24f else 17f
                r.addView(b, LinearLayout.LayoutParams(0, dp(58), 1f).also { it.setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            box.addView(r, LinearLayout.LayoutParams(-1, -2))
        }
        d.show()
    }

    private fun askChannelNumber() {
        val e = android.widget.EditText(this)
        e.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        e.hint = "Channel Number"
        e.setSingleLine(true)
        val d = TvDialog(this)
            .setTitle("Go to Channel")
            .setView(e)
            .setPositiveButton("Go") { _, _ -> e.text.toString().trim().toIntOrNull()?.let { goToNumber(it) } }
            .setNegativeButton("Cancel", null)
            .create()
        e.setOnEditorActionListener { _, _, _ -> e.text.toString().trim().toIntOrNull()?.let { goToNumber(it) }; d.dismiss(); true }
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        e.requestFocus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val ic = WindowInsetsControllerCompat(window, window.decorView)
        ic.hide(WindowInsetsCompat.Type.systemBars())
        ic.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        // 4K HDR Picture Off: HDR channels play in normal colours, so the TV doesn't switch modes (no blackouts).
        view = if (Prefs.hdr(this)) PlayerView(this) else layoutInflater.inflate(R.layout.sdr_player, null) as PlayerView
        view.useController = false
        view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        root.addView(view, FrameLayout.LayoutParams(-1, -1))

        spinner = ProgressBar(this)
        root.addView(spinner, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))

        tvMsg = TextView(this)
        tvMsg.setTextColor(Color.WHITE)
        tvMsg.textSize = 18f
        tvMsg.gravity = Gravity.CENTER
        tvMsg.setPadding(dp(32), 0, dp(32), 0)
        tvMsg.visibility = View.GONE
        root.addView(tvMsg, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        tvTrail = TextView(this)
        tvTrail.setTextColor(Color.YELLOW)
        tvTrail.setBackgroundColor(0xAA000000.toInt())
        tvTrail.textSize = 12f
        tvTrail.setPadding(dp(8), dp(4), dp(8), dp(4))
        tvTrail.visibility = View.GONE
        root.addView(tvTrail, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        tvNum = TextView(this)
        tvNum.setTextColor(Color.WHITE)
        tvNum.textSize = 40f
        tvNum.visibility = View.GONE
        val nl = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
        nl.setMargins(dp(24), dp(24), dp(24), 0)
        root.addView(tvNum, nl)

        overlay = LinearLayout(this)
        overlay.orientation = LinearLayout.VERTICAL
        overlay.setPadding(dp(24), dp(16), dp(24), dp(20))
        val bg = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xEE000000.toInt(), 0x00000000))
        overlay.background = bg
        tvName = TextView(this); tvName.setTextColor(Color.WHITE); tvName.textSize = 24f
        tvNow = TextView(this); tvNow.setTextColor(Ui.GREEN); tvNow.textSize = 16f
        tvNext = TextView(this); tvNext.setTextColor(Ui.MUTED); tvNext.textSize = 14f
        val clk = ClockView(this)
        clk.gravity = Gravity.END
        clk.setTextColor(Color.WHITE)
        overlay.addView(clk, LinearLayout.LayoutParams(-1, -2))
        overlay.addView(tvName); overlay.addView(tvNow); overlay.addView(tvNext)

        val buttons = LinearLayout(this)
        buttons.orientation = LinearLayout.HORIZONTAL
        buttons.setPadding(0, dp(10), 0, 0)
        fun chip(label: String, action: () -> Unit): TextView {
            val t = TextView(this)
            t.text = label
            t.setTextColor(Color.WHITE)
            t.textSize = 15f
            t.setPadding(dp(16), dp(8), dp(16), dp(8))
            val g = GradientDrawable(); g.setColor(Ui.alpha(Ui.ACCENT, 0x99)); g.cornerRadius = dp(8).toFloat()
            t.background = g
            t.setOnClickListener { action(); showOverlay() }
            val lp = LinearLayout.LayoutParams(-2, -2); lp.marginEnd = dp(10)
            buttons.addView(t, lp)
            return t
        }
        chipPrev = chip("< Prev") { step(-1) }
        chipGuide = chip("Live TV Guide") { openGuide() }
        chipNext = chip("Next >") { step(1) }
        chipNum = chip("Channel #") { numberPad() }
        chipCatch = chip("Rewind / Catch-up") { showCatchup() }
        chipLive = chip("Back to Live") { goLive() }
        chipCatch.visibility = View.GONE
        chipLive.visibility = View.GONE
        chip("Aspect Ratio") { SettingsDialog.chooseAspect(this, view) }
        chip("Settings") { SettingsDialog.show(this, player, view) }
        overlay.addView(buttons)
        val isTv = packageManager.hasSystemFeature("android.software.leanback") ||
            (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        if (isTv) {
            buttons.visibility = View.GONE
            val hint = TextView(this)
            hint.text = "Up/Down: channels     OK: channel info  (OK again: menu)     Left: Live TV guide (hold: previous channel)     Right: catch-up     Menu: settings"
            hint.setTextColor(Ui.MUTED)
            hint.textSize = 13f
            hint.setPadding(0, dp(8), 0, 0)
            overlay.addView(hint)
            tvHint = hint
        }
        overlay.visibility = View.GONE
        root.addView(overlay, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        optRow = LinearLayout(this)
        optRow.orientation = LinearLayout.HORIZONTAL
        optRow.setPadding(dp(20), dp(10), dp(20), dp(10))
        optScroll = HorizontalScrollView(this)
        optScroll.isHorizontalScrollBarEnabled = false
        optScroll.clipToPadding = false
        optScroll.setPadding(0, dp(36), 0, dp(14))
        optScroll.background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000))
        optScroll.addView(optRow)
        optScroll.visibility = View.GONE
        root.addView(optScroll, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        root.setOnClickListener { toggleOverlay() }
        setContentView(root)
        root.post { SettingsDialog.applyAspect(view, Prefs.aspect(this)) }
        // Catch-up: while the play bar (seek line and time) shows, the channel info steps aside so it doesn't cover it;
        // when the bar fades, the info shows again for a few seconds. Nothing is moved or measured.
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { vis ->
            if (!archive || isFinishing) return@ControllerVisibilityListener
            if (vis == View.VISIBLE) {
                handler.removeCallbacks(hideRun)
                overlay.visibility = View.GONE
            } else showOverlay()
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val pl = player
                if (optScroll.visibility == View.VISIBLE) hideOptions()
                else if (archive) goLive()
                // Movies and episodes: Back while playing pauses and shows the poster screen (Continue, Start From
                // Beginning, episodes...). Already paused with the play/pause button: Back shows that same screen too.
                // Back on that screen leaves.
                else if (isVodNow && pl != null && pl.currentMediaItem != null &&
                    (pl.isPlaying || (!pl.playWhenReady && pl.playbackState == Player.STATE_READY))) {
                    pl.pause()
                    val cur = Store.playlist.getOrNull(Store.playIndex)
                    if (cur != null) showVodPanel(cur, pl.currentPosition, if (pl.duration > 0) pl.duration else 0L, true,
                        onContinue = { player?.play() },
                        onRestart = { player?.let { it.seekTo(0L); it.play() } })
                }
                else finish()
            }
        })
    }

    override fun onStart() {
        super.onStart()
        val hand = Store.handoff
        Store.handoff = null
        val curCh = Store.playlist.getOrNull(Store.playIndex)
        var adopted = false
        var p: ExoPlayer? = null
        if (hand != null) {
            if (curCh != null && !curCh.vod && hand.second == curCh.id && Store.pendingArchive == null && hand.first.mediaItemCount > 0) {
                p = hand.first
                adopted = true
            } else {
                hand.first.release()
            }
        }
        if (p == null) p = buildPlayer()
        val pl = p
        val l = object : Player.Listener {
            // Screensaver stays off while playing; a paused movie lets it come back.
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) ScreenOn.set(this@PlayerActivity, true)
                else if (isVodNow || archive) ScreenOn.set(this@PlayerActivity, player?.playWhenReady == true)
            }

            override fun onPlaybackStateChanged(state: Int) {
                spinner.visibility = if (state == Player.STATE_BUFFERING && (archive || isVodNow)) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY) {
                    tvMsg.visibility = View.GONE; errDetails = ""; vodRetryId = ""; handler.removeCallbacks(stuckRun); handler.removeCallbacks(statusRun)
                    // Re-apply the chosen picture shape on every start (the new video's size is known now).
                    SettingsDialog.applyAspect(view, Prefs.aspect(this@PlayerActivity))
                    // Remember which way of asking worked for this portal, so next time it's used first.
                    val api = Store.api
                    if (isVodNow && !archive && api != null && api.lastModeUsed != Prefs.vodMode(this@PlayerActivity)) {
                        Prefs.setVodMode(this@PlayerActivity, api.lastModeUsed)
                        api.vodMode = api.lastModeUsed
                    }
                }
                // Catch-up that freezes (spinner, never "ended") near the end of what the portal has so far: after 8 seconds it
                // is treated the same as ended, so it asks for a fresh link and carries on.
                handler.removeCallbacks(archiveStall)
                if (state == Player.STATE_BUFFERING && archive) handler.postDelayed(archiveStall, 8000L)
                // Finished: the next episode plays (autoplay), otherwise back to where it was opened from.
                if (state == Player.STATE_ENDED && archive) continueArchive()
                if (state == Player.STATE_ENDED && !playNextEpisode() && isVodNow && !archive) closeAfterEnd()
            }

            override fun onPlayerError(error: PlaybackException) {
                handler.removeCallbacks(statusRun) // don't let a delayed status line cover the error
                if (isVodNow && !archive && error.errorCode / 1000 == 4) {
                    // Decoding error (codes 4001-4005): the server sent the video, but this TV can't decode it.
                    // Asking the portal again won't help; another player (VLC decodes in software) usually can.
                    spinner.visibility = View.GONE
                    // Exactly what this TV couldn't decode (format, size, decoder's own reason), so a photo of it tells
                    // support whether another player can help.
                    val vf = player?.videoFormat
                    val det = StringBuilder("Error: " + error.errorCodeName.removePrefix("ERROR_CODE_"))
                    if (vf != null) {
                        det.append("\nVideo: ").append(vf.sampleMimeType ?: "?")
                        if (!vf.codecs.isNullOrBlank()) det.append("  (").append(vf.codecs).append(")")
                        if (vf.width > 0 && vf.height > 0) det.append("   ").append(vf.width).append(" x ").append(vf.height)
                        if (vf.frameRate > 0f) det.append("   ").append(Math.round(vf.frameRate)).append(" fps")
                    }
                    error.cause?.message?.let { if (it.isNotBlank()) det.append("\n").append(it.take(200)) }
                    showMsg("This TV can't play this video's format (" + error.errorCodeName.removePrefix("ERROR_CODE_") + ").\nTry it in another player: OK menu > Open in another player.")
                    TvDialog(this@PlayerActivity)
                        .setTitle("This TV can't play this video's format")
                        .setMessage("The video arrived, but this device can't decode it. Open it in VLC or MX Player instead?\n\n" + det)
                        .setPositiveButton("Open in another player") { _, _ -> openExternal() }
                        .setNegativeButton("Cancel", null).show()
                    return
                }
                if (archive || isVodNow) {
                    val code = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
                    val cur = Store.playlist.getOrNull(Store.playIndex)
                    // 0) The link without anything the portal put after a space.
                    val cut = cutLink()
                    if (isVodNow && !archive && cur != null && cutTriedId != cur.id && cut != null && cut != lastUrl) {
                        cutTriedId = cur.id
                        playDirect(cur, cut)
                        return
                    }
                    // 1) Some providers (TIPTOP) hand out signed links their video server won't serve, while the file's
                    //    own address works: try that directly once.
                    val direct = Store.api?.recDirect ?: ""
                    if (isVodNow && !archive && cur != null && directTriedId != cur.id && direct.startsWith("http") && direct != lastUrl) {
                        directTriedId = cur.id
                        playDirect(cur, direct)
                        return
                    }
                    // 2) Movie links from the portal often expire or work only once: ask for a fresh link and try again (once).
                    if (isVodNow && !archive && cur != null && vodRetryId != cur.id) {
                        vodRetryId = cur.id
                        play(Store.playIndex)
                        return
                    }
                    spinner.visibility = View.GONE
                    val why = when (code) {
                        0 -> error.errorCodeName
                        401, 403 -> "HTTP $code - the server refused it. The account may not include movies, or too many devices are connected"
                        404, 410 -> "HTTP $code - the server can't find this file. Try another movie or ask the provider"
                        458, 509, 429 -> "HTTP $code - connection limit reached. Close it on other devices and try again"
                        else -> "HTTP $code - the stream server returned an error"
                    }
                    var msg = "Can't play this\n$why"
                    if (isVodNow) {
                        errDetails = "Can't play this\n$why" +
                            "\n\nAsked with: " + (Store.api?.lastVodCmd ?: "").take(70) +
                            "\nGot link: " + lastUrl.take(110) +
                            "\nDetails: " + (Store.api?.vodTrail ?: "").let { if (it.length > 300) it.take(90) + " ... " + it.takeLast(200) else it }
                        msg = plainVodError(code, error.errorCodeName)
                    }
                    showMsg(msg)
                    // After a few seconds, add the server check (each server the link passes through and what it said).
                    if (isVodNow && lastUrl.isNotEmpty()) {
                        val head = "Can't play this - " + error.errorCodeName.removePrefix("ERROR_CODE_")
                        handler.postDelayed({ probeLink(head) }, 1500)
                    }
                    return
                }
                // Matches what STBEmu does with a channel that won't play: the same address a couple more
                // times first, then one fresh link from the portal, then a few more tries of that fresh
                // link, before finally giving up.
                if (liveSameTries < 2 && lastUrl.isNotEmpty()) {
                    liveSameTries++
                    handler.postDelayed({ retryLiveUrl() }, 1000)
                } else if (!retried) {
                    retried = true
                    liveFreshTries = 0
                    play(Store.playIndex, true)
                } else if (liveFreshTries < 5) {
                    liveFreshTries++
                    handler.postDelayed({ retryLiveUrl() }, 1000)
                } else {
                    spinner.visibility = View.GONE
                    showMsg("Can't play this channel (${error.errorCodeName})")
                }
            }
        }
        plListener = l
        pl.addListener(l)
        view.player = pl
        player = pl
        if (adopted && curCh != null) {
            archive = false
            retried = false
            liveSameTries = 0
            liveFreshTries = 0
            view.useController = false
            Prefs.setLastCh(this, curCh.id)
            Prefs.setFullCh(this, curCh.id)
            Store.api?.setLastChannel(curCh.id)
            showInfo(curCh)
            tvMsg.visibility = View.GONE
            spinner.visibility = View.GONE
        } else if (Store.pendingArchive == null) {
            play(Store.playIndex)
        } else if (curCh != null && !curCh.vod) {
            // A catch-up program is already queued up (picked in the Guide): go straight to it instead of
            // starting the channel live first and switching over a moment later.
            Prefs.setLastCh(this, curCh.id)
            Prefs.setFullCh(this, curCh.id)
            Store.api?.setLastChannel(curCh.id)
        }
        val pa = Store.pendingArchive
        if (pa != null) {
            Store.pendingArchive = null
            val pch = Store.playlist.getOrNull(Store.playIndex)
            if (pch != null) playArchive(pch, pa)
        }
        handler.post(remRun)
        handler.postDelayed(vodRec, 10000)
    }

    private fun buildPlayer(): ExoPlayer {
        // OkHttp with IPv4 first (see Net.kt): the same kind of connection the other IPTV apps make.
        // FIERCE: the same video connection as build 42 (when its movies and series all played).
        val http: androidx.media3.datasource.DataSource.Factory = if (Store.api?.keepOldConn == true)
            DefaultHttpDataSource.Factory()
                .setUserAgent(Stalker.UA)
                .setDefaultRequestProperties(fierceLiveHeaders())
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(20000)
                .also { oldSource = it }
        else Net.dataSource(Store.api?.mac ?: Prefs.mac(this)).also { okSource = it }
        val lc = when (Prefs.buffer(this)) {
            0 -> DefaultLoadControl.Builder().setBufferDurationsMs(2000, 15000, 1000, 2000).build()
            2 -> DefaultLoadControl.Builder().setBufferDurationsMs(15000, 60000, 3000, 6000).build()
            else -> DefaultLoadControl.Builder().setBufferDurationsMs(8000, 30000, 1500, 3000).build()
        }
        // If the TV's main video decoder can't handle a stream, try its other decoders before giving up.
        val rf = androidx.media3.exoplayer.DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(this, rf)
            .setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000) // play bar's own rewind/forward buttons (touch)
            .setLoadControl(lc)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .build()
        return p
    }

    override fun onResume() {
        super.onResume()
        ScreenOn.set(this, !((isVodNow || archive) && player?.playWhenReady == false))
    }

    override fun onPause() {
        super.onPause()
        ScreenOn.set(this, false)
        // Leaving full screen on live TV: hand the running picture back to the main screen preview.
        val ch = Store.playlist.getOrNull(Store.playIndex)
        val pl = player
        if (isFinishing && pl != null && ch != null && !ch.vod && !archive && pl.mediaItemCount > 0) {
            plListener?.let { pl.removeListener(it) }
            view.player = null
            Store.handoff = Pair(pl, ch.id)
            player = null
            job?.cancel()
        }
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(remRun)
        saveVodPos()
        handler.removeCallbacks(vodRec)
        job?.cancel()
        view.player = null
        player?.release()
        player = null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (player != null) play(Store.playIndex)
    }

    /** A plain message for customers; the technical details stay in OK > Error Details. */
    private fun plainVodError(code: Int, name: String): String = (when (code) {
        401, 403 -> "The video server refused this title.\nTry again, or pick another title."
        404, 410 -> "This title is missing on the provider's server.\nPick another title or let your provider know."
        458, 509, 429 -> "Too many devices are watching on this account.\nStop watching on another device and try again."
        0 -> if (name.contains("NETWORK") || name.contains("TIMEOUT")) "This title's video server isn't responding.\nTry again later or pick another title."
             else if (name.contains("DECOD") || name.contains("FORMAT")) "This device can't play this video's format.\nTry another title or an external player."
             else "This title can't play right now.\nTry again later or pick another title."
        else -> "This title can't play right now.\nTry again later or pick another title."
    }) + DETAILS_HINT

    private fun showMsg(m: String) {
        tvMsg.text = m
        tvMsg.visibility = View.VISIBLE
    }

    private fun step(d: Int) = play(Store.playIndex + d)

    /** Opens a search result: the channel live, or a past show in catch-up. */
    private fun goToFound(c: Channel, p: Program?) {
        var i = Store.playlist.indexOfFirst { it.id == c.id }
        if (i < 0) { leaveTo(Store.channels); i = Store.channels.indexOfFirst { it.id == c.id } }
        if (i < 0) return
        Store.playIndex = i
        if (p == null) play(i) else playArchive(c, p)
    }

    private fun openGuide() {
        val ch = Store.playlist.getOrNull(Store.playIndex)
        val pl = player
        if (pl != null && ch != null && !ch.vod && !archive && pl.mediaItemCount > 0) {
            // Hand the running picture to the guide preview so it does not restart.
            plListener?.let { pl.removeListener(it) }
            view.player = null
            Store.handoff = Pair(pl, ch.id)
            player = null
            job?.cancel()
        }
        startActivity(Intent(this, GuideActivity::class.java).putExtra("fromPlayer", true))
    }

    private fun play(index: Int, retry: Boolean = false) {
        if (!retry) errDetails = ""
        livePausedAt = 0L
        val list = Store.playlist
        if (list.isEmpty()) { finish(); return }
        val i = ((index % list.size) + list.size) % list.size
        val old = list.getOrNull(Store.playIndex)
        if (old != null && !old.vod && !list[i].vod && old.id != list[i].id) { Store.prevId = old.id; Store.prevList = list }
        Store.playIndex = i
        if (!retry) { retried = false; stuckTries = 0; liveSameTries = 0; liveFreshTries = 0; if (list.getOrNull(((index % list.size) + list.size) % list.size)?.id != directTriedId) { directTriedId = ""; cutTriedId = "" } }
        val ch = list[i]
        // The password unlock is only meant to last while you're actually in a locked group. The moment playback
        // moves to a channel outside one, it's dropped here too — a second, blunter backstop behind the password
        // check at every way of picking a channel, so nothing can ever reuse a leftover "unlocked" flag.
        if (!ch.vod) {
            val cu = Cust(this, "l")
            if (!cu.isLocked(cu.groupOf(ch)) && !cu.isLocked(ch.genreId)) Parental.unlocked = false
        }
        if (!ch.vod) { Prefs.setLastCh(this, ch.id); Prefs.setFullCh(this, ch.id); Store.api?.setLastChannel(ch.id) }
        if (ch.vod) loadSeason(ch)
        // Saved progress: ask first (Continue / Start From Beginning). The link is only fetched after the choice.
        if (ch.vod && !retry && askedFor != ch.id) {
            val saved = VodLib.resumePos(this, ch.id)
            if (saved > 0) {
                askedFor = ch.id
                player?.stop()
                spinner.visibility = View.GONE
                tvMsg.visibility = View.GONE
                val dur = VodLib.history(this).firstOrNull { it.id == ch.id }?.dur ?: 0L
                // Where this episode is now: its season may have loaded meanwhile, replacing the one-item list
                // (index 0 there would be episode 1 of the season).
                fun here(): Int = if (Store.playlist.getOrNull(Store.playIndex)?.id == ch.id) Store.playIndex
                    else Store.playlist.indexOfFirst { it.id == ch.id }.let { if (it >= 0) it else i }
                showVodPanel(ch, saved, dur, false,
                    onContinue = { startAt = saved; play(here()) },
                    onRestart = { startAt = 0L; play(here()) })
                return
            }
        }
        archive = false
        // Movies and episodes: ask like STBEmu's player (TIPTOP then sends its good video server);
        // live TV keeps the MAG name it has always used.
        okSource?.setUserAgent(if (ch.vod) Net.FFMPEG_UA else Stalker.STREAM_UA)
        // FIERCE movies/episodes: send STBEmu's video-player name (its ffmpeg), like STBEmu does. With the MAG name the
        // video server sends some home connections to a CDN server they can't reach. Live TV stays exactly as before.
        // If that fails, the automatic retry goes back to exactly the old way (MAG name), so FIERCE can never do worse than before.
        val stbName = ch.vod && vodRetryId != ch.id
        oldSource?.setUserAgent(if (stbName) Net.FFMPEG_UA else Stalker.UA)
        oldSource?.setDefaultRequestProperties(if (stbName) emptyMap() else fierceLiveHeaders())
        okSource?.setDefaultRequestProperties(if (ch.vod) emptyMap() else mapOf("Cookie" to "mac=" + (Store.api?.mac ?: Prefs.mac(this)) + "; stb_lang=en; timezone=America/Toronto"))
        view.useController = ch.vod
        showInfo(ch)
        tvMsg.visibility = View.GONE
        spinner.visibility = if (ch.vod) View.VISIBLE else View.GONE
        handler.removeCallbacks(stuckRun)
        // Status text only if it's taking a while (quick starts show just the spinner, as before).
        handler.removeCallbacks(statusRun)
        if (ch.vod) { statusText = "Getting the video from the portal..."; handler.postDelayed(statusRun, 3000) }
        if (ch.vod) Store.api?.vodMode = Prefs.vodMode(this)
        job?.cancel()
        job = lifecycleScope.launch {
            val url = withContext(Dispatchers.IO) {
                try { Store.api?.createLink(ch.cmd, ch.vod, ch.id, ch.raw, ch.vod && vodRetryId == ch.id, allowDirect = !ch.vod && !retry) } catch (e: Exception) { null }
            }
            if (url == null) {
                handler.removeCallbacks(statusRun)
                spinner.visibility = View.GONE
                errDetails = "Could not get a stream.\nPortal said: " + (Store.api?.lastRaw ?: "") + (if (ch.vod) "\nItem cmd: " + ch.cmd.take(120) + "   id: " + ch.id + "\nFields: " + ch.raw + "\nLookup: " + (Store.api?.vodDiag ?: "") + "\nDetails: " + (Store.api?.vodTrail ?: "").takeLast(600) else "")
                showMsg((if (ch.vod) "This title isn't available from the provider right now.\nTry again later or pick another title." else "This channel isn't available right now.\nTry again in a moment.") + DETAILS_HINT)
                return@launch
            }
            if (ch.vod && ch.raw.contains("\"lk\"")) {
                // debug strip removed: episodes play correctly
            }
            lastUrl = url
            if (ch.vod) {
                handler.removeCallbacks(statusRun)
                if (tvMsg.visibility == View.VISIBLE) showMsg("Starting video...")
                else { statusText = "Starting video..."; handler.postDelayed(statusRun, 3000) }
            }
            // Live channels get the same stuck-buffering watchdog VOD always had, so a frozen/black channel
            // recovers on its own instead of needing Back + reselect.
            handler.removeCallbacks(stuckRun)
            handler.postDelayed(stuckRun, if (Store.api?.keepOldConn == true) 25000L else 12000L)
            val b = MediaItem.Builder().setUri(url)
            if ((retry || (ch.vod && Store.api?.lastWasHls == true)) && !url.contains(".ts")) b.setMimeType(MimeTypes.APPLICATION_M3U8)
            // On the retry start from the beginning: a resume jump opens a second connection, which one-time movie links refuse.
            val rp = if (ch.vod && vodRetryId != ch.id) (startAt ?: VodLib.resumePos(this@PlayerActivity, ch.id)) else 0L
            startAt = null
            player?.setMediaItem(b.build(), rp)
            player?.prepare()
            player?.playWhenReady = true
        }
        if (!ch.vod && Store.epg[ch.id] == null) {
            lifecycleScope.launch {
                val l = withContext(Dispatchers.IO) {
                    try { Store.api?.shortEpg(ch.id) } catch (e: Exception) { null }
                }
                if (l != null) {
                    Store.epg[ch.id] = GuideShift.apply(ch.id, l)
                    if (Store.playlist.getOrNull(Store.playIndex)?.id == ch.id) showInfo(ch)
                }
            }
        }
    }

    private fun updateChips(ch: Channel) {
        val plain = ch.vod || archive
        val v = if (plain) View.GONE else View.VISIBLE
        chipPrev.visibility = v
        chipGuide.visibility = v
        chipNext.visibility = v
        chipNum.visibility = v
        chipCatch.visibility = if (!ch.vod && ch.archiveDays > 0) View.VISIBLE else View.GONE
        chipLive.visibility = if (archive) View.VISIBLE else View.GONE
    }

    private fun showInfo(ch: Channel) {
        updateChips(ch)
        if (ch.vod) {
            tvName.text = ch.name
            tvNow.text = ch.info.replace("\n", " ").take(200)
            tvNow.visibility = if (ch.info.isBlank()) View.GONE else View.VISIBLE
            tvNext.visibility = View.GONE
            showOverlay()
            return
        }
        tvName.text = Num.of(this, ch).toString() + "   " + Num.name(this, ch)
        val (n, x) = Store.nowNext(ch)
        tvNow.text = if (n != null) "Now   ${n.title}   ${Ui.fmtTime(n.start)} - ${Ui.fmtTime(n.stop)}" else ""
        tvNext.text = if (x != null) "Next   ${x.title}   ${Ui.fmtTime(x.start)}" else ""
        tvNow.visibility = if (n != null) View.VISIBLE else View.GONE
        tvNext.visibility = if (x != null) View.VISIBLE else View.GONE
        showOverlay()
    }

    /** Full details: the program (live) or the movie/episode description. */
    /** Program / movie info in the app's own themed card. */
    private fun showDetails() {
        val ch = Store.playlist.getOrNull(Store.playIndex) ?: return
        val acts = ArrayList<InfoPanel.Action>()
        val fav: Boolean
        if (ch.vod) {
            val favCh = if (isEpisode(ch)) (seriesOf(ch) ?: ch) else ch
            fav = VodLib.isFav(this, favCh.id)
            acts.add(InfoPanel.Action(if (fav) "Remove favorite" else "\u2605 Add to favorites") {
                val added = VodLib.toggleFav(this, favCh)
                Toast.makeText(this, if (added) "Added to My Favorites" else "Removed from My Favorites", Toast.LENGTH_SHORT).show()
            })
            acts.add(InfoPanel.Action("Restart") { player?.seekTo(0L) })
        } else {
            fav = Prefs.favs(this).contains(ch.id)
            acts.add(InfoPanel.Action(if (fav) "Remove favorite" else "\u2605 Add to favorites") {
                val added = Prefs.toggleFav(this, ch.id)
                Toast.makeText(this, if (added) "Added to favorites" else "Removed from favorites", Toast.LENGTH_SHORT).show()
            })
            if (archive) {
                acts.add(InfoPanel.Action("Back to Live") { goLive() })
            } else if (ch.archiveDays > 0) {
                val cur = Store.nowNext(ch).first
                if (cur != null && cur.id.isNotEmpty()) acts.add(InfoPanel.Action("Start Over") { playArchive(ch, cur) })
                acts.add(InfoPanel.Action("Catch-Up") { showCatchup() })
            }
            if (!archive) acts.add(InfoPanel.Action("TV Guide") { openGuide() })
        }
        InfoPanel.show(this, ch, if (archive && !ch.vod) archiveProg else null, fav, acts)
    }

    private fun showOverlay() {
        // Catch-up has its own keys; live TV keeps its usual hint line.
        tvHint?.text = if (archive) "Left/Right: back/forward 10 seconds     OK: menu     Back: live TV"
            else "Up/Down: channels     OK: channel info  (OK again: menu)     Left: Live TV guide (hold: previous channel)     Right: catch-up     Menu: settings"
        overlay.visibility = View.VISIBLE
        handler.removeCallbacks(hideRun)
        handler.postDelayed(hideRun, 5000)
    }

    private fun toggleOverlay() {
        if (overlay.visibility == View.VISIBLE) {
            handler.removeCallbacks(hideRun)
            overlay.visibility = View.GONE
        } else showOverlay()
    }

    private var sleepLabel = "Off"
    private val sleepRun = Runnable {
        player?.pause()
        finishAffinity()
    }

    private fun chooseSleep() {
        val names = arrayOf("Off", "15 minutes", "30 minutes", "60 minutes", "90 minutes")
        val mins = intArrayOf(0, 15, 30, 60, 90)
        TvDialog(this)
            .setTitle("Sleep Timer")
            .setItems(names) { _, w ->
                handler.removeCallbacks(sleepRun)
                sleepLabel = names[w]
                if (mins[w] > 0) {
                    handler.postDelayed(sleepRun, mins[w] * 60000L)
                    Toast.makeText(this, "The app will close in " + names[w], Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private val optHide = Runnable { hideOptions() }

    private fun hideOptions() {
        handler.removeCallbacks(optHide)
        optScroll.visibility = View.GONE
    }

    /** Item shown in the resume prompt (asked once per item). */
    private var askedFor = ""
    /** Where the chosen start is (null = saved progress as usual). */
    private var startAt: Long? = null

    /**
     * The pause / resume screen for movies and episodes: the left half of the screen, see-through, with the poster,
     * title, progress, description and Continue / Start From Beginning / Exit. Back on it leaves the video.
     */
    private fun showVodPanel(ch: Channel, pos: Long, dur: Long, paused: Boolean, onContinue: () -> Unit, onRestart: () -> Unit) {
        val d = android.app.Dialog(this)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        // From the top (not centred), so there is room for the button rows below.
        col.gravity = Gravity.TOP
        col.setPadding(dp(40), dp(36), dp(40), dp(28))
        col.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0xF2000000.toInt(), 0xCC000000.toInt(), 0x00000000))

        val series = if (isEpisode(ch)) seriesOf(ch) else null
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val poster = android.widget.ImageView(this)
        poster.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        head.addView(poster, LinearLayout.LayoutParams(dp(120), dp(180)).also { it.marginEnd = dp(20) })
        val logo = ch.logo.ifBlank { series?.logo ?: "" }
        Logos.load(poster, Store.api?.posterUrl(logo), 360)
        val tcol = LinearLayout(this)
        tcol.orientation = LinearLayout.VERTICAL
        val state = TextView(this)
        state.text = if (paused) "PAUSED" else "CONTINUE WATCHING?"
        state.setTextColor(Ui.ACCENT)
        state.textSize = 14f
        state.setTypeface(null, android.graphics.Typeface.BOLD)
        tcol.addView(state)
        // Episodes: series name on the small line, the episode itself as the title (the full "Series  -  Episode"
        // name is too long for two lines and cut the episode off).
        val sep = ch.name.lastIndexOf("  -  ")
        val showName = series?.name ?: (if (isEpisode(ch) && sep > 0) ch.name.substring(0, sep) else null)
        val epName = if (isEpisode(ch) && sep > 0) ch.name.substring(sep + 5).trim() else ""
        if (showName != null) {
            val st = TextView(this)
            st.text = showName
            st.setTextColor(Ui.MUTED)
            st.textSize = 16f
            st.maxLines = 1
            st.ellipsize = android.text.TextUtils.TruncateAt.END
            tcol.addView(st)
        }
        val title = TextView(this)
        title.text = if (epName.isNotEmpty()) epName else ch.name
        title.ellipsize = android.text.TextUtils.TruncateAt.END
        title.setTextColor(Color.WHITE)
        title.textSize = 24f
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        title.maxLines = 2
        tcol.addView(title)
        val prog = TextView(this)
        prog.text = fmtPos(pos) + (if (dur > 0) "  of  " + fmtPos(dur) + "     " + maxOf(0L, (dur - pos) / 60000) + " min left" else "")
        prog.setTextColor(Color.WHITE)
        prog.textSize = 15f
        prog.setPadding(0, dp(6), 0, dp(4))
        tcol.addView(prog)
        if (dur > 0) {
            val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 1000
            bar.progress = ((pos * 1000) / dur).toInt().coerceIn(0, 1000)
            bar.progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
            tcol.addView(bar, LinearLayout.LayoutParams(dp(260), dp(8)))
        }
        head.addView(tcol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(head)

        val info = ch.info.ifBlank { series?.info ?: "" }
        if (info.isNotBlank()) {
            val desc = TextView(this)
            desc.text = info
            desc.setTextColor(0xDDFFFFFF.toInt())
            desc.textSize = 15f
            desc.maxLines = 5
            desc.ellipsize = android.text.TextUtils.TruncateAt.END
            desc.setPadding(0, dp(18), 0, dp(6))
            col.addView(desc)
        }

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(18), 0, 0)
        var done = false
        fun add(label: String, f: () -> Unit): TextView {
            val b = btn(this, label) { done = true; d.dismiss(); f() }
            b.isSingleLine = true // never "Ex / it" on two lines
            row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(10) })
            return b
        }
        val first = add(if (paused) "Continue" else "Continue From " + fmtPos(pos), onContinue)
        add("Start From Beginning", onRestart)
        add("Exit") { finish() }
        col.addView(row)

        // Second row: episodes (when paused in a series). Third row: favorites.
        val row2 = LinearLayout(this)
        row2.orientation = LinearLayout.HORIZONTAL
        row2.setPadding(0, dp(10), 0, 0)
        fun add2(label: String, f: () -> Unit): TextView {
            val b = btn(this, label) { done = true; d.dismiss(); f() }
            b.isSingleLine = true
            row2.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(10) })
            return b
        }
        val idx = if (Store.playlist.getOrNull(Store.playIndex)?.id == ch.id) Store.playIndex else Store.playlist.indexOfFirst { it.id == ch.id }
        if (paused && isEpisode(ch) && idx >= 0) {
            val prev = Store.playlist.getOrNull(idx - 1)
            if (idx > 0 && isEpisode(prev)) add2("Previous Episode") { saveVodPos(); play(Store.playlist.indexOfFirst { it.id == prev!!.id }.let { if (it >= 0) it else idx - 1 }) }
            val next = Store.playlist.getOrNull(idx + 1)
            if (isEpisode(next)) add2("Next Episode") { saveVodPos(); play(Store.playlist.indexOfFirst { it.id == next!!.id }.let { if (it >= 0) it else idx + 1 }) }
        }
        // Episodes go into favorites as their series (same as OK > Add Series to Favorites).
        val favCh = if (isEpisode(ch)) (seriesOf(ch) ?: ch) else ch
        val asSeries = favCh !== ch
        fun favLabel() = if (VodLib.isFav(this, favCh.id)) (if (asSeries) "Remove Series from Favorites" else "Remove from Favorites")
            else (if (asSeries) "Add Series to Favorites" else "Add to Favorites")
        // Stays open after the change, so Continue is still one press away.
        lateinit var favBtn: TextView
        favBtn = btn(this, favLabel()) {
            val added = VodLib.toggleFav(this, favCh)
            favBtn.text = favLabel()
            Toast.makeText(this, if (added) "Added to My Favorites" else "Removed from My Favorites", Toast.LENGTH_SHORT).show()
        }
        favBtn.isSingleLine = true
        // Own row: the panel is narrow on a TV, and three long buttons would run off its edge.
        if (row2.childCount > 0) col.addView(row2)
        val row3 = LinearLayout(this)
        row3.orientation = LinearLayout.HORIZONTAL
        row3.setPadding(0, dp(10), 0, 0)
        row3.addView(favBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(row3)

        d.setContentView(col)
        d.setCanceledOnTouchOutside(false)
        // Back on this screen leaves the video.
        d.setOnCancelListener { if (!done) finish() }
        d.window?.let { w ->
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            w.setGravity(Gravity.START)
            val dm = resources.displayMetrics
            // Wide enough for "Continue From 1:23:45", "Start From Beginning" and "Exit" side by side.
            w.setLayout(maxOf((dm.widthPixels * 0.62f).toInt(), dp(560)).coerceAtMost(dm.widthPixels), ViewGroup.LayoutParams.MATCH_PARENT)
            w.setDimAmount(0f)
        }
        view.post {
            if (isFinishing || isDestroyed) return@post
            d.show()
            first.requestFocus()
        }
    }

    private fun fmtPos(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }

    private fun saveVodPos() {
        val ch = Store.playlist.getOrNull(Store.playIndex) ?: return
        val pl = player ?: return
        if (!ch.vod || archive) return
        // Nothing of this item loaded yet (e.g. the Continue / Start From Beginning screen is showing): keep the saved spot.
        if (pl.playbackState == Player.STATE_IDLE || pl.currentMediaItem == null) return
        val dur = pl.duration
        val finished = VodLib.record(this, ch, pl.currentPosition, if (dur > 0) dur else 0L)
        // Finished (credits reached or skipped): the next episode takes its place in Continue Watching.
        if (finished && isEpisode(ch)) {
            val i = if (Store.playlist.getOrNull(Store.playIndex)?.id == ch.id) Store.playIndex else Store.playlist.indexOfFirst { it.id == ch.id }
            val next = if (i >= 0) Store.playlist.getOrNull(i + 1) else null
            if (isEpisode(next) && next != null) VodLib.markNextUp(this, next)
        }
    }

    /** The open series screen's item, only if this episode belongs to it (an episode from Continue Watching may not). */
    private fun seriesOf(ch: Channel): Channel? = Store.seriesItem?.takeIf { it.id == Episodes.seriesIdOf(ch) }

    /** An episode started on its own (Continue Watching, history, search): load its season so Previous / Next work. */
    private var seasonFor = ""
    private fun loadSeason(ch: Channel) {
        if (!isEpisode(ch) || Store.playlist.size != 1 || seasonFor == ch.id) return
        seasonFor = ch.id
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { try { Episodes.seasonOf(ch) } catch (e: Exception) { null } } ?: return@launch
            val j = list.indexOfFirst { it.id == ch.id }
            // Only if nothing else was started meanwhile and this episode is found in its season.
            if (j < 0 || Store.playlist.size != 1 || Store.playlist[0].id != ch.id) return@launch
            Store.playlist = list
            Store.playIndex = j
        }
    }

    private fun isEpisode(ch: Channel?): Boolean =
        ch != null && ch.vod && (ch.raw.contains("\"lk\"") || ch.raw.contains("\"sn\""))

    /** A movie (or a last episode) has ended: save it as watched and go back to the screen it was opened from. */
    private fun closeAfterEnd() {
        saveVodPos()
        handler.postDelayed({ if (!isFinishing && !isDestroyed) finish() }, 1500L)
    }

    /** True if something follows (next episode, or the "still watching?" question); false = nothing to continue with. */
    private fun playNextEpisode(): Boolean {
        val ch = Store.playlist.getOrNull(Store.playIndex)
        if (!isEpisode(ch) || !Prefs.autonext(this) || archive) return false
        if (Store.playIndex + 1 >= Store.playlist.size) {
            Toast.makeText(this, "That was the last episode", Toast.LENGTH_LONG).show()
            return false
        }
        if (ch != null) VodLib.record(this, ch, 0L, 0L)
        val nxt = Store.playlist[Store.playIndex + 1]
        autoEpisodes++
        val limit = Prefs.stillAsk(this)
        if (limit > 0 && autoEpisodes >= limit) {
            askStillWatching()
            return true
        }
        Toast.makeText(this, "Next episode: " + nxt.name, Toast.LENGTH_LONG).show()
        play(Store.playIndex + 1)
        return true
    }

    /** Episodes started automatically since the last button press. */
    private var autoEpisodes = 0
    private var stillDialog: AlertDialog? = null
    private var stillLeft = 30
    private val stillTick = object : Runnable {
        override fun run() {
            val d = stillDialog ?: return
            stillLeft--
            if (stillLeft <= 0) {
                // Nobody answered: stay stopped and let the TV screensaver come back.
                d.dismiss()
                stillDialog = null
                ScreenOn.set(this@PlayerActivity, false)
                showMsg("Paused - are you still watching?\nPress OK to continue")
                return
            }
            d.setMessage("Next episode starts when you press Continue.\nStopping in $stillLeft seconds.")
            handler.postDelayed(this, 1000)
        }
    }

    private fun askStillWatching() {
        val title = (Store.seriesItem?.name ?: Store.playlist.getOrNull(Store.playIndex)?.name ?: "").ifBlank { "this show" }
        stillLeft = 30
        stillDialog = TvDialog(this)
            .setTitle("Are you still watching $title?")
            .setMessage("Next episode starts when you press Continue.\nStopping in $stillLeft seconds.")
            .setPositiveButton("Continue") { _, _ -> continueWatching() }
            .setNegativeButton("Stop") { _, _ -> finish() }
            .setCancelable(false)
            .show()
        handler.removeCallbacks(stillTick)
        handler.postDelayed(stillTick, 1000)
    }

    private fun continueWatching() {
        handler.removeCallbacks(stillTick)
        stillDialog = null
        autoEpisodes = 0
        tvMsg.visibility = View.GONE
        ScreenOn.set(this, true)
        if (Store.playIndex + 1 < Store.playlist.size) play(Store.playIndex + 1)
    }

    /** Any button press means someone is watching: reset the episode count. */
    override fun dispatchKeyEvent(ev0: KeyEvent): Boolean {
        val event = KeyMap.translate(this, ev0) // custom remote buttons (Settings > Remote buttons)
        // Remote's Rewind / Fast Forward in catch-up, movies and episodes: caught here, before the play bar takes them.
        // Quick press: 10 seconds back/forward (same as Left/Right). Held: speeds up (30 s, then 1 min jumps). The play bar stays on screen.
        if ((archive || isVodNow) && optScroll.visibility != View.VISIBLE &&
            (event.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || event.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
            val dir = if (event.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) -1 else 1
            if (event.action == KeyEvent.ACTION_DOWN) {
                autoEpisodes = 0
                player?.let { holdSeek(it, dir, event) }
                view.showController()
            } else if (event.action == KeyEvent.ACTION_UP) seekDir = 0
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            autoEpisodes = 0
            // After the prompt timed out, OK continues to the next episode.
            if (stillDialog == null && tvMsg.visibility == View.VISIBLE && tvMsg.text.startsWith("Paused - are you still") &&
                (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)
            ) {
                continueWatching()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Moving to another list (a search or a channel number from a different group): remember the channel and group
     * we are leaving, so Previous Channel can come back to it.
     */
    private fun leaveTo(newList: List<Channel>) {
        val cur = Store.playlist.getOrNull(Store.playIndex)
        if (cur != null && !cur.vod) { Store.prevId = cur.id; Store.prevList = Store.playlist }
        Store.playlist = newList
        Store.playIndex = -1 // play() then doesn't mistake a channel of the new list for the one we left
    }

    private fun previousChannel() {
        val pid = Store.prevId
        if (pid.isEmpty()) { Toast.makeText(this, "No previous channel yet", Toast.LENGTH_SHORT).show(); return }
        val idx = Store.playlist.indexOfFirst { it.id == pid }
        if (idx >= 0) { goLocked(Store.playlist[idx]) { play(idx) }; return }
        // The previous channel is in another group: go back to that group, then to the channel.
        val back = if (Store.prevList.any { it.id == pid }) Store.prevList else Store.channels
        val j = back.indexOfFirst { it.id == pid }
        if (j >= 0) { goLocked(back[j]) { leaveTo(back); play(j) }; return }
        Toast.makeText(this, "No previous channel yet", Toast.LENGTH_SHORT).show()
    }

    /** Asks for the parental password first if the channel is in a locked group, same as every other way of
     * reaching a channel. Previous Channel used to skip this and jump straight in. */
    private fun goLocked(ch: Channel, go: () -> Unit) {
        val cu = Cust(this, "l")
        if (cu.closed(cu.groupOf(ch)) || cu.closed(ch.genreId)) Parental.ask(this, true) { go() } else go()
    }

    // ----- Pause live TV -----
    private var livePausedAt = 0L
    private var livePausedProg: Program? = null

    /**
     * Pauses live TV; pressing again continues from where it was paused. A short pause continues from what the
     * player already holds. A longer one continues from the provider's catch-up recording when the channel has it;
     * other channels can't be continued from the past, so they go back to live.
     */
    private fun toggleLivePause() {
        val pl = player ?: return
        val ch = Store.playlist.getOrNull(Store.playIndex) ?: return
        val now = System.currentTimeMillis() / 1000
        if (livePausedAt == 0L) {
            pl.pause()
            livePausedAt = now
            livePausedProg = Store.nowNext(ch).first
            showMsg("Paused\nPress Play/Pause or OK > Resume to Continue")
            return
        }
        val at = livePausedAt
        val p = livePausedProg
        livePausedAt = 0L
        tvMsg.visibility = View.GONE
        if (now - at <= 20) { pl.play(); return }
        if (ch.archiveDays > 0 && p != null && p.id.isNotEmpty() && at < p.stop) {
            playArchive(ch, p, maxOf(0L, (at - p.start) * 1000))
            return
        }
        Toast.makeText(this, "This channel can't continue from where you paused. Back to live.", Toast.LENGTH_LONG).show()
        play(Store.playIndex)
    }

    private fun rewindLive10() {
        val ch = Store.playlist.getOrNull(Store.playIndex) ?: return
        val cur = Store.nowNext(ch).first
        if (ch.archiveDays <= 0 || cur == null || cur.id.isEmpty()) {
            Toast.makeText(this, "Rewind isn't available on this channel", Toast.LENGTH_SHORT).show()
            return
        }
        val now = System.currentTimeMillis() / 1000
        playArchive(ch, cur, maxOf(0L, (now - cur.start - 10) * 1000))
    }

    /** Transparent, side-scrolling options bar along the bottom (OK button). */
    private fun showQuickOptions() {
        val ch = Store.playlist.getOrNull(Store.playIndex)
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (archive || isVodNow) {
            labels.add("Play / Pause")
            acts.add { player?.let { it.playWhenReady = !it.playWhenReady } }
            labels.add("Back 10 Seconds")
            acts.add { player?.let { it.seekTo(maxOf(0L, it.currentPosition - 10000L)) } }
            labels.add("Forward 10 Seconds")
            acts.add { player?.let { it.seekTo(it.currentPosition + 10000L) } }
            labels.add("Restart")
            acts.add { player?.seekTo(0L) }
        }
        labels.add("Aspect Ratio")
        acts.add { SettingsDialog.chooseAspect(this, view) }
        if (isVodNow) {
            labels.add("Open in Another Player")
            acts.add { openExternal() }
        }
        labels.add("Video on Demand")
        acts.add {
            // Same movie screen as the main screen's button (grid or rows, per Settings).
            startActivity(Intent(this, if (Prefs.vodStyle(this) == 0) VodGridActivity::class.java else VodHomeActivity::class.java))
            finish()
        }
        labels.add("Audio Track")
        acts.add { player?.let { SettingsDialog.chooseTrack(this, it, C.TRACK_TYPE_AUDIO, false) } }
        labels.add("Subtitles")
        acts.add { player?.let { SettingsDialog.chooseTrack(this, it, C.TRACK_TYPE_TEXT, true) } }
        if (ch != null && isEpisode(ch) && Store.playIndex + 1 < Store.playlist.size) {
            labels.add("Next Episode")
            acts.add { play(Store.playIndex + 1) }
        }
        if (ch != null && ch.vod) {
            val favCh = if (isEpisode(ch)) (seriesOf(ch) ?: ch) else ch
            labels.add(if (VodLib.isFav(this, favCh.id)) (if (favCh !== ch) "Remove Series from Favorites" else "Remove Favorite") else (if (favCh !== ch) "Add Series to Favorites" else "Add Favorite"))
            acts.add {
                val added = VodLib.toggleFav(this, favCh)
                Toast.makeText(this, if (added) "Added to My Favorites" else "Removed from My Favorites", Toast.LENGTH_SHORT).show()
            }
        } else if (ch != null) {
            labels.add(if (Prefs.favs(this).contains(ch.id)) "Remove Favorite" else "Add Favorite")
            acts.add {
                val added = Prefs.toggleFav(this, ch.id)
                Toast.makeText(this, if (added) "Added to favorites" else "Removed from favorites", Toast.LENGTH_SHORT).show()
            }
            // Previous channel is always offered, so "Back to live" (catch-up) sits 4th, where Catch-up is when live.
            labels.add("Previous Channel")
            acts.add { previousChannel() }
            labels.add("Go to Channel")
            acts.add { askChannelNumber() }
            if (!archive) {
                labels.add(if (livePausedAt != 0L) "Resume" else "Pause")
                acts.add { toggleLivePause() }
            }
            if (archive) {
                labels.add("Back to Live")
                acts.add { goLive() }
            } else {
                if (ch.archiveDays > 0) {
                    labels.add("Catch-Up")
                    acts.add { showCatchup() }
                }
                labels.add("TV Guide")
                acts.add { openGuide() }
            }
        }
        if (!isVodNow) {
            labels.add("Search Live TV")
            acts.add { GuideSearch.show(this, { c -> goToFound(c, null) }, { c, pr -> goToFound(c, pr) }) }
        }
        labels.add("Sleep: " + sleepLabel)
        acts.add { chooseSleep() }
        labels.add("Info")
        acts.add { showDetails() }
        if (errDetails.isNotEmpty() && tvMsg.visibility == View.VISIBLE) {
            labels.add("Error Details")
            val d = Profiles.scrub(this, errDetails)
            acts.add { TvDialog(this).setTitle("Error Details").setMessage(d).setPositiveButton("Close", null).show() }
        }
        labels.add("Settings")
        acts.add { SettingsDialog.show(this, player, view) }

        // Order of the OK menu (the customer's choice); anything not listed keeps its place after these.
        val pri = listOf("Previous Channel", "Go to Channel", "Pause", "Resume", "Info", "Aspect Ratio", "Video on Demand", "Catch-Up", "Back to Live", "Add Favorite", "Remove Favorite", "Sleep", "Settings")
        val order = labels.indices.sortedBy { i -> pri.indexOfFirst { labels[i].startsWith(it) }.let { if (it < 0) pri.size + i else it } }
        val l2 = order.map { labels[it] }; val a2 = order.map { acts[it] }
        labels.clear(); labels.addAll(l2); acts.clear(); acts.addAll(a2)

        optRow.removeAllViews()
        for (i in labels.indices) {
            val t = TextView(this)
            t.text = labels[i]
            t.setTextColor(Ui.rowText(Color.WHITE))
            t.textSize = 16f
            t.setPadding(dp(20), dp(12), dp(20), dp(12))
            t.isFocusable = true
            t.isClickable = true
            t.background = focusBg(this, 0x88000000.toInt(), 24)
            t.setOnClickListener {
                hideOptions()
                acts[i]()
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = dp(10)
            optRow.addView(t, lp)
        }
        handler.removeCallbacks(hideRun)
        overlay.visibility = View.GONE
        optScroll.scrollTo(0, 0)
        optScroll.visibility = View.VISIBLE
        optRow.getChildAt(0)?.requestFocus()
        handler.removeCallbacks(optHide)
        handler.postDelayed(optHide, 10000)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && !archive && !isVodNow && optScroll.visibility != View.VISIBLE) {
            leftLong = true
            previousChannel()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    /**
     * Tap: 10 s (Left/Right and Rewind/Fast Forward). Held: a jump about 4 times a second, the tap amount each for the first
     * 2 seconds, then 30 s, then 1 minute after 5 seconds. Letting go plays from where it got to.
     */
    private fun holdSeek(pl: ExoPlayer, dir: Int, event: KeyEvent?, tap: Long = 10000L) {
        val now = android.os.SystemClock.uptimeMillis()
        val first = event == null || event.repeatCount == 0 || seekDir != dir
        if (first) {
            seekDir = dir
            seekHoldStart = now
            seekLastJump = now
            seekTarget = clampSeek(pl, pl.currentPosition + dir * tap)
            pl.seekTo(seekTarget)
            return
        }
        if (now - seekLastJump < 250) return
        val held = now - seekHoldStart
        val step = if (held < 2000) tap else if (held < 5000) 30000L else 60000L
        seekLastJump = now
        seekTarget = clampSeek(pl, seekTarget + dir * step)
        pl.seekTo(seekTarget)
    }

    private fun clampSeek(pl: ExoPlayer, t: Long): Long {
        val dur = pl.duration
        val max = if (dur != C.TIME_UNSET && dur > 2000) dur - 1000 else Long.MAX_VALUE
        return t.coerceIn(0L, max)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (seekDir != 0 && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
            seekDir = 0
            if (archive || isVodNow) return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && leftDown) {
            // Short press of Left on live TV opens the TV guide (Right opens catch-up) (no longer depends on key tracking,
            // which some Fire TV / Android TV remotes don't report).
            leftDown = false
            val wasLong = leftLong
            leftLong = false
            if (!wasLong && !archive && !isVodNow && optScroll.visibility != View.VISIBLE && event?.isCanceled != true) openGuide()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(sleepRun)
        handler.removeCallbacks(stillTick)
        handler.removeCallbacks(stuckRun)
        handler.removeCallbacks(statusRun)
        handler.removeCallbacks(archiveStall)
    }

    /** Touch or remote: someone is there, so start counting episodes again. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        if (stillDialog == null) autoEpisodes = 0
    }

    private fun goLive() {
        archive = false
        play(Store.playIndex)
    }

    private fun showCatchup() {
        val ch = Store.playlist.getOrNull(Store.playIndex) ?: return
        if (ch.vod) return
        if (ch.archiveDays <= 0) {
            Toast.makeText(this, "No catch-up on this channel", Toast.LENGTH_SHORT).show()
            return
        }
        val cur = Store.nowNext(ch).first
        val hasCur = cur != null && cur.id.isNotEmpty()
        val labels = ArrayList<String>()
        labels.add("Search Catch-Up")
        if (hasCur) labels.add("Restart: ${cur!!.title}")
        val fmt = SimpleDateFormat("EEE MMM d", Locale.getDefault())
        for (d in 0 until ch.archiveDays) {
            labels.add(
                if (d == 0) "Today" else if (d == 1) "Yesterday"
                else fmt.format(Date(System.currentTimeMillis() - d * 86400000L))
            )
        }
        TvDialog(this)
            .setTitle("Catch-up  (" + ch.archiveDays + " days)")
            .setItems(labels.toTypedArray()) { _, w0 ->
                if (w0 == 0) { Catchup.search(this, ch) { p -> playArchive(ch, p) }; return@setItems }
                val which = w0 - 1
                if (hasCur && which == 0) playArchive(ch, cur!!)
                else loadDay(ch, which - (if (hasCur) 1 else 0))
            }
            .show()
    }

    private fun loadDay(ch: Channel, dayOffset: Int) {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            .format(Date(System.currentTimeMillis() - dayOffset * 86400000L))
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                try { Store.api?.archiveDay(ch.id, date) } catch (e: Exception) { null }
            }
            val now = System.currentTimeMillis() / 1000
            val past = list?.filter { it.start < now }?.sortedBy { it.start } ?: emptyList()
            if (past.isEmpty()) {
                Toast.makeText(this@PlayerActivity, "No catch-up programs found for that day.\nPortal said: " + (Store.api?.archiveDiag ?: "").take(160), Toast.LENGTH_LONG).show()
                return@launch
            }
            val labels = past.map { "${Ui.fmtTime(it.start)}   ${it.title}" }
            TvDialog(this@PlayerActivity)
                .setTitle(date)
                .setItems(labels.toTypedArray()) { _, w -> playArchive(ch, past[w]) }
                .show()
        }
    }

    /** Where the last catch-up stream ran out (ms), while we keep asking for the growing recording; -1 = not asking. */
    private var archiveEndAt = -1L
    private val archiveStall = Runnable {
        val pl = player
        if (isFinishing || !archive || pl == null || pl.playbackState != Player.STATE_BUFFERING) return@Runnable
        // Only a stream that was already playing (not one still opening) counts as having run out.
        if (pl.currentPosition > 5000L) continueArchive()
    }

    /**
     * A catch-up stream ran out before the show did (a show that is still airing: the recording only held what
     * existed when the link was asked for). Ask for the recording again and carry on from the same second.
     * If the recording hasn't grown, stop asking and say so.
     */
    private fun continueArchive() {
        val ch = Store.playlist.getOrNull(Store.playIndex) ?: return
        val p = archiveProg ?: return
        val pl = player ?: return
        val pos = pl.currentPosition
        val showMs = (p.stop - p.start) * 1000L
        // The show itself is over: nothing more to ask for.
        if (showMs > 0 && pos >= showMs - 20000L) { archiveEndAt = -1L; return }
        // Asked before and it ran out at about the same place: the provider has nothing more recorded yet.
        if (archiveEndAt >= 0 && pos < archiveEndAt + 3000L) {
            archiveEndAt = -1L
            showMsg("That's all the provider has recorded of this show so far.\nPress Back to return to live TV.")
            return
        }
        archiveEndAt = pos
        playArchive(ch, p, maxOf(0L, pos - 2000L), true)
    }

    private fun playArchive(ch: Channel, p: Program, startMs: Long = 0L, resume: Boolean = false) {
        if (!resume) archiveEndAt = -1L
        job?.cancel()
        spinner.visibility = View.VISIBLE
        tvMsg.visibility = View.GONE
        job = lifecycleScope.launch {
            val url = withContext(Dispatchers.IO) {
                // Regional channel on the Eastern guide: ask for the portal's slot that really holds this show.
                try { Store.api?.archiveLink(GuideShift.archiveTarget(ch.id, p)) } catch (e: Exception) { null }
            }
            if (url == null) {
                spinner.visibility = View.GONE
                showMsg("Catch-up isn't available for this program\nPortal said: " + (Store.api?.archiveDiag ?: "").take(200))
                return@launch
            }
            archive = true
            archiveProg = p
            view.useController = true
            updateChips(ch)
            tvName.text = "${ch.name}  -  catch-up"
            tvNow.text = "${p.title}   ${Ui.fmtTime(p.start)} - ${Ui.fmtTime(p.stop)}"
            tvNow.visibility = View.VISIBLE
            tvNext.visibility = View.GONE
            showOverlay()
            player?.setMediaItem(MediaItem.fromUri(url), startMs)
            player?.prepare()
            player?.playWhenReady = true
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            SettingsDialog.show(this, player, view)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_INFO) {
            showDetails()
            return true
        }
        if (optScroll.visibility == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_BACK) { hideOptions(); return true }
            handler.removeCallbacks(optHide)
            handler.postDelayed(optHide, 10000)
            return super.onKeyDown(keyCode, event)
        }
        if (archive || isVodNow) {
            val pl = player
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    if (pl != null) holdSeek(pl, -1, event)
                    if (archive) view.showController() else showOverlay()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (pl != null) holdSeek(pl, 1, event)
                    if (archive) view.showController() else showOverlay()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    showQuickOptions(); return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (pl != null) pl.playWhenReady = !pl.playWhenReady
                    if (archive) view.showController() else showOverlay()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (!archive) showOverlay()
                    view.showController(); return true
                }
            }
            return super.onKeyDown(keyCode, event)
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (event == null || event.repeatCount == 0) { leftDown = true; leftLong = false }
                event?.startTracking()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { rewindLive10(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { toggleLivePause(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (livePausedAt == 0L) toggleLivePause(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (livePausedAt != 0L) toggleLivePause(); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                Toast.makeText(this, "Fast forward works while watching catch-up", Toast.LENGTH_SHORT).show()
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { step(1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { step(-1); return true }
            // Live full screen: first OK shows the channel info banner (as when changing channel);
            // OK again while the banner is showing opens the OK menu.
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (overlay.visibility == View.VISIBLE) showQuickOptions()
                else Store.playlist.getOrNull(Store.playIndex)?.let { showInfo(it) }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { showCatchup(); return true }
            KeyEvent.KEYCODE_GUIDE -> { openGuide(); return true }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                numBuf += (keyCode - KeyEvent.KEYCODE_0).toString()
                tvNum.text = numBuf
                tvNum.visibility = View.VISIBLE
                handler.removeCallbacks(numRun)
                handler.postDelayed(numRun, 1500)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
