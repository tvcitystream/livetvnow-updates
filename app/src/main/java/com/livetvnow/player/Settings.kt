package com.livetvnow.player

import android.content.Context
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Settings menu (remote Menu button). */
object SettingsDialog {
    // Picture shapes, laid out like STBEmu's menu. The numbers are what is saved (0-6 kept from earlier versions).
    private val aspectNames = mapOf(
        0 to "Auto (Default)", 1 to "Fill   (Stretch to Screen)", 2 to "Zoom   (Crop to Fill)",
        3 to "16:9", 4 to "4:3", 7 to "16:10", 8 to "2:1", 9 to "21:9",
        10 to "1:1", 11 to "5:4", 12 to "11:8", 13 to "14:10", 14 to "3:2", 15 to "14:9",
        16 to "Fit Horizontal", 17 to "Fit Vertical",
        5 to "Zoom +15%   (Trims Built-In Black Bars)", 6 to "Zoom +33%   (Fills a 4:3 Show Inside a Wide Picture)")
    /** Forced picture shapes (the picture is shown in that shape, fitted to the screen). */
    private val aspectRatios = mapOf(3 to 16f / 9f, 4 to 4f / 3f, 7 to 16f / 10f, 8 to 2f, 9 to 21f / 9f,
        10 to 1f, 11 to 5f / 4f, 12 to 11f / 8f, 13 to 14f / 10f, 14 to 3f / 2f, 15 to 14f / 9f)
    private val aspectGroups = listOf(
        "Standard   (16:9, 16:10, 4:3, 2:1, 21:9)" to listOf(3, 7, 4, 8, 9),
        "Non-Standard   (1:1, 5:4, 11:8, 14:10, 3:2, 14:9)" to listOf(10, 11, 12, 13, 14, 15),
        "Dynamic   (Fit Horizontal, Fit Vertical, Fill)" to listOf(16, 17, 1),
        "Zoom   (Crop, +15%, +33%)" to listOf(2, 5, 6))
    fun aspectLabel(m: Int): String = aspectNames[m] ?: aspectNames.getValue(0)
    private val bufferNames = listOf("Small (Fast Channel Change)", "Normal (Default)", "Large (Slow Internet)")

    fun applyAspect(view: PlayerView, mode: Int) {
        val parent = view.parent as? View
        val pw = if (parent != null && parent.width > 0) parent.width else view.resources.displayMetrics.widthPixels
        val ph = if (parent != null && parent.height > 0) parent.height else view.resources.displayMetrics.heightPixels
        val lp = (view.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(-1, -1)
        lp.gravity = Gravity.CENTER
        lp.width = -1
        lp.height = -1
        view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        when (mode) {
            1 -> view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            2 -> view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            in aspectRatios.keys -> {
                val r = aspectRatios.getValue(mode)
                var w = pw
                var h = (w / r).toInt()
                if (h > ph) { h = ph; w = (h * r).toInt() }
                lp.width = w
                lp.height = h
                view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            }
            // Real zoom: the picture is made bigger than the screen and the edges are cut off, so black bars that
            // are part of the picture itself go away. Works on every channel, whatever shape it says it is.
            5, 6 -> view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            // Keep the picture's own shape: fill the width (top/bottom may be cut) or the height (sides may be cut).
            16 -> view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
            17 -> view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT
        }
        view.layoutParams = lp
        // Only the picture is enlarged (the play bar and buttons stay on screen).
        val frame = view.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
        if (frame != null) {
            val flp = (frame.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(-1, -1)
            flp.gravity = Gravity.CENTER
            if (mode == 5 || mode == 6) {
                val z = if (mode == 5) 1.15f else 1.33f
                flp.width = (pw * z).toInt()
                flp.height = (ph * z).toInt()
            } else {
                flp.width = -1
                flp.height = -1
            }
            frame.layoutParams = flp
        }
    }

    /** Settings open freely; only "Parental controls" inside asks for the password. */
    fun show(act: AppCompatActivity, player: ExoPlayer?, view: PlayerView?) {
        showMenu(act, player, view)
    }

    /** A settings entry: label + what it does (the action's result is ignored). */
    private fun itm(label: String, f: () -> Unit): Pair<String, () -> Unit> = Pair(label, f)

    /** One settings screen: a list of items, with Back returning to the main Settings list. */
    private fun page(act: AppCompatActivity, title: String, items: List<Pair<String, () -> Unit>>, back: (() -> Unit)?) {
        val b = TvDialog(act)
            .setTitle(title.uppercase(java.util.Locale.getDefault()))
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
        if (back != null) {
            b.setNegativeButton("Back") { _, _ -> back() }
            // The remote's Back key goes back one page too (to the main Settings list), instead of closing Settings.
            b.setOnCancelListener { back() }
        }
        bigger(b.show())
    }

    /** Settings pages read a little bigger than other popups: larger heading and rows. */
    private fun bigger(d: AlertDialog) {
        d.findViewById<android.widget.TextView>(androidx.appcompat.R.id.alertTitle)?.textSize = 21.5f
        d.listView?.let { lv -> lv.adapter?.let { a -> lv.adapter = BigRows(a) } }
    }

    /** The same rows as the popup's own list, in larger text (clicks still go to the popup's own handler). */
    private class BigRows(private val inner: android.widget.ListAdapter) : android.widget.BaseAdapter() {
        override fun getCount() = inner.count
        override fun getItem(position: Int): Any? = inner.getItem(position)
        override fun getItemId(position: Int) = inner.getItemId(position)
        override fun hasStableIds() = inner.hasStableIds()
        override fun getViewTypeCount() = inner.viewTypeCount
        override fun getItemViewType(position: Int) = inner.getItemViewType(position)
        override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup?): View {
            val v = inner.getView(position, convertView, parent)
            // Settings rows always show an outline, independent of the Row Borders toggle (that one is for the
            // channel list only).
            (v as? android.widget.TextView)?.let { tv ->
                tv.textSize = 17.5f
                tv.background = Ui.menuRowBg(tv.context)
                val h = tv.context.dp(10)
                val vt = tv.context.dp(6)
                tv.setPadding(h, vt, h, vt)
            }
            return v
        }
    }

    /** Main Settings list: the topic name in capitals, its description after it as it was ("PLAYBACK   (Picture, ...)"). */
    private fun capHead(s: String): String {
        val i = s.indexOf("   (")
        return if (i < 0) s.uppercase(java.util.Locale.getDefault()) else s.substring(0, i).uppercase(java.util.Locale.getDefault()) + s.substring(i)
    }

    /** Settings, grouped by topic. Short Title Case names; a current value follows a colon. */
    private fun showMenu(act: AppCompatActivity, player: ExoPlayer?, view: PlayerView?) {
        val top: () -> Unit = { showMenu(act, player, view) }
        val items = ArrayList<Pair<String, () -> Unit>>()
        // When the subscription ends (from the activation server, or from the portal itself for direct logins),
        // and Renew (QR code to scan with a phone).
        Sub.line(act)?.let { l -> items.add(itm("Subscription   (" + l + ")") { act.startActivity(Intent(act, RenewActivity::class.java)) }) }
        items.add(itm("Profiles   (In Use: " + inUseText(act) + ")") { portalsBack = top; portals(act) })
        items.add(itm("Appearance   (Theme, Brightness & Guide Size)") { appearance(act, top) })
        items.add(itm("Playback   (Picture, Audio & Episodes)") { playback(act, player, view, top) })
        items.add(itm("Channels   (Groups & Startup Channel)") { channels(act, top) })
        items.add(itm("Parental Controls   (Password & Locked Groups)") { Parental.ask(act, false) { parental(act, top) } })
        items.add(itm("Remote Control" + (if (KeyMap.all(act).isEmpty()) "   (Button Shortcuts)" else "   (" + KeyMap.all(act).size + " Changed)")) { KeyMap.show(act) })
        items.add(itm("System   (About & Updates)") { system(act, top) })
        items.add(itm("Exit") {
            TvDialog(act).setTitle("Exit LiveTVNow?")
                .setPositiveButton("Exit") { _, _ -> act.finishAffinity() }
                .setNegativeButton("Cancel", null).show()
        })
        page(act, "Settings", items.map { Pair(capHead(it.first), it.second) }, null)
    }

    private fun onOff(b: Boolean) = if (b) "On" else "Off"

    private fun appearance(act: AppCompatActivity, back: () -> Unit) {
        val gsNames = arrayOf("Small (Default, Most Channels)", "Medium", "Large (Bigger Text)")
        val vsNames = arrayOf("Grid With Categories (Default)", "Poster Rows")
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add(itm("Theme: " + Ui.themes[Ui.themeIndex(act)].name) { chooseTheme(act, back) })
        items.add(itm("Brightness: " + Ui.brightNames[Ui.brightIndex(act)]) { chooseBright(act, back) })
        items.add(itm("Row Borders   (" + (if (Prefs.rowBorder(act)) "On" else "Off") + ")") {
            TvDialog(act).bordered()
                .setTitle("Row Borders")
                .setSingleChoiceItems(arrayOf("Off   (Default)", "On   (Outline Around Each Row)"), if (Prefs.rowBorder(act)) 1 else 0) { d, w ->
                    Prefs.setRowBorder(act, w == 1); d.dismiss()
                    if (act is MainActivity) act.relayoutList()
                    appearance(act, back)
                }
                .setOnCancelListener { appearance(act, back) }
                .show()
        })
        items.add(itm("Video on Demand Layout: " + vsNames[Prefs.vodStyle(act).coerceIn(0, 1)]) {
            TvDialog(act).bordered()
                .setTitle("Video on Demand Layout")
                .setSingleChoiceItems(vsNames, Prefs.vodStyle(act).coerceIn(0, 1)) { d, w -> Prefs.setVodStyle(act, w); d.dismiss(); appearance(act, back) }
                .setOnCancelListener { appearance(act, back) }
                .show()
        })
        items.add(itm("Now Playing Color: " + Ui.nowColors[Ui.nowColorIndex(act)].first) {
            val cur = Ui.nowColorIndex(act)
            TvDialog(act).bordered()
                .setTitle("Now Playing Color")
                .setSingleChoiceItems(Ui.nowColors.map { it.first }.toTypedArray(), cur) { d, w ->
                    d.dismiss()
                    if (w == cur) return@setSingleChoiceItems
                    Ui.setNowColor(act, w)
                    Toast.makeText(act, "Applying...", Toast.LENGTH_SHORT).show()
                    // Reopen so every screen picks up the new color (channels load from cache, so it's quick).
                    act.startActivity(Intent(act, LoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                }
                .setNegativeButton("Cancel", null)
                .setOnCancelListener { appearance(act, back) }
                .show()
        })
        items.add(itm("Guide Size: " + gsNames[Prefs.guideSize(act).coerceIn(0, 2)]) {
            TvDialog(act).bordered()
                .setTitle("Guide Size")
                .setSingleChoiceItems(gsNames, Prefs.guideSize(act).coerceIn(0, 2)) { d, w ->
                    Prefs.setGuideSize(act, w); d.dismiss(); appearance(act, back)
                }
                .setOnCancelListener { appearance(act, back) }
                .show()
        })
        val lsNames = arrayOf("Full Rows", "Compact Rows", "Smallest Rows")
        items.add(itm("Main Page Channel List   (" + lsNames[Prefs.listStyle(act).coerceIn(0, 2)] + ")") {
            val names = arrayOf(
                "Full Rows   (Now & Next With Times)",
                "Compact Rows   (Now & Next, Shorter Rows)",
                "Smallest Rows   (Names Only, Program List Under Preview)"
            )
            TvDialog(act).bordered()
                .setTitle("Main Page Channel List")
                .setSingleChoiceItems(names, Prefs.listStyle(act).coerceIn(0, 2)) { d, w ->
                    Prefs.setListStyle(act, w)
                    d.dismiss()
                    if (act is MainActivity) act.relayoutList()
                    appearance(act, back)
                }
                .setOnCancelListener { appearance(act, back) }
                .show()
        })
        items.add(itm("Main Page Layout   (" + (if (Prefs.listLeft(act)) "List Left" else "List Right") + ")") {
            val names = arrayOf(
                "List Left, Preview Right   (Default)",
                "Preview Left, List Right"
            )
            TvDialog(act).bordered()
                .setTitle("Main Page Layout")
                .setSingleChoiceItems(names, if (Prefs.listLeft(act)) 0 else 1) { d, w ->
                    Prefs.setListLeft(act, w == 0)
                    d.dismiss()
                    if (act is MainActivity) act.relayoutList()
                    appearance(act, back)
                }
                .setOnCancelListener { appearance(act, back) }
                .show()
        })
        page(act, "Appearance", items, back)
    }

    private fun playback(act: AppCompatActivity, player: ExoPlayer?, view: PlayerView?, back: () -> Unit) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add(itm("Aspect Ratio: " + aspectLabel(Prefs.aspect(act))) { chooseAspect(act, view) { playback(act, player, view, back) } })
        if (player != null) {
            items.add(itm("Audio Track") { chooseTrack(act, player, C.TRACK_TYPE_AUDIO, false) { playback(act, player, view, back) } })
            items.add(itm("Subtitles") { chooseTrack(act, player, C.TRACK_TYPE_TEXT, true) { playback(act, player, view, back) } })
        }
        items.add(itm("Buffer Size: " + bufferNames[Prefs.buffer(act).coerceIn(0, 2)]) { chooseBuffer(act, player, view, back) })
        items.add(itm("4K HDR Picture: " + (if (Prefs.hdr(act)) "On (Best on HDR TVs)" else "Off (Default, No Screen Blackouts)")) {
            Prefs.setHdr(act, !Prefs.hdr(act))
            Toast.makeText(act, "Applies the next time a channel opens full screen", Toast.LENGTH_LONG).show()
            playback(act, player, view, back)
        })
        items.add(itm("Autoplay Next Episode: " + onOff(Prefs.autonext(act))) {
            Prefs.setAutonext(act, !Prefs.autonext(act))
            playback(act, player, view, back)
        })
        val sa = Prefs.stillAsk(act)
        items.add(itm("Still Watching Prompt: " + (if (sa <= 0) "Off" else "After $sa Episodes")) {
            val opts = intArrayOf(0, 3, 4, 5, 6, 8)
            val names = opts.map { if (it == 0) "Off" else "After $it Episodes" + (if (it == 5) " (Default)" else "") }.toTypedArray()
            TvDialog(act).bordered()
                .setTitle("Still Watching Prompt")
                .setSingleChoiceItems(names, maxOf(0, opts.indexOf(Prefs.stillAsk(act)))) { d, w ->
                    Prefs.setStillAsk(act, opts[w]); d.dismiss(); playback(act, player, view, back)
                }
                .setOnCancelListener { playback(act, player, view, back) }
                .show()
        })
        page(act, "Playback", items, back)
    }

    /**
     * Regional channels the provider gives the Eastern (Toronto) guide, moved to when they really air there (see
     * GuideShift). Lists them with how far each is moved; On/Off reloads the guide.
     */
    private fun regionalTimes(act: AppCompatActivity, back: () -> Unit) {
        val on = Prefs.guideShift(act)
        val l = GuideShift.moved()
        val labels = ArrayList<String>()
        labels.add(if (on) "Turn Off   (Show the Provider's Times As They Are)" else "Turn On")
        for ((ch, d) in l) {
            val m = Math.abs(d) / 60
            labels.add("      " + Num.of(act, ch) + "   " + ch.name + "        " + (if (d < 0) "\u2212" else "+") + (m / 60) + ":" + String.format(java.util.Locale.ROOT, "%02d", m % 60))
        }
        if (l.isEmpty()) labels.add("      No channels need it on this portal")
        val d = TvDialog(act)
            .setTitle("Regional Guide Times   (" + (if (on) "On" else "Off") + ")")
            .setItems(labels.toTypedArray()) { _, w ->
                if (w == 0) {
                    Prefs.setGuideShift(act, !on)
                    GuideShift.enabled = !on
                    // The guide in memory was stored with the old setting: start it again.
                    Store.epg.clear(); Store.past.clear(); Store.pastLoaded.clear(); Store.epgAt = 0L
                    Toast.makeText(act, "Reloading the guide", Toast.LENGTH_SHORT).show()
                    reload(act)
                } else regionalTimes(act, back)
            }
            .setNegativeButton("Back") { _, _ -> channels(act, back) }
            .setOnCancelListener { channels(act, back) }
            .show()
        bigger(d)
    }

    private fun channels(act: AppCompatActivity, back: () -> Unit) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add(itm("Customize Groups   (Your Own Groups, Move, Merge & Order)") { Cust.manage(act) { channels(act, back) } })
        items.add(itm("Regional Guide Times: " + onOff(Prefs.guideShift(act)) + "   (" + GuideShift.moved().size + " Channels)") { regionalTimes(act, back) })
        items.add(itm("Start With Last Channel: " + onOff(Prefs.autostart(act))) {
            Prefs.setAutostart(act, !Prefs.autostart(act))
            channels(act, back)
        })
        items.add(itm("When Opening a Category: " + (if (Prefs.catMemory(act)) "Last Channel Watched (Default)" else "First Channel")) {
            Prefs.setCatMemory(act, !Prefs.catMemory(act))
            channels(act, back)
        })
        page(act, "Channels", items, back)
    }

    /** About this box, updates and the crash report. */
    private fun system(act: AppCompatActivity, back: () -> Unit) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add(itm("About") { about(act, back) })
        items.add(itm("Quick Tips   (How To Get Around)") { Tips.show(act) })
        items.add(itm("Check for Updates   (Version " + Updater.installedName(act) + ")") { Updater.checkNow(act) })
        items.add(itm("Search History: " + onOff(Prefs.searchHist(act))) {
            Prefs.setSearchHist(act, !Prefs.searchHist(act))
            system(act, back)
        })
        CrashLog.last(act)?.let { rep ->
            items.add(itm("Crash Report") {
                val tv = android.widget.TextView(act)
                tv.text = rep
                tv.textSize = 12f
                tv.setPadding(act.dp(16), act.dp(8), act.dp(16), act.dp(8))
                tv.setTextIsSelectable(true)
                val sv = android.widget.ScrollView(act)
                sv.addView(tv)
                TvDialog(act).setTitle("Crash Report").setView(sv)
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Delete") { _, _ -> CrashLog.clear(act) }
                    .setOnCancelListener { system(act, back) }
                    .show()
            })
        }
        page(act, "System", items, back)
    }

    private var aboutTaps = 0

    /** Version and the box details sent to the portal. Pressing Version 7 times opens the update address (for you only). */
    private fun about(act: AppCompatActivity, back: () -> Unit) {
        val curSn = Store.api?.sn ?: Prefs.serial(act).ifBlank { Stalker.autoSerial(Prefs.mac(act)) }
        val curDid = Store.api?.devId ?: Prefs.devId(act)
        val copyright = "© " + java.text.SimpleDateFormat("yyyy", java.util.Locale.US).format(java.util.Date()) +
            " Andrellicom. All rights reserved. Licensed for personal use only — not for copying or resale."
        val rows = if (Profiles.currentActivated(act)) arrayOf(
            // Activated with a code: the box details stay hidden.
            "Version: " + Updater.installedName(act),
            "Profile: " + (Profiles.current(act)?.name ?: "-") + "   (Activated)",
            copyright
        ) else arrayOf(
            "Version: " + Updater.installedName(act),
            "Profile: " + (Profiles.current(act)?.name ?: "-"),
            "MAC Address: " + Prefs.mac(act),
            "Serial Number: " + curSn + (if (Prefs.serial(act).isBlank()) "   (Automatic)" else ""),
            "Device ID: " + (if (curDid.isBlank()) "None" else curDid.take(16) + (if (curDid.length > 16) "..." else "")),
            copyright
        )
        TvDialog(act).bordered().setTitle("About")
            .setItems(rows) { _, w ->
                if (w == rows.size - 1) { about(act, back); return@setItems } // the copyright line: nothing to tap
                if (w == 0) {
                    aboutTaps++
                    if (aboutTaps >= 7) { aboutTaps = 0; Updater.changeUrl(act); return@setItems }
                } else aboutTaps = 0
                about(act, back)
            }
            .setPositiveButton("Close") { _, _ -> aboutTaps = 0; system(act, back) }
            .setOnCancelListener { aboutTaps = 0; system(act, back) }
            .show()
    }

    private fun chooseBright(act: AppCompatActivity, back: () -> Unit) {
        val cur = Ui.brightIndex(act)
        TvDialog(act).bordered()
            .setTitle("Brightness")
            .setSingleChoiceItems(Ui.brightNames.toTypedArray(), cur) { d, w ->
                d.dismiss()
                if (w == cur) return@setSingleChoiceItems
                Ui.setBright(act, w)
                Toast.makeText(act, "Applying...", Toast.LENGTH_SHORT).show()
                act.startActivity(
                    Intent(act, LoginActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
            }
            .setNegativeButton("Cancel", null)
            .setOnCancelListener { appearance(act, back) }
            .show()
    }

    private fun parental(act: AppCompatActivity, back: () -> Unit) {
        val items = listOf(
            itm(if (Parental.has(act)) "Change Password" else "Set Password") { Parental.manage(act) { parental(act, back) } },
            itm("Lock Live TV Groups") { Cust.pickLocks(act, "l") { parental(act, back) } },
            itm("Lock Movie & Series Groups") { Cust.pickLocks(act, "v") { parental(act, back) } },
            itm("Lock Now   (Lock Unlocked Groups Again)") {
                Parental.unlocked = false
                Toast.makeText(act, "Locked groups are locked again", Toast.LENGTH_SHORT).show()
                if (act is MainActivity) act.reloadList()
            }
        )
        TvDialog(act).bordered()
            .setTitle("Parental Controls")
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
            .setNegativeButton("Close") { _, _ -> back() }
            .setOnCancelListener { back() }
            .show()
    }

    /** Profiles, like STBEmu: pick, add, reload, startup choice, sign out. Each profile opens its own options. */
    /** Where Back on the Profiles page goes: the main Settings list it was opened from. */
    private var portalsBack: (() -> Unit)? = null

    private fun portals(act: AppCompatActivity) {
        // Each portal's first profile is its Main row (with the portal's name, if it has one); the other profiles on
        // that portal sit indented under it. OK on any name opens that profile's options.
        val all = Profiles.list(act)
        val groups = LinkedHashMap<String, ArrayList<Profiles.P>>()
        for (p in all) groups.getOrPut(p.hostKey()) { ArrayList() }.add(p)
        val rows = ArrayList<Profiles.P>()
        val labels = ArrayList<String>()
        // The portal's name is the left column and its profiles the right one (spaces pad the names to about the same width).
        val pnames = groups.keys.associateWith { Profiles.portalName(act, it) }
        val wide = pnames.values.maxOfOrNull { it.length } ?: 0
        for ((k, ps) in groups) {
            val main = ps[0]
            val pn = pnames[k] ?: ""
            if (pn.isNotEmpty()) {
                val gap = " ".repeat((wide - pn.length) * 2 + 8)
                labels.add(mark(act, main) + pn + gap + userName(main) + "   (Main)")
                rows.add(main)
                val pad = " ".repeat(wide * 2 + 8 + 4)
                for (u in ps.drop(1)) { labels.add(mark(act, u) + pad + "\u2013  " + userName(u)); rows.add(u) }
            } else {
                labels.add(mark(act, main) + userName(main) + "   (Main)")
                rows.add(main)
                for (u in ps.drop(1)) { labels.add(mark(act, u) + "          \u2013  " + userName(u)); rows.add(u) }
            }
        }
        val l = rows // profile lines first, then the fixed items
        labels.add("Add Portal")
        labels.add("Reload Channels   (Channels & Guide)")
        labels.add("At Startup: " + (if (Prefs.askProfile(act)) "Ask Who's Watching" else "Last Profile"))
        labels.add("STB Model: " + Prefs.stbModel(act) + (if (Prefs.stbModel(act) == "MAG250") " (Default)" else ""))
        labels.add("Sign Out   (Forget Portal)")
        val d = TvDialog(act)
            .setTitle("PROFILES   (\u25B6 = In Use)")
            .setItems(labels.toTypedArray()) { _, w ->
                when (w - l.size) {
                    0 -> addPortal(act)
                    1 -> reload(act)
                    2 -> {
                        val opts = arrayOf("Last Profile (Default)", "Ask Who's Watching")
                        TvDialog(act).bordered().setTitle("At Startup")
                            .setSingleChoiceItems(opts, if (Prefs.askProfile(act)) 1 else 0) { d, k -> Prefs.setAskProfile(act, k == 1); d.dismiss(); portals(act) }
                            .setOnCancelListener { portals(act) }
                            .show()
                    }
                    3 -> {
                        val ms = Stalker.MODELS
                        val names = ms.map { if (it == "MAG250") "$it (Default)" else it }.toTypedArray()
                        TvDialog(act).bordered().setTitle("STB Model   (Box Type Sent to the Portal)")
                            .setSingleChoiceItems(names, maxOf(0, ms.indexOf(Prefs.stbModel(act)))) { d, k ->
                                d.dismiss()
                                val pick = ms[k]
                                if (pick == Prefs.stbModel(act)) { portals(act); return@setSingleChoiceItems }
                                TvDialog(act).setTitle("Change STB Model?")
                                    .setMessage("The portal will see a $pick box. Some providers ask to register the device again after a change.")
                                    .setPositiveButton("Change") { _, _ ->
                                        Prefs.setStbModel(act, pick)
                                        Stalker.model = pick
                                        reload(act)
                                        portals(act)
                                    }
                                    .setNegativeButton("Cancel") { _, _ -> portals(act) }.show()
                            }
                            .setOnCancelListener { portals(act) }
                            .show()
                    }
                    4 -> TvDialog(act).setTitle("Sign Out?")
                        .setMessage("This device will forget the portal and MAC address in use. You will need to enter them again to watch.")
                        .setPositiveButton("Sign Out") { _, _ -> logout(act) }
                        .setNegativeButton("Cancel", null).show()
                    else -> portalOptions(act, rows[w])
                }
            }
            .setNegativeButton("Back") { _, _ -> portalsBack?.invoke() }
            // The remote's Back key goes back to the main Settings list too, like the other Settings pages.
            .setOnCancelListener { portalsBack?.invoke() }
            .show()
        bigger(d)
    }

    private fun userName(p: Profiles.P): String = p.name.ifBlank { if (p.act) "Profile" else p.mac }
    private fun mark(act: AppCompatActivity, p: Profiles.P) = if (Profiles.isCurrent(act, p)) "\u25B6  " else "      "

    /** "FIERCE - FAMILY" (portal name, then profile), or just the profile when the portal has no name. */
    private fun inUseText(act: AppCompatActivity): String {
        val c = Profiles.current(act) ?: return "-"
        val pn = Profiles.portalName(act, c.hostKey())
        return if (pn.isNotEmpty()) pn + " - " + c.name else c.name
    }

    /** The Main profile of this profile's portal (the first one on it). */
    private fun mainOf(act: AppCompatActivity, p: Profiles.P): Profiles.P? = Profiles.list(act).firstOrNull { it.hostKey() == p.hostKey() }

    /**
     * Add Portal. Once there is more than one portal, each needs a name (shown in Profiles instead of its address):
     * any portal without one is named first, then the new one; the new name is given to it when it connects.
     */
    private fun addPortal(act: AppCompatActivity) {
        val all = Profiles.list(act)
        val open = { act.startActivity(Intent(act, LoginActivity::class.java).putExtra("edit", true).putExtra("new", true)) }
        if (all.isEmpty()) { open(); return }
        val unnamed = all.map { it.hostKey() }.distinct().filter { Profiles.portalName(act, it).isEmpty() }
        fun askNew() = askNameReq(act, "Name for the New Portal   (e.g. IPGuys)", "") { n -> Profiles.setPendingPortalName(act, n); open() }
        fun next(i: Int) {
            if (i >= unnamed.size) { askNew(); return }
            val who = all.first { it.hostKey() == unnamed[i] }
            askNameReq(act, "Name the Portal " + userName(who) + " Is On   (e.g. TipTop)", "") { n ->
                Profiles.setPortalName(act, unnamed[i], n); next(i + 1)
            }
        }
        next(0)
    }

    /** Like askName, but a name is required: an empty box says so and asks again. */
    private fun askNameReq(act: AppCompatActivity, title: String, def: String, ok: (String) -> Unit) {
        val e = android.widget.EditText(act)
        e.setText(def)
        e.setSingleLine(true)
        e.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        TvDialog(act).setTitle(title).setView(e)
            .setPositiveButton("OK") { _, _ ->
                val v = e.text.toString().trim()
                if (v.isNotEmpty()) ok(v)
                else { Toast.makeText(act, "Enter a name to continue", Toast.LENGTH_SHORT).show(); askNameReq(act, title, def, ok) }
            }
            .setNegativeButton("Cancel") { _, _ -> portals(act) }
            .setOnCancelListener { portals(act) }
            .show()
    }

    private fun askName(act: AppCompatActivity, title: String, def: String, ok: (String) -> Unit) {
        val e = android.widget.EditText(act)
        e.setText(def)
        e.setSingleLine(true)
        TvDialog(act).setTitle(title).setView(e)
            .setPositiveButton("OK") { _, _ -> val v = e.text.toString().trim(); if (v.isNotEmpty()) ok(v) }
            .setNegativeButton("Cancel") { _, _ -> portals(act) }
            .setOnCancelListener { portals(act) }
            .show()
    }

    private fun switchTo(act: AppCompatActivity, p: Profiles.P) {
        // A locked profile asks for the app's own Parental Password first (Settings > Profiles > this profile).
        if (p.locked) { Parental.ask(act, false) { doSwitchTo(act, p) }; return }
        doSwitchTo(act, p)
    }

    private fun doSwitchTo(act: AppCompatActivity, p: Profiles.P) {
        val sameAccount = p.portal == Prefs.portal(act) && p.mac == Prefs.mac(act)
        Profiles.setCurrent(act, p)
        Prefs.save(act, p.portal, p.mac, p.serial, p.devId)
        // Same account (e.g. Dad -> Mom): keep the loaded channels, just reload with that profile's favorites and groups.
        if (!sameAccount) resetData(act)
        act.startActivity(Intent(act, LoginActivity::class.java).putExtra("picked", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    private fun portalOptions(act: AppCompatActivity, p: Profiles.P) {
        val cur = Profiles.isCurrent(act, p)
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (!cur) { labels.add("Switch to Profile"); acts.add { switchTo(act, p) } }
        if (cur) {
            labels.add("Reload Portal Connection")
            acts.add { reconnectPortal(act) }
        }
        labels.add(if (p.locked) "Unlock Profile" else "Lock Profile")
        acts.add {
            // Turning the lock off asks for the Parental Password first; turning it on does not.
            val flip = {
                Profiles.setLocked(act, p, !p.locked)
                val np = Profiles.list(act).firstOrNull { it.id == p.id } ?: p
                portalOptions(act, np)
            }
            if (p.locked) Parental.ask(act, false, { portalOptions(act, p) }) { flip() } else flip()
        }
        if (p.act && p.actId.isNotEmpty()) {
            labels.add("Sync This Profile   (" + Sync.statusText(act, p) + ")")
            acts.add {
                Toast.makeText(act, "Syncing...", Toast.LENGTH_SHORT).show()
                act.lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { Sync.push(act, p) }
                    Toast.makeText(act, if (ok) "Synced" else "Couldn't sync: check the internet connection", Toast.LENGTH_SHORT).show()
                    val np = Profiles.list(act).firstOrNull { it.id == p.id } ?: p
                    portalOptions(act, np)
                }
            }
        }
        labels.add("Rename")
        acts.add { askName(act, "Rename Profile", p.name) { n -> Profiles.rename(act, p, n); Toast.makeText(act, "Renamed", Toast.LENGTH_SHORT).show(); portals(act) } }
        labels.add("Copy for Another Person   (Same Account, Own Favorites)")
        acts.add {
            askName(act, "Name for the New Profile   (e.g. Mom)", "") { n ->
                val np = Profiles.copyFor(act, p, n)
                TvDialog(act).setTitle("\"$n\" Created")
                    .setMessage("Same portal and MAC address, with its own favorites, groups and watch history. Switch to it now?")
                    .setPositiveButton("Switch") { _, _ -> switchTo(act, np) }
                    .setNegativeButton("Later") { _, _ -> portals(act) }
                    .setOnCancelListener { portals(act) }
                    .show()
            }
        }
        if (mainOf(act, p)?.id == p.id) {
            labels.add("Add User on This Portal")
            acts.add { act.startActivity(Intent(act, LoginActivity::class.java).putExtra("edit", true).putExtra("new", true).putExtra("portal", p.portal)) }
            val pn = Profiles.portalName(act, p.hostKey())
            labels.add(if (pn.isEmpty()) "Name This Portal" else "Rename Portal   ($pn)")
            acts.add { askNameReq(act, "Portal Name   (e.g. IPGuys)", pn) { n -> Profiles.setPortalName(act, p.hostKey(), n); Toast.makeText(act, "Renamed", Toast.LENGTH_SHORT).show(); portals(act) } }
        }
        // Activated with a code: its connection details are never shown or changed here.
        if (!p.act) labels.add("Edit Connection   (Portal, MAC, Serial)")
        if (!p.act) acts.add {
            TvDialog(act).setTitle("Edit Connection?")
                .setMessage("Change the portal, MAC address or serial number of \"" + p.name + "\". The app reconnects with the new details.")
                .setPositiveButton("Edit") { _, _ ->
                    if (!cur) { Profiles.setCurrent(act, p); Prefs.save(act, p.portal, p.mac, p.serial, p.devId); resetData(act) }
                    act.startActivity(Intent(act, LoginActivity::class.java).putExtra("edit", true))
                }
                .setNegativeButton("Cancel", null).show()
        }
        labels.add("Details")
        acts.add {
            val pn = Profiles.portalName(act, p.hostKey())
            TvDialog(act).setTitle(p.name)
                .setMessage(
                    if (p.act) "Activated With Code" + (if (pn.isNotEmpty()) "\n\nPortal: $pn" else "")
                    else "Portal: " + p.portal + "\n\nMAC Address: " + p.mac +
                        "\n\nSerial Number: " + p.serial.ifBlank { Stalker.autoSerial(p.mac) + "   (Automatic, From the MAC)" })
                .setPositiveButton("Close") { _, _ -> portalOptions(act, p) }
                .setOnCancelListener { portalOptions(act, p) }
                .show()
        }
        labels.add("Delete Profile")
        acts.add {
            val msg = "Its favorites, groups and watch history are deleted too. This can't be undone." +
                (if (cur) "\n\nThis is the profile you're on. Deleting it switches to another profile, or signs out if it's the only one." else "")
            TvDialog(act).setTitle("Delete \"" + p.name + "\"?")
                .setMessage(msg)
                .setPositiveButton("Delete") { _, _ ->
                    Profiles.remove(act, p)
                    Toast.makeText(act, "Deleted", Toast.LENGTH_SHORT).show()
                    if (!cur) { portals(act); return@setPositiveButton }
                    val next = Profiles.list(act).firstOrNull()
                    if (next != null) doSwitchTo(act, next) else logout(act)
                }
                .setNegativeButton("Cancel", null).show()
        }
        TvDialog(act).bordered()
            .setTitle(p.name)
            .setItems(labels.toTypedArray()) { _, w -> acts[w]() }
            .setNegativeButton("Back") { _, _ -> portals(act) }
            .setOnCancelListener { portals(act) }
            .show()
    }

    private fun resetData(act: AppCompatActivity) {
        try { File(act.filesDir, "channels.json").delete() } catch (e: Exception) { }
        try { File(act.filesDir, "epg.json").delete() } catch (e: Exception) { }
        Store.api = null
        Store.channels = emptyList()
        Store.genres = emptyList()
        Store.vodCats = emptyList()
        Store.epg.clear()
        Store.past.clear()
        Store.pastLoaded.clear()
        Store.epgAt = 0L
    }

    private fun chooseTheme(act: AppCompatActivity, back: () -> Unit) {
        val cur = Ui.themeIndex(act)
        TvDialog(act).bordered()
            .setTitle("Theme")
            .setSingleChoiceItems(Ui.themes.map { it.name }.toTypedArray(), cur) { d, w ->
                d.dismiss()
                if (w == cur) return@setSingleChoiceItems
                Ui.setTheme(act, w)
                Toast.makeText(act, "Applying " + Ui.themes[w].name + "...", Toast.LENGTH_SHORT).show()
                // Reopen the app so every screen picks up the new colors (channels load from cache, so it's quick).
                act.startActivity(
                    Intent(act, LoginActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
            }
            .setNegativeButton("Cancel", null)
            .setOnCancelListener { appearance(act, back) }
            .show()
    }

    /** [back], when given, is where the remote's Back key returns to (the Settings submenu this was opened from). */
    fun chooseAspect(act: AppCompatActivity, view: PlayerView?, back: (() -> Unit)? = null) {
        val cur = Prefs.aspect(act)
        val labels = ArrayList<String>()
        labels.add((if (cur == 0) "\u2713  " else "") + aspectLabel(0))
        for ((name, modes) in aspectGroups) labels.add((if (cur in modes) "\u2713  " else "") + name + "   \u25B8")
        val d = TvDialog(act).bordered()
            .setTitle("Aspect Ratio   (Now: " + aspectLabel(cur).substringBefore("   ") + ")")
            .setItems(labels.toTypedArray()) { _, w ->
                if (w == 0) { setAspectMode(act, view, 0); return@setItems }
                val (name, modes) = aspectGroups[w - 1]
                TvDialog(act).bordered()
                    .setTitle(name.substringBefore("   "))
                    .setSingleChoiceItems(modes.map { aspectLabel(it) }.toTypedArray(), modes.indexOf(cur)) { d, k ->
                        d.dismiss()
                        setAspectMode(act, view, modes[k])
                    }
                    .setNegativeButton("Back") { _, _ -> chooseAspect(act, view, back) }
                    .setOnCancelListener { chooseAspect(act, view, back) }
                    .show()
            }
        if (back != null) d.setOnCancelListener { back() }
        d.show()
    }

    private fun setAspectMode(act: AppCompatActivity, view: PlayerView?, m: Int) {
        Prefs.setAspect(act, m)
        if (view != null) applyAspect(view, m)
    }

    private fun chooseBuffer(act: AppCompatActivity, player: ExoPlayer?, view: PlayerView?, back: () -> Unit) {
        TvDialog(act).bordered()
            .setTitle("Buffer Size")
            .setItems(bufferNames.toTypedArray()) { _, w ->
                Prefs.setBuffer(act, w)
                Toast.makeText(act, "Applies the next time the player opens", Toast.LENGTH_LONG).show()
            }
            .setOnCancelListener { playback(act, player, view, back) }
            .show()
    }

    /** [back], when given, is where the remote's Back key returns to (the Settings submenu this was opened from). */
    fun chooseTrack(act: AppCompatActivity, player: ExoPlayer, type: Int, allowOff: Boolean, back: (() -> Unit)? = null) {
        val groups = player.currentTracks.groups.filter { it.type == type }
        if (groups.isEmpty()) {
            Toast.makeText(act, "None available for this stream", Toast.LENGTH_SHORT).show()
            return
        }
        val names = ArrayList<String>()
        val picks = ArrayList<Pair<Tracks.Group, Int>?>()
        if (allowOff) { names.add("Off"); picks.add(null) }
        for (g in groups) {
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val parts = ArrayList<String>()
                if (!f.label.isNullOrBlank()) parts.add(f.label!!)
                if (!f.language.isNullOrBlank()) parts.add(f.language!!)
                if (f.channelCount > 0) parts.add("${f.channelCount}ch")
                names.add(if (parts.isEmpty()) "Track ${names.size + 1}" else parts.joinToString(" / "))
                picks.add(Pair(g, i))
            }
        }
        val d = TvDialog(act).bordered()
            .setTitle(if (type == C.TRACK_TYPE_AUDIO) "Audio Track" else "Subtitles")
            .setItems(names.toTypedArray()) { _, w ->
                val pick = picks[w]
                val b = player.trackSelectionParameters.buildUpon()
                if (pick == null) {
                    b.setTrackTypeDisabled(type, true)
                } else {
                    b.setTrackTypeDisabled(type, false)
                    b.setOverrideForType(TrackSelectionOverride(pick.first.mediaTrackGroup, pick.second))
                }
                player.trackSelectionParameters = b.build()
            }
        if (back != null) d.setOnCancelListener { back() }
        d.show()
    }

    private fun reload(act: AppCompatActivity) {
        Toast.makeText(act, "Reloading channels...", Toast.LENGTH_SHORT).show()
        act.lifecycleScope.launch {
            Store.cacheAt = 0L
            Store.maybeRefreshChannels(act.applicationContext)
            Store.refreshEpg(act.applicationContext, true)
            if (act is MainActivity) act.reloadList()
            Toast.makeText(act, "Done", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * A real reconnect, not just a refresh of cached channel/guide data over the same (possibly stuck) session:
     * drops and re-does the handshake with the portal, then reloads channels and the guide over the new session.
     */
    private fun reconnectPortal(act: AppCompatActivity) {
        val api = Store.api
        if (api == null) { reload(act); return }
        Toast.makeText(act, "Reconnecting...", Toast.LENGTH_SHORT).show()
        act.lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) { api.reconnect() }
            if (err != null) {
                Toast.makeText(act, "Couldn't reconnect: " + err, Toast.LENGTH_LONG).show()
                return@launch
            }
            Store.cacheAt = 0L
            Store.maybeRefreshChannels(act.applicationContext)
            Store.refreshEpg(act.applicationContext, true)
            if (act is MainActivity) act.reloadList()
            Toast.makeText(act, "Reconnected", Toast.LENGTH_SHORT).show()
        }
    }

    private fun logout(act: AppCompatActivity) {
        Prefs.clearAll(act)
        try { File(act.filesDir, "channels.json").delete() } catch (e: Exception) { }
        Store.api = null
        Store.channels = emptyList()
        Store.genres = emptyList()
        Store.epg.clear()
        Store.past.clear()
        Store.pastLoaded.clear()
        act.startActivity(
            Intent(act, LoginActivity::class.java).putExtra("edit", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
    }
}
