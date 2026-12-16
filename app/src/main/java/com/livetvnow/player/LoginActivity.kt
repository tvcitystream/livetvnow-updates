package com.livetvnow.player

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {
    /** Applies the customer's custom remote buttons (Settings > Remote buttons). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = super.dispatchKeyEvent(KeyMap.translate(this, event))

    private lateinit var pname: EditText
    private lateinit var portal: EditText
    private lateinit var mac: EditText
    private lateinit var serial: EditText
    private lateinit var devId: EditText
    private lateinit var status: TextView
    private lateinit var connect: TextView
    private var busy = false
    private lateinit var form: View
    private var splashStatus: TextView? = null
    private lateinit var switchBtn: TextView
    /** Activation screen (what a new install shows): one code box and Activate. */
    private lateinit var actForm: View
    private lateinit var codeBox: EditText
    private lateinit var actStatus: TextView
    private lateinit var actSwitch: TextView
    /** The manual sign-in form is on screen because of the secret sequence (Back returns to the activation screen). */
    private var manualFromSecret = false
    /** The code ID of the activation being connected (saved with the profile for the subscription check). */
    private var pendingActId = ""

    /** Settings-style profile list on the sign-in screen: pick another saved portal and load it. */
    private fun pickProfile() {
        if (busy) return
        val profs = Profiles.list(this)
        if (profs.isEmpty()) return
        val cur = Profiles.current(this)
        TvDialog(this)
            .setTitle("Switch Profile")
            .setItems(profs.map { (if (it.id == cur?.id) "\u25B6  " else "      ") + it.label() }.toTypedArray()) { _, w ->
                val p = profs[w]
                Profiles.setCurrent(this, p)
                Prefs.save(this, p.portal, p.mac, p.serial, p.devId)
                // This is now an ordinary start of a saved profile, not "add" or "edit".
                intent.removeExtra("new")
                intent.removeExtra("edit")
                pname.setText(p.name); portal.setText(p.portal); mac.setText(p.mac); serial.setText(p.serial); devId.setText(p.devId)
                status.text = ""
                autoStart(false)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        // Menu button on the sign-in form opens the profile list, as STBEmu's settings do.
        if (keyCode == android.view.KeyEvent.KEYCODE_MENU && !busy && splashStatus == null && Profiles.list(this).size > 1) {
            pickProfile(); return true
        }
        // Back on the hidden sign-in form (opened with the secret sequence): back to the activation screen.
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && manualFromSecret && !busy && splashStatus == null) {
            showActivation(); return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** Shows text on the loading screen if it is up, otherwise on the login form. */
    private fun setStatus(s: String) {
        splashStatus?.text = s
        status.text = s
        if (::actStatus.isInitialized) actStatus.text = s
    }

    /** Logo screen shown while a saved portal loads, instead of the portal form. */
    private fun splash(): View {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER
        box.background = Ui.bg()
        val logo = ImageView(this)
        logo.setImageResource(R.mipmap.ic_launcher)
        box.addView(logo, LinearLayout.LayoutParams(dp(128), dp(128)))
        val t = TextView(this)
        t.text = "LiveTVNow"
        t.setTextColor(Ui.WHITE)
        t.textSize = 36f
        t.setTypeface(null, android.graphics.Typeface.BOLD)
        t.gravity = Gravity.CENTER
        t.setPadding(0, dp(14), 0, 0)
        box.addView(t)
        val by = TextView(this)
        by.text = "by Andrellicom"
        by.setTextColor(Ui.MUTED)
        by.textSize = 16f
        by.gravity = Gravity.CENTER
        box.addView(by)
        val pb = android.widget.ProgressBar(this)
        pb.indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.GREEN)
        box.addView(pb, LinearLayout.LayoutParams(dp(40), dp(40)).also { it.topMargin = dp(28) })
        val st = TextView(this)
        st.setTextColor(Ui.MUTED)
        st.textSize = 14f
        st.gravity = Gravity.CENTER
        st.setPadding(0, dp(10), 0, 0)
        st.text = "Loading channels..."
        box.addView(st)
        splashStatus = st
        return box
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A screen closed on the way here (e.g. switching profile from Settings while a channel played) may have left
        // its player waiting to be picked up. Nothing picks it up from here, so stop it: otherwise the old portal's
        // sound keeps playing behind this screen.
        Store.handoff?.let { h -> Store.handoff = null; try { h.first.release() } catch (e: Exception) { } }
        // Copy protection: a modified copy (signed with another key) stops here.
        if (!Genuine.ok(this) || Genuine.tampered(this)) {
            val t = TextView(this)
            t.text = "This copy of LiveTVNow Player isn't genuine.\n\nPlease install the app from your provider."
            t.setTextColor(Ui.WHITE)
            t.textSize = 22f
            t.gravity = Gravity.CENTER
            t.setPadding(dp(40), dp(40), dp(40), dp(40))
            t.background = Ui.bg()
            setContentView(t)
            return
        }
        Stalker.model = Prefs.stbModel(this)
        Ui.load(this)

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(24), dp(24), dp(24), dp(24))

        val logo = ImageView(this)
        logo.setImageResource(R.mipmap.ic_launcher)
        col.addView(logo, LinearLayout.LayoutParams(dp(72), dp(72)))

        val title = TextView(this)
        title.text = "LiveTVNow Player"
        title.setTextColor(Ui.WHITE)
        title.textSize = 24f
        title.gravity = Gravity.CENTER
        title.setPadding(0, dp(8), 0, dp(16))
        col.addView(title)

        portal = field(this, "Portal URL   (http://...)", true)
        mac = field(this, "MAC Address   (00:1A:79:XX:XX:XX)", false)
        val lp = LinearLayout.LayoutParams(dp(460), LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = dp(10)
        // Profile name first: shown in "Who's Watching?" and Settings > Profiles.
        pname = field(this, "Profile Name", false)
        pname.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        col.addView(pname, lp)
        col.addView(portal, lp)
        col.addView(mac, lp)
        mac.addTextChangedListener(object : android.text.TextWatcher {
            private var busy = false
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                if (busy || e == null) return
                busy = true
                val hex = e.toString().uppercase().filter { it in "0123456789ABCDEF" }.take(12)
                val out = hex.chunked(2).joinToString(":")
                if (out != e.toString()) e.replace(0, e.length, out)
                busy = false
            }
        })
        serial = field(this, "Serial Number   (Optional)", false)
        devId = field(this, "Device ID   (Optional)", false)
        col.addView(serial, lp)
        // No Device ID box: new sign-ins send it empty, as STBEmu does. A profile that already has one keeps sending it,
        // and the "standard Device ID" retry below still fills it in if a portal asks for one.

        val presets = LinearLayout(this)
        presets.orientation = LinearLayout.HORIZONTAL
        presets.gravity = Gravity.CENTER
        val pl = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        pl.marginEnd = dp(8)
        presets.addView(btn(this, "FIERCE") { portal.setText("http://live.max4k.cc") }, pl)
        presets.addView(btn(this, "TIPTOP") { portal.setText("http://tv.initv.cc") }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(presets, lp)

        connect = btn(this, "Connect") { doConnect() }
        // Connect looks different from the FIERCE / TIPTOP buttons: green, and when selected a brighter
        // green with a thick white border.
        run {
            val r = dp(10).toFloat()
            val on = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#22B35A")); cornerRadius = r; setStroke(dp(3), android.graphics.Color.WHITE)
            }
            val off = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#17833F")); cornerRadius = r
            }
            val sl = android.graphics.drawable.StateListDrawable()
            sl.addState(intArrayOf(android.R.attr.state_focused), on)
            sl.addState(intArrayOf(android.R.attr.state_pressed), on)
            sl.addState(intArrayOf(), off)
            connect.background = sl
            connect.setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        connect.textSize = 18f
        // White "Connect" text in every state and theme.
        connect.setTextColor(android.graphics.Color.WHITE)
        connect.setTypeface(null, android.graphics.Typeface.BOLD)
        // Never stuck here: when a portal refuses (expired, blocked), any other saved profile can still be opened.
        // Switch Profile sits beside Connect (not below it, where it was off the bottom of the screen and easy to miss).
        switchBtn = btn(this, "Switch Profile") { pickProfile() }
        switchBtn.visibility = if (Profiles.list(this).size > 1) View.VISIBLE else View.GONE
        val actRow = LinearLayout(this)
        actRow.orientation = LinearLayout.HORIZONTAL
        actRow.addView(connect, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actRow.addView(switchBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).also { it.marginStart = dp(10) })
        col.addView(actRow, lp)

        status = TextView(this)
        status.setTextColor(Ui.MUTED)
        status.textSize = 14f
        status.gravity = Gravity.CENTER
        status.setPadding(0, dp(8), 0, 0)
        col.addView(status, LinearLayout.LayoutParams(dp(460), LinearLayout.LayoutParams.WRAP_CONTENT))
        col.addView(copyrightLine(), LinearLayout.LayoutParams(dp(460), LinearLayout.LayoutParams.WRAP_CONTENT))

        val sv = ScrollView(this)
        sv.background = Ui.bg()
        sv.isFillViewport = true
        sv.addView(col, android.widget.FrameLayout.LayoutParams(-1, -2))
        // center the column vertically
        col.gravity = Gravity.CENTER
        form = sv
        actForm = activationScreen()

        portal.setText(Prefs.portal(this))
        mac.setText(Prefs.mac(this))
        serial.setText(Prefs.serial(this))
        devId.setText(Prefs.devId(this))
        val isNew = intent.getBooleanExtra("new", false)
        if (isNew) {
            // Add User on This Portal: the portal is already filled in, only the new MAC (and a name) to enter.
            portal.setText(intent.getStringExtra("portal") ?: "")
            mac.setText(""); serial.setText(""); devId.setText("")
        }
        else pname.setText(Profiles.current(this)?.name ?: "")
        val edit = intent.getBooleanExtra("edit", false)
        val profs = Profiles.list(this)
        // After a crash, the report shows here first (the main screen may be what crashed, so Settings can't be reached).
        val crash = if (edit) null else CrashLog.unseen(this)
        if (crash != null) {
            TvDialog(this)
                .setTitle("LiveTVNow Closed Unexpectedly")
                .setMessage("Please take a photo of this screen for support.\n\n" + crash.take(2500))
                .setCancelable(false)
                .setPositiveButton("Continue") { _, _ -> startFlow(edit, profs) }
                .show()
        } else startFlow(edit, profs)
    }

    /** Who's Watching (if set) and then the profile in use. */
    private fun startFlow(edit: Boolean, profs: List<Profiles.P>) {
        if (!edit && Prefs.askProfile(this) && profs.size > 1 && !intent.getBooleanExtra("picked", false) &&
            (intent.getStringExtra("remind_ch") ?: "").isEmpty()) {
            // Settings > Profiles > "At start: ask who's watching": pick a profile before loading.
            setContentView(splash())
            val cur = Profiles.current(this)
            var chosen = false
            TvDialog(this)
                .setTitle("Who's Watching?")
                .setItems(profs.map { (if (it.id == cur?.id) "\u25B6  " else "      ") + it.label() }.toTypedArray()) { _, w ->
                    chosen = true
                    val p = profs[w]
                    fun go() {
                        Profiles.setCurrent(this, p)
                        Prefs.save(this, p.portal, p.mac, p.serial, p.devId)
                        portal.setText(p.portal); mac.setText(p.mac); serial.setText(p.serial); devId.setText(p.devId)
                        autoStart(false)
                    }
                    // Same lock as Settings > Profiles: picking a locked profile here asks for the password too.
                    // Cancelling the password still has to go somewhere: proceed with whichever profile was already active.
                    if (p.locked) Parental.ask(this, false, onCancel = { autoStart(false) }) { go() } else go()
                }
                .setOnDismissListener { if (!chosen) { chosen = true; autoStart(false) } }
                .show()
        } else autoStart(edit)
    }

    /** Opens the profile in use: from the saved channel list if possible, otherwise by connecting. */
    private fun autoStart(edit: Boolean) {
        if (!edit && portal.text.isNotBlank() && mac.text.isNotBlank()) {
            setContentView(splash())
            val p0 = portal.text.toString().trim()
            val m0 = normalizeMac(mac.text.toString())
            var fast = false
            try {
                if (Cache.load(this, p0, m0)) {
                    Store.api = Stalker(p0, m0, serial.text.toString().trim(), devId.text.toString().trim(), Prefs.loadPath(this, p0, m0))
                    Cache.loadEpg(this)
                    startActivity(
                        Intent(this, MainActivity::class.java).putExtra("autostart", true)
                            .putExtra("remind_ch", intent.getStringExtra("remind_ch") ?: "")
                    )
                    finish()
                    fast = true
                }
            } catch (e: Exception) {
            }
            if (!fast) {
                val cur = Profiles.current(this)
                if (cur != null && cur.act && !intent.getBooleanExtra("new", false))
                    connectWith(cur.portal, normalizeMac(cur.mac), cur.serial, cur.devId, cur.name, activated = true)
                else doConnect()
            }
        } else if (edit && !intent.getBooleanExtra("new", false)) {
            // Settings > Profiles > Edit Connection (profiles signed in by hand only): the sign-in form itself.
            manualFromSecret = false
            setContentView(form)
            connect.requestFocus()
        } else showActivation()
    }

    /** The activation screen: logo, one box for the 8-character code, Activate. */
    private fun activationScreen(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER
        col.setPadding(dp(24), dp(24), dp(24), dp(24))
        val logo = ImageView(this)
        logo.setImageResource(R.mipmap.ic_launcher)
        col.addView(logo, LinearLayout.LayoutParams(dp(96), dp(96)))
        val title = TextView(this)
        title.text = "LiveTVNow Player"
        title.setTextColor(Ui.WHITE)
        title.textSize = 26f
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        title.gravity = Gravity.CENTER
        title.setPadding(0, dp(10), 0, dp(6))
        col.addView(title)
        val sub = TextView(this)
        sub.text = "Enter Your Activation Code"
        sub.setTextColor(Ui.MUTED)
        sub.textSize = 16f
        sub.gravity = Gravity.CENTER
        sub.setPadding(0, 0, 0, dp(14))
        col.addView(sub)
        val w = dp(420)
        codeBox = field(this, "XXXX-XXXX", false)
        codeBox.textSize = 26f
        codeBox.gravity = Gravity.CENTER
        codeBox.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        codeBox.filters = arrayOf(android.text.InputFilter.LengthFilter(9), android.text.InputFilter.AllCaps())
        codeBox.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        codeBox.setOnEditorActionListener { _, a, _ ->
            if (a == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { activateTyped(); true } else false
        }
        col.addView(codeBox, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(12) })

        // Activate. Secret for the provider: tap OK 5 times quickly, then hold OK = the sign-in form (portal, MAC...).
        // A single tap activates after a short pause, so quick taps can be counted first.
        var taps = 0
        var lastTap = 0L
        val doActivate = Runnable { taps = 0; activateTyped() }
        lateinit var actBtn: TextView
        actBtn = btn(this, "Activate") {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastTap > 800) taps = 0
            taps++
            lastTap = now
            actBtn.removeCallbacks(doActivate)
            // After 5 taps wait longer, so the hold that follows can land first.
            actBtn.postDelayed(doActivate, if (taps >= 5) 2500L else 650L)
        }
        actBtn.setOnLongClickListener {
            val now = android.os.SystemClock.uptimeMillis()
            if (taps >= 5 && now - lastTap < 2500) {
                actBtn.removeCallbacks(doActivate)
                taps = 0
                showManual()
                true
            } else false // an ordinary hold acts like a tap
        }
        actBtn.textSize = 18f
        actBtn.setTypeface(null, android.graphics.Typeface.BOLD)
        actBtn.setPadding(dp(18), dp(14), dp(18), dp(14))
        col.addView(actBtn, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT))
        // Never stuck: another saved profile can still be opened from here.
        actSwitch = btn(this, "Switch Profile") { pickProfile() }
        actSwitch.visibility = if (Profiles.list(this).size > 1) View.VISIBLE else View.GONE
        col.addView(actSwitch, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(10) })
        actStatus = TextView(this)
        actStatus.setTextColor(Ui.MUTED)
        actStatus.textSize = 14f
        actStatus.gravity = Gravity.CENTER
        actStatus.setPadding(0, dp(12), 0, 0)
        col.addView(actStatus, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT))
        col.addView(copyrightLine(), LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT))
        val sv = ScrollView(this)
        sv.background = Ui.bg()
        sv.isFillViewport = true
        sv.addView(col, android.widget.FrameLayout.LayoutParams(-1, -2))
        return sv
    }

    /** © line and a one-line notice shown under the sign-in forms: personal use only, not for copying or resale. */
    private fun copyrightLine(): TextView {
        val t = TextView(this)
        t.text = "© " + java.text.SimpleDateFormat("yyyy", java.util.Locale.US).format(java.util.Date()) +
            " Andrellicom. All rights reserved.\nLicensed for personal use only — not for copying or resale."
        t.setTextColor(Ui.MUTED)
        t.textSize = 11f
        t.gravity = Gravity.CENTER
        t.setPadding(0, dp(18), 0, 0)
        return t
    }

    private fun showActivation() {
        manualFromSecret = false
        splashStatus = null
        // Signed out by the server (code turned off / moved to another box): say why.
        intent.getStringExtra("msg")?.let { m -> actStatus.text = m; intent.removeExtra("msg") }
        actSwitch.visibility = if (Profiles.list(this).size > 1) View.VISIBLE else View.GONE
        setContentView(actForm)
        codeBox.requestFocus()
    }

    /** The hidden sign-in form (secret sequence on Activate). */
    private fun showManual() {
        manualFromSecret = true
        status.text = ""
        setContentView(form)
        connect.requestFocus()
    }

    private fun activateTyped() {
        if (busy) return
        val code = Activation.clean(codeBox.text.toString())
        if (code == null) {
            actStatus.text = "Codes are 8 letters and numbers (no 0, 1, O, I or L)."
            return
        }
        activate(code)
    }

    private fun normalizeMac(raw: String): String {
        val s = raw.trim().uppercase()
        val hex = s.replace(":", "").replace("-", "")
        return if (hex.length == 12 && hex.all { it in "0123456789ABCDEF" })
            hex.chunked(2).joinToString(":") else s
    }

    private fun activate(code: String) {
        setStatus("Checking code " + Activation.pretty(code) + "...")
        lifecycleScope.launch {
            val res: Any = withContext(Dispatchers.IO) {
                try { Activation.lookup(this@LoginActivity, code) }
                catch (e: Activation.NotFound) { "notfound" }
                catch (e: Activation.Refused) { e.why }
                catch (e: Exception) { "net" }
            }
            when (res) {
                is Activation.Details -> {
                    // Straight in with the code's details; they are never put in the sign-in form or shown.
                    setStatus("Code accepted. Connecting...")
                    pendingActId = res.id
                    Prefs.setTipsPending(this@LoginActivity, true)
                    val go = { nm: String -> connectWith(res.portal.trim(), normalizeMac(res.mac), res.serial.trim(), "", nm.ifBlank { "Home" }, activated = true) }
                    if (res.name.isBlank()) askProfileName(go) else go(res.name)
                }
                "notfound" -> setStatus("That code wasn't found. Check it and try again.")
                "limit" -> setStatus("This code is already in use on another box. Contact your provider to move it to this box.")
                "off" -> setStatus("This code has been turned off. Contact your provider.")
                "busy" -> setStatus("Too many tries right now. Wait a minute and try again.")
                else -> setStatus("Couldn't check the code. Check the internet connection and try again.")
            }
        }
    }

    /** The code has no name on it: ask the customer what to call this profile. Skip (or Back) uses "Home". */
    private fun askProfileName(go: (String) -> Unit) {
        val e = EditText(this)
        e.setSingleLine(true)
        e.hint = "Name"
        e.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        var sent = false
        val send = { v: String -> if (!sent) { sent = true; go(v.trim()) } }
        TvDialog(this).setTitle("Name This Profile").setView(e)
            .setPositiveButton("Save") { _, _ -> send(e.text.toString()) }
            .setNegativeButton("Skip") { _, _ -> send("") }
            .setOnCancelListener { send("") }
            .show()
    }

    private fun doConnect() {
        if (busy) return
        val p = portal.text.toString().trim()
        val m = normalizeMac(mac.text.toString())
        val did = devId.text.toString().trim()
        // Required when you press Connect (an automatic start for an old profile without a name still goes ahead).
        if (splashStatus == null && pname.text.toString().isBlank()) {
            setStatus("Enter a profile name.")
            pname.requestFocus()
            return
        }
        if (p.isEmpty() || m.isEmpty()) {
            setStatus("Enter the portal URL and MAC address.")
            return
        }
        mac.setText(m)
        connectWith(p, m, serial.text.toString().trim(), did, pname.text.toString().trim(), activated = false)
    }

    /** A sign-in by hand makes a new profile when adding one, or when the profile in use was activated with a code
     *  (it is never overwritten by hand-typed details). */
    private fun manualIsNew(): Boolean = intent.getBooleanExtra("new", false) || Profiles.currentActivated(this)

    /** An activated profile's errors never show its portal address or MAC. */
    private fun hideDetails(err: String, p: String, m: String): String {
        if (err.startsWith("Tried:")) return "Couldn't connect to the service. Check the internet connection and try again. If it keeps happening, contact your provider."
        val host = p.removePrefix("http://").removePrefix("https://").trimEnd('/')
        var s = err.replace(Regex("https?://\\S+"), "the service")
        for (x in listOf(p, host, m)) if (x.isNotBlank()) s = s.replace(x, "", ignoreCase = true)
        return s
    }

    /**
     * Connects and saves the profile. [activated] = details from an activation code: saved as an activated profile,
     * and on an error the activation screen shows again (never the form with the details).
     */
    private fun connectWith(p: String, m: String, sn0: String, did: String, name: String, activated: Boolean) {
        if (busy) return
        var sn = sn0
        // New profile (or a different MAC) with no serial typed: give it a MAG-style serial (6 digits + N + 6 digits) and save it.
        // Existing profiles keep the serial they already use, so portals that remember it still accept them.
        if (sn.isEmpty()) {
            if (activated) {
                sn = Profiles.list(this).firstOrNull { it.act && it.portal.trim().equals(p, true) && normalizeMac(it.mac) == m }?.serial ?: ""
                if (sn.isEmpty()) sn = Stalker.magSerial(m)
            } else {
                val cur = Profiles.current(this)
                val isNewProfile = manualIsNew() || cur == null || normalizeMac(cur.mac) != m
                if (isNewProfile) { sn = Stalker.magSerial(m); serial.setText(sn) } // e.g. 482915N307461
            }
        }
        // Show the logo loading screen instead of the login form while connecting.
        if (splashStatus == null) setContentView(splash())
        busy = true
        connect.visibility = View.INVISIBLE
        setStatus("Connecting...")
        lifecycleScope.launch {
            var usedDid = did
            val err: String? = withContext(Dispatchers.IO) {
                fun attempt(d: String): String? = try {
                    val api = Stalker(p, m, sn, d, Prefs.loadPathAny(this@LoginActivity, p, m))
                    val e = api.connect()
                    if (e != null) e
                    else {
                        Prefs.setLoadPath(this@LoginActivity, p, m, api.workingLoad)
                        runOnUiThread { setStatus("Loading channels...") }
                        val g = api.genres()
                        val ch = api.channels()
                        if (ch.isEmpty()) "Connected, but the portal returned no channels. Check that this MAC is active."
                        else {
                            Store.api = api
                            Store.genres = g
                            Store.channels = ch
                            Store.epg.clear()
                            Store.epgAt = 0L
                            null
                        }
                    }
                } catch (e: Exception) {
                    e.message ?: "Connection failed"
                }
                val first = attempt(did)
                // The portal remembers the Device ID this MAC first signed in with. Older versions of this app sent one
                // made from the MAC (the STBEmu way); after a reinstall it is no longer saved. Try that one once.
                if (first != null && did.isEmpty() && first.contains("device_id", ignoreCase = true)) {
                    val auto = Stalker.autoDeviceId(m)
                    runOnUiThread { setStatus("Trying this MAC's standard Device ID...") }
                    val second = attempt(auto)
                    if (second == null) { usedDid = auto; null } else first
                } else first
            }
            busy = false
            connect.visibility = View.VISIBLE
            if (err != null && activated) {
                // Activated profile: back to the activation screen; the message never shows the portal or MAC.
                showActivation()
                actStatus.text = hideDetails(err, p, m)
            } else if (err != null) {
                // Loading failed: show the portal form so the details can be checked.
                if (splashStatus != null) { splashStatus = null; setContentView(form) }
                status.text = err
                switchBtn.visibility = if (Profiles.list(this@LoginActivity).size > 1) View.VISIBLE else View.GONE
                connect.requestFocus()
            } else {
                // Keep the Device ID that worked, so the next start sends the same one.
                if (!activated && usedDid != did) devId.setText(usedDid)
                Prefs.save(this@LoginActivity, p, m, sn, usedDid)
                Store.api?.let { Prefs.setCensored(this@LoginActivity, it.censoredIds); Prefs.setPortalPin(this@LoginActivity, it.parentPassword) }
                if (activated) {
                    // A code just typed in (first activation, a reinstall, or a new box): pendingActId is only
                    // set right after that, never on a routine start, so this only pulls back a sync then.
                    val freshActId = pendingActId
                    Profiles.saveActivated(this@LoginActivity, p, m, sn, usedDid, name, pendingActId)
                    pendingActId = ""
                    if (freshActId.isNotEmpty()) {
                        Profiles.current(this@LoginActivity)?.let { cur ->
                            withContext(Dispatchers.IO) { Sync.pullAndApply(this@LoginActivity, cur) }
                        }
                    }
                }
                else Profiles.saveConnection(this@LoginActivity, p, m, sn, usedDid, manualIsNew(), name)
                Cache.save(this@LoginActivity)
                try { java.io.File(filesDir, "epg.json").delete() } catch (e: Exception) { }
                startActivity(
                    Intent(this@LoginActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
                finish()
            }
        }
    }
}
