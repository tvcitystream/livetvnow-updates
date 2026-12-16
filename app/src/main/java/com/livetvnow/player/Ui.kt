package com.livetvnow.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.LruCache
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

object Ui {
    // Current colors. They come from the chosen color theme (Settings > Color theme).
    var BG = Color.parseColor("#061226")
    var PANEL = Color.parseColor("#0E2247")
    var PANEL2 = Color.parseColor("#1A3D78")
    var ACCENT = Color.parseColor("#1E88FF")
    val WHITE = Color.WHITE
    var MUTED = Color.parseColor("#B8C9E6")
    var GREEN = Color.parseColor("#22E36B")
    val YELLOW = Color.parseColor("#FFD400")
    var TEXT2 = Color.parseColor("#E3ECFA")

    /** name, background, panel, panel-highlight, focus/accent, secondary text, green, description text */
    class Theme(val name: String, val bg: String, val panel: String, val panel2: String, val accent: String, val muted: String, val green: String, val text2: String, val stb: Boolean = false, val bg2: String = "", val polished: Boolean = false)

    /** Polished look (Navy and gold): outlined focus, quiet outline buttons, dark text on the gold accent. */
    var POLISHED = false
    val ON_ACCENT = Color.parseColor("#0E1626")

    /** Text color for anything sitting on the accent color: dark on light accents (gold, amber), white on dark ones. */
    fun onAccent(): Int {
        val l = (0.299 * Color.red(ACCENT) + 0.587 * Color.green(ACCENT) + 0.114 * Color.blue(ACCENT)) / 255.0
        return if (l > 0.55) ON_ACCENT else WHITE
    }

    /** STBEmu-style look: blue gradient background, glossy blue rows, silver highlight with dark text. */
    var STB = false
    var BG2 = Color.parseColor("#3A74B6")

    val themes = listOf(
        // Default (2.5.9): Classic Blue at Normal brightness.
        Theme("Classic Blue (Default)", "#0B1730", "#14274A", "#1E3A66", "#2F7BFF", "#9FB3D1", "#4ADE80", "#D6E2F5"),
        // Calm midnight navy with one gold accent (focus outline, live titles, progress).
        Theme("Navy & Gold", "#0C1424", "#131D31", "#1C2A44", "#E8B44C", "#8FA0BC", "#E8B44C", "#D9E1EE", polished = true),
        Theme("Midnight Black", "#000000", "#101317", "#262B33", "#2F7BFF", "#B4BDCA", "#3DDC84", "#E6E9EE"),
        // STBEmu / MAG portal look: near-black navy, deep royal-blue shaded rows with a crisp dark line under each,
        // white number boxes, white-silver highlight with dark text (its number box turns blue).
        Theme("STB Classic", "#030B22", "#0D2461", "#17399A", "#E9EEF5", "#C9D8F0", "#FFE38A", "#EEF4FC", true, "#0A1A45"),
        // Refined dark themes like other TV apps: a charcoal base with one accent color for the highlight.
        Theme("Graphite Grey", "#16181C", "#23262C", "#2E323A", "#ECEFF3", "#9AA1AC", "#8FD3A8", "#E6E8EB", polished = true),
        Theme("Slate Blue", "#0F1620", "#1A2330", "#263243", "#5EA2FF", "#93A4BC", "#7CB8FF", "#E3E9F2", polished = true),
        Theme("Charcoal Red", "#121212", "#1E1E1E", "#2A2A2A", "#E53935", "#A8A8A8", "#FF6B66", "#E8E8E8", polished = true),
        Theme("Charcoal Green", "#101411", "#1A201C", "#263029", "#43A047", "#A3ADA6", "#66BB6A", "#E5EAE6", polished = true),
        Theme("Purple", "#120F1A", "#1D1828", "#2A233A", "#8E6CEF", "#ABA3BF", "#A88BFF", "#ECE8F5", polished = true),
        Theme("Teal", "#0C1517", "#152226", "#1F3136", "#26A69A", "#9DB3B5", "#4DD0C4", "#E3EEEF", polished = true),
        // Three genuinely different hues (warm, icy and a lighter neutral), not more shades of the same dark navy.
        Theme("Ember", "#170E08", "#221307", "#2E1B0B", "#FF8A3D", "#C2A88D", "#5ADB8A", "#F5E8D8", polished = true),
        Theme("Arctic Ice", "#0A1416", "#122024", "#17292D", "#7FE3FF", "#9FBAC0", "#4ADE80", "#E3F6F8", polished = true),
        Theme("Dusk Slate", "#262B33", "#2C323B", "#333944", "#9FB3C8", "#8C94A0", "#7CD9A0", "#E7ECF1", polished = true)
    )

    /** Now Playing Color choices: name and color ("" = the theme's own). Used for what's-on-now titles and playing marks. */
    val nowColors = listOf(
        "Theme Default" to "", "Gold" to "#E8B44C", "White" to "#FFFFFF", "Light Blue" to "#7CC4FF",
        "Green" to "#4ADE80", "Orange" to "#FF9F40", "Red" to "#FF5C5C", "Purple" to "#B388FF",
        "Pink" to "#FF6FA8", "Teal" to "#4DD0C4"
    )
    fun nowColorIndex(c: android.content.Context): Int {
        val sp = c.getSharedPreferences("ltn", android.content.Context.MODE_PRIVATE)
        if (sp.contains("now_color")) return sp.getInt("now_color", 0).coerceIn(0, nowColors.size - 1)
        // Never picked: a fresh install starts on Teal; anyone updating from an older version stays on Theme Default.
        // Decided once and remembered (an install that has never been updated has the same install and update time).
        var d = sp.getInt("now_dflt", -1)
        if (d < 0) {
            d = try {
                val pi = c.packageManager.getPackageInfo(c.packageName, 0)
                if (pi.lastUpdateTime - pi.firstInstallTime < 5000L) nowColors.indexOfFirst { it.first == "Teal" } else 0
            } catch (e: Exception) { 0 }
            sp.edit().putInt("now_dflt", d).apply()
        }
        return d.coerceIn(0, nowColors.size - 1)
    }
    fun setNowColor(c: android.content.Context, i: Int) {
        c.getSharedPreferences("ltn", android.content.Context.MODE_PRIVATE).edit().putInt("now_color", i).apply()
        load(c)
    }

    /** The theme list before 2.5.8 (saved choices were numbers into this list). */
    private val oldThemeNames = listOf("Navy & Gold (Default)", "Sharp Blue", "Classic Blue", "Midnight Black",
        "Amber Blue (Amber Focus)", "Emerald", "Crimson", "STB Classic")

    fun themeIndex(c: android.content.Context): Int {
        val sp = c.getSharedPreferences("ltn", android.content.Context.MODE_PRIVATE)
        // One-time move to the new theme list: the old default becomes Navy and Gold (at normal brightness);
        // anyone who had picked another theme keeps it.
        if (!sp.getBoolean("themes_v2", false)) {
            val ed = sp.edit().putBoolean("themes_v2", true)
            if (sp.contains("theme") && sp.getInt("theme", 0) > 0) ed.putInt("theme", sp.getInt("theme", 0) + 1)
            else ed.putInt("theme", 0).putInt("bright", 2)
            ed.apply()
        }
        // 2.5.9: everyone moves to the new default, Classic Blue at Normal brightness (they can pick again in Settings).
        if (!sp.getBoolean("themes_v4", false)) {
            sp.edit().putBoolean("themes_v4", true).putString("theme_name", themes[0].name).putInt("bright", 2).apply()
        }
        // 2.5.8: the choice is kept by name (themes were removed and added). Emerald and Crimson are gone: their
        // users get the default.
        if (!sp.contains("theme_name")) {
            val old = oldThemeNames.getOrNull(sp.getInt("theme", 0)) ?: themes[0].name
            sp.edit().putString("theme_name", if (themes.any { it.name == old }) old else themes[0].name).apply()
        }
        val name = sp.getString("theme_name", themes[0].name) ?: themes[0].name
        return themes.indexOfFirst { it.name == name }.let { if (it < 0) 0 else it }
    }

    /** Loads the saved color theme; called at the start of every screen. */
    fun load(c: android.content.Context) {
        CrashLog.install(c)
        val t = themes[themeIndex(c)]
        BG = Color.parseColor(t.bg)
        PANEL = Color.parseColor(t.panel)
        PANEL2 = Color.parseColor(t.panel2)
        ACCENT = Color.parseColor(t.accent)
        MUTED = Color.parseColor(t.muted)
        GREEN = Color.parseColor(t.green)
        // Settings > Appearance > Now Playing Color (0 = the theme's own color).
        nowColors.getOrNull(nowColorIndex(c))?.second?.let { if (it.isNotEmpty()) GREEN = Color.parseColor(it) }
        TEXT2 = Color.parseColor(t.text2)
        STB = t.stb
        POLISHED = t.polished
        if (t.bg2.isNotEmpty()) BG2 = Color.parseColor(t.bg2)
        // Brightness: blend backgrounds and panels toward black (darker) or white (lighter). Text stays as is.
        // STB Classic keeps its deep navy: the lighter settings would wash it out (darker ones still work).
        val lvl = (brightIndex(c) - 2).let { if (t.stb && it > 0) 0 else it }
        if (lvl != 0) {
            val tgt = if (lvl < 0) Color.BLACK else Color.WHITE
            val f = (if (lvl < 0) 0.30f else 0.12f) * Math.abs(lvl)
            BG = mix(BG, tgt, f)
            BG2 = mix(BG2, tgt, f)
            PANEL = mix(PANEL, tgt, f)
            PANEL2 = mix(PANEL2, tgt, f)
        }
    }

    // STBEmu highlight: white to silver, like the selected row on a MAG portal.
    private val SILVER_TOP = Color.parseColor("#FFFFFF")
    private val SILVER_BOT = Color.parseColor("#C3CCD8")
    // Glossy blue rows: light at the top, deep blue at the bottom.
    private val ROW_TOP = Color.parseColor("#2452BD")
    private val ROW_MID = Color.parseColor("#173C9A")
    private val ROW_BOT = Color.parseColor("#0E2A78")
    private val ROW_EDGE = Color.parseColor("#3C64C4")
    // Channel and list rows: a calmer, darker blue than the buttons (2.5.9: the rows were too bright).
    private val LIST_TOP = Color.parseColor("#1B419A")
    private val LIST_MID = Color.parseColor("#143380")
    private val LIST_BOT = Color.parseColor("#0D2260")
    private val LIST_EDGE = Color.parseColor("#2A49A0")
    val DARK_TEXT = Color.parseColor("#0B2545")

    /** Screen background: STBEmu's navy with a gold light streak in the STB theme, a flat color otherwise. */
    fun bg(): android.graphics.drawable.Drawable = if (STB) StbBackground(BG, BG2) else android.graphics.drawable.ColorDrawable(BG)

    /** STBEmu-style background (like a MAG portal): navy, a little lighter in the middle and darker toward the edges. */
    class StbBackground(private val dark: Int, private val light: Int) : android.graphics.drawable.Drawable() {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private var shaderFor = android.graphics.Rect()
        override fun draw(c: android.graphics.Canvas) {
            val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
            if (p.shader == null || shaderFor != bounds) {
                // Made once per size (not every frame).
                p.shader = android.graphics.RadialGradient(w * 0.5f, h * 0.42f, maxOf(w, h) * 0.72f,
                    intArrayOf(light, dark), floatArrayOf(0f, 1f), android.graphics.Shader.TileMode.CLAMP)
                shaderFor = android.graphics.Rect(bounds)
            }
            c.drawRect(bounds, p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
    }

    /** List background: see-through in the STB theme so the gradient shows. */
    fun listBg(): Int = if (STB) Color.TRANSPARENT else BG

    /** Highlight drawn by lists; the STB theme highlights the row itself instead. */
    fun listSelector(): android.graphics.drawable.Drawable {
        if (STB) return android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        if (POLISHED) {
            // Clear "you are here": a slightly lighter panel with a gold outline.
            val g = android.graphics.drawable.GradientDrawable()
            g.setColor(PANEL2)
            g.cornerRadius = 10f
            g.setStroke(4, ACCENT)
            return g
        }
        return android.graphics.drawable.ColorDrawable(alpha(ACCENT, 0x77))
    }

    private fun grad(ctx: android.content.Context, top: Int, bot: Int, stroke: Int, r: Int): android.graphics.drawable.GradientDrawable {
        val g = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bot))
        g.cornerRadius = ctx.dp(r).toFloat()
        g.setStroke(ctx.dp(1), stroke)
        return g
    }

    /**
     * A bar like the rows on a MAG portal: deep color shaded from top to bottom, a thin light line along its top edge
     * and a crisp dark line under it. Plain shapes (no blur), so it stays light on a Fire Stick.
     */
    private fun gloss(ctx: android.content.Context, top: Int, mid: Int, bot: Int, edge: Int, r: Int): android.graphics.drawable.Drawable {
        val rad = ctx.dp(r).toFloat()
        val under = android.graphics.drawable.GradientDrawable()
        under.setColor(Color.parseColor("#020818"))
        under.cornerRadius = rad
        val light = android.graphics.drawable.GradientDrawable()
        light.setColor(edge)
        light.cornerRadius = rad
        val body = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, mid, bot))
        body.cornerRadius = rad
        val ld = android.graphics.drawable.LayerDrawable(arrayOf<android.graphics.drawable.Drawable>(under, light, body))
        val s1 = ctx.dp(1); val s2 = ctx.dp(2)
        ld.setLayerInset(1, 0, 0, 0, s2)      // light edge: shows as a 1dp line above the bar
        ld.setLayerInset(2, 0, s1, 0, s2)     // the bar; the dark line shows 2dp under it
        return ld
    }

    /** STB theme list row: glossy shaded blue bar, white-silver when highlighted. Null in other themes unless
     * Settings > Appearance > Row Borders is on, which draws a thin outline around every row (a card look),
     * filled and in the accent color when focused. */
    fun rowBg(ctx: android.content.Context): android.graphics.drawable.Drawable? {
        if (STB) {
            val s = android.graphics.drawable.StateListDrawable()
            for (st in listOf(android.R.attr.state_selected, android.R.attr.state_focused, android.R.attr.state_pressed))
                s.addState(intArrayOf(st), gloss(ctx, SILVER_TOP, Color.parseColor("#E4E9F0"), SILVER_BOT, Color.WHITE, 4))
            s.addState(intArrayOf(), gloss(ctx, LIST_TOP, LIST_MID, LIST_BOT, LIST_EDGE, 4))
            return s
        }
        if (!Prefs.rowBorder(ctx)) return null
        val s = android.graphics.drawable.StateListDrawable()
        val on = android.graphics.drawable.GradientDrawable()
        on.cornerRadius = ctx.dp(8).toFloat()
        on.setColor(alpha(ACCENT, 38))
        on.setStroke(ctx.dp(2), ACCENT)
        val off = android.graphics.drawable.GradientDrawable()
        off.cornerRadius = ctx.dp(8).toFloat()
        off.setColor(Color.TRANSPARENT)
        off.setStroke(ctx.dp(1), alpha(MUTED, 90))
        for (st in listOf(android.R.attr.state_selected, android.R.attr.state_focused, android.R.attr.state_pressed)) s.addState(intArrayOf(st), on)
        s.addState(intArrayOf(), off)
        return s
    }

    /** A faint thin line along the bottom of a row. */
    private class LineBottom(private val color: Int, private val h: Int) : android.graphics.drawable.Drawable() {
        private val paint = android.graphics.Paint().also { it.color = color }
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds
            c.drawRect(b.left.toFloat(), (b.bottom - h).toFloat(), b.right.toFloat(), b.bottom.toFloat(), paint)
        }
        override fun setAlpha(a: Int) { paint.alpha = a }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** Channel list rows when Row Borders is on: a faint line between rows and square corners; the focused row
     * is filled with a bright outline. Same on/off switch as rowBg; other themes' own look is left alone. */
    fun rowBgLine(ctx: android.content.Context): android.graphics.drawable.Drawable? {
        if (STB || !Prefs.rowBorder(ctx)) return rowBg(ctx)
        val s = android.graphics.drawable.StateListDrawable()
        val on = android.graphics.drawable.GradientDrawable()
        on.setColor(alpha(ACCENT, 38))
        on.setStroke(ctx.dp(2), ACCENT)
        for (st in listOf(android.R.attr.state_selected, android.R.attr.state_focused, android.R.attr.state_pressed)) s.addState(intArrayOf(st), on)
        s.addState(intArrayOf(), LineBottom(alpha(MUTED, 70), maxOf(1, ctx.dp(1))))
        return s
    }

    /** Same outline look as Row Borders, but always on (not tied to that toggle): used for Settings menu rows. */
    fun menuRowBg(ctx: android.content.Context): android.graphics.drawable.Drawable {
        val s = android.graphics.drawable.StateListDrawable()
        val on = android.graphics.drawable.GradientDrawable()
        on.cornerRadius = ctx.dp(8).toFloat()
        on.setColor(alpha(ACCENT, 38))
        on.setStroke(ctx.dp(2), ACCENT)
        val off = android.graphics.drawable.GradientDrawable()
        off.cornerRadius = ctx.dp(8).toFloat()
        off.setColor(Color.TRANSPARENT)
        off.setStroke(ctx.dp(1), alpha(MUTED, 90))
        for (st in listOf(android.R.attr.state_selected, android.R.attr.state_focused, android.R.attr.state_pressed)) s.addState(intArrayOf(st), on)
        s.addState(intArrayOf(), off)
        return s
    }

    /** STB theme number box: white with dark digits; blue with white digits on the highlighted row. */
    fun numBox(ctx: android.content.Context): android.graphics.drawable.Drawable {
        val s = android.graphics.drawable.StateListDrawable()
        val on = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(ROW_TOP, ROW_BOT))
        on.cornerRadius = ctx.dp(3).toFloat()
        val off = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.WHITE, Color.parseColor("#DCE2EA")))
        off.cornerRadius = ctx.dp(3).toFloat()
        for (st in listOf(android.R.attr.state_selected, android.R.attr.state_focused, android.R.attr.state_pressed)) s.addState(intArrayOf(st), on)
        s.addState(intArrayOf(), off)
        return s
    }

    /** Number color on the number box: dark normally, white on the highlighted row's blue box. */
    fun numText(): android.content.res.ColorStateList = android.content.res.ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed), intArrayOf()),
        intArrayOf(Color.WHITE, Color.WHITE, Color.WHITE, DARK_TEXT)
    )

    /** Text color that turns dark on the silver highlight (STB theme); plain color otherwise. */
    fun rowText(normal: Int): android.content.res.ColorStateList {
        if (!STB) return android.content.res.ColorStateList.valueOf(normal)
        return android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed), intArrayOf()),
            intArrayOf(DARK_TEXT, DARK_TEXT, DARK_TEXT, normal)
        )
    }

    /** Normal (unfocused) button in the STB theme: glossy shaded blue. */
    fun stbButton(ctx: android.content.Context): android.graphics.drawable.Drawable = gloss(ctx, ROW_TOP, ROW_MID, ROW_BOT, ROW_EDGE, 6)

    /** Focus look for buttons in the STB theme: glossy white-silver. */
    fun stbFocus(ctx: android.content.Context): android.graphics.drawable.Drawable =
        gloss(ctx, SILVER_TOP, Color.parseColor("#E4E9F0"), SILVER_BOT, Color.WHITE, 6)

    /** Theme color with transparency (a = 0..255). */
    fun alpha(color: Int, a: Int): Int = (color and 0x00FFFFFF) or (a shl 24)

    /** Brightness on top of any theme: darker or lighter backgrounds and panels. */
    val brightNames = listOf("Darkest", "Darker", "Normal (Default)", "Lighter", "Lightest")

    fun brightIndex(c: android.content.Context): Int =
        c.getSharedPreferences("ltn", android.content.Context.MODE_PRIVATE).getInt("bright", 2).coerceIn(0, 4)

    fun setBright(c: android.content.Context, i: Int) {
        c.getSharedPreferences("ltn", android.content.Context.MODE_PRIVATE).edit().putInt("bright", i).apply()
        load(c)
    }

    private fun mix(c: Int, target: Int, t: Float): Int {
        val r = (Color.red(c) + (Color.red(target) - Color.red(c)) * t).toInt()
        val g = (Color.green(c) + (Color.green(target) - Color.green(c)) * t).toInt()
        val b = (Color.blue(c) + (Color.blue(target) - Color.blue(c)) * t).toInt()
        return Color.rgb(r, g, b)
    }

    fun setTheme(c: android.content.Context, i: Int) {
        val t = themes[i.coerceIn(0, themes.size - 1)]
        c.getSharedPreferences("ltn", android.content.Context.MODE_PRIVATE).edit().putString("theme_name", t.name).apply()
        load(c)
    }

    fun fmtDT(sec: Long): String =
        java.text.SimpleDateFormat("EEE, MMM d  h:mm a", java.util.Locale.getDefault()).format(Date(sec * 1000))

    fun fmtTime(sec: Long): String =
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(sec * 1000))
}

fun focusBg(ctx: Context, normal: Int, radiusDp: Int = 8): StateListDrawable {
    fun shape(color: Int, stroke: Int?): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = ctx.dp(radiusDp).toFloat()
        if (stroke != null) g.setStroke(ctx.dp(3), stroke)
        return g
    }
    val s = StateListDrawable()
    if (Ui.STB) {
        s.addState(intArrayOf(android.R.attr.state_focused), Ui.stbFocus(ctx))
        s.addState(intArrayOf(android.R.attr.state_pressed), Ui.stbFocus(ctx))
    }
    if (Ui.POLISHED) {
        // Quiet until focused: lighter panel with a gold outline.
        val f = shape(Ui.PANEL2, null); f.setStroke(ctx.dp(2), Ui.ACCENT)
        s.addState(intArrayOf(android.R.attr.state_focused), f)
        s.addState(intArrayOf(android.R.attr.state_pressed), f)
    }
    s.addState(intArrayOf(android.R.attr.state_focused), shape(Ui.ACCENT, Ui.WHITE))
    s.addState(intArrayOf(android.R.attr.state_pressed), shape(Ui.ACCENT, null))
    s.addState(intArrayOf(), shape(normal, null))
    return s
}

fun btn(ctx: Context, label: String, onClick: () -> Unit): TextView {
    val t = TextView(ctx)
    t.text = label
    t.setTextColor(Ui.rowText(Ui.WHITE)) // turns dark on the silver focus in the STB theme
    t.textSize = 16f
    t.gravity = Gravity.CENTER
    t.setPadding(ctx.dp(18), ctx.dp(10), ctx.dp(18), ctx.dp(10))
    t.isFocusable = true
    t.isClickable = true
    t.background = focusBg(ctx, Ui.PANEL2)
    if (Ui.POLISHED) {
        // Outline buttons that fill gold (with dark text) when you land on them.
        val s = StateListDrawable()
        val on = GradientDrawable().apply { setColor(Ui.ACCENT); cornerRadius = ctx.dp(8).toFloat() }
        s.addState(intArrayOf(android.R.attr.state_focused), on)
        s.addState(intArrayOf(android.R.attr.state_pressed), on)
        s.addState(intArrayOf(), GradientDrawable().apply { setColor(Ui.PANEL); cornerRadius = ctx.dp(8).toFloat(); setStroke(ctx.dp(1), Ui.alpha(Ui.MUTED, 0x66)) })
        t.background = s
        t.setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed), intArrayOf()),
            intArrayOf(Ui.ON_ACCENT, Ui.ON_ACCENT, Ui.WHITE)))
    }
    if (Ui.STB) {
        val s = StateListDrawable()
        s.addState(intArrayOf(android.R.attr.state_focused), Ui.stbFocus(ctx))
        s.addState(intArrayOf(android.R.attr.state_pressed), Ui.stbFocus(ctx))
        s.addState(intArrayOf(), Ui.stbButton(ctx))
        t.background = s
    }
    t.setOnClickListener { onClick() }
    return t
}

fun field(ctx: Context, hint: String, uri: Boolean): EditText {
    val e = EditText(ctx)
    e.hint = hint
    e.setHintTextColor(Ui.MUTED)
    e.setTextColor(Ui.WHITE)
    e.textSize = 16f
    e.isSingleLine = true
    e.inputType = if (uri) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
    e.setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
    e.background = focusBg(ctx, Ui.PANEL)
    if (Ui.STB) {
        // Text fields keep a white box with dark text in the STB theme (readable on the silver focus too).
        e.setTextColor(Ui.DARK_TEXT)
        e.setHintTextColor(Color.parseColor("#5B6F8C"))
        val s = StateListDrawable()
        s.addState(intArrayOf(android.R.attr.state_focused), Ui.stbFocus(ctx))
        s.addState(intArrayOf(), android.graphics.drawable.GradientDrawable().apply { setColor(Color.parseColor("#E8EEF6")); cornerRadius = ctx.dp(8).toFloat() })
        e.background = s
    }
    return e
}

object Logos {
    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(6)
    private val main = Handler(Looper.getMainLooper())

    private val pending = HashSet<String>()
    private val failed = HashSet<String>()

    /** Biggest logo file accepted. Some portals point a "logo" at a huge picture or even a video stream. */
    private const val MAX_BYTES = 2 * 1024 * 1024

    /**
     * Downloads and shrinks one logo (runs on a background thread). Never reads more than MAX_BYTES and never
     * makes a picture wider than 4x its height: an endless or oddly shaped "logo" used to run the app out of memory
     * (Android then closes it without a crash report).
     */
    private fun fetch(url: String, h: Int): Bitmap? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.setRequestProperty("User-Agent", Stalker.UA)
        try {
            if (c.contentLengthLong > MAX_BYTES) return null
            val type = c.contentType ?: ""
            if (type.startsWith("video") || type.startsWith("audio") || type.contains("mpegurl", true)) return null
            val bytes = c.inputStream.use { inp ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) return null
                }
                out.toByteArray()
            }
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            // Pictures over ~40 megapixels are not logos.
            if (o.outWidth.toLong() * o.outHeight > 40_000_000L) return null
            var s = 1
            while (o.outHeight / (s * 2) >= h && o.outWidth / (s * 2) >= h) s *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = s
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o2) ?: return null
            val w = (raw.width.toLong() * h / maxOf(1, raw.height)).toInt().coerceIn(1, h * 4)
            val out = Bitmap.createScaledBitmap(raw, w, h, true)
            if (out !== raw) raw.recycle()
            return out
        } finally {
            c.disconnect()
        }
    }

    /**
     * For screens that draw logos themselves (TV guide): returns the logo if it's ready, otherwise starts
     * loading it in the background and calls onReady when it arrives. Never waits, so scrolling stays smooth.
     */
    fun bitmap(url: String?, h: Int, onReady: () -> Unit): Bitmap? {
        if (url.isNullOrEmpty()) return null
        val key = "$h|$url"
        cache.get(key)?.let { return it }
        synchronized(pending) {
            if (failed.contains(key) || !pending.add(key)) return null
        }
        pool.execute {
            var ok = false
            try {
                val bmp = fetch(url, h)
                if (bmp != null) { cache.put(key, bmp); ok = true }
            } catch (e: Throwable) { // includes running out of memory on a bad logo: skip it, keep the app alive
            }
            synchronized(pending) {
                pending.remove(key)
                if (!ok) failed.add(key) // broken logo address: don't keep retrying it
            }
            if (ok) main.post(onReady)
        }
        return null
    }

    fun load(iv: ImageView, url: String?, h: Int = 80) {
        val key = "$h|$url"
        iv.tag = key
        iv.setImageDrawable(null)
        if (url.isNullOrEmpty()) return
        val hit = cache.get(key)
        if (hit != null) { iv.setImageBitmap(hit); return }
        synchronized(pending) { if (failed.contains(key)) return }
        pool.execute {
            try {
                val bmp = fetch(url, h)
                if (bmp != null) {
                    cache.put(key, bmp)
                    main.post { if (iv.tag == key) iv.setImageBitmap(bmp) }
                } else synchronized(pending) { failed.add(key) }
            } catch (e: Throwable) { // includes running out of memory on a bad logo: skip it, keep the app alive
                synchronized(pending) { failed.add(key) }
            }
        }
    }
}

/**
 * Keeps the TV / Fire Stick screensaver away while something is playing.
 * Uses the window "keep screen on" flag plus a screen wake lock, because some Fire OS
 * versions start the screensaver even when only the window flag is set.
 */
object ScreenOn {
    private var wake: android.os.PowerManager.WakeLock? = null

    @Suppress("DEPRECATION")
    fun set(act: android.app.Activity, on: Boolean) {
        try {
            if (on) act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else act.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (e: Exception) {
        }
        try {
            if (on) {
                if (wake == null) {
                    val pm = act.applicationContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                    wake = pm.newWakeLock(
                        android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ON_AFTER_RELEASE,
                        "LiveTVNow:watching"
                    ).also { it.setReferenceCounted(false) }
                }
                wake?.acquire(6 * 60 * 60 * 1000L)
            } else {
                if (wake?.isHeld == true) wake?.release()
            }
        } catch (e: Exception) {
        }
    }
}

/**
 * "▲ More" / "▼ More" markers for a slide-in list, and opening it on the selected item:
 * if the item fits on the first screen the list starts at the top (so items above it show),
 * otherwise it scrolls to the item and "▲ More" shows there is more above.
 */
object ListHints {
    fun marker(ctx: android.content.Context, up: Boolean): android.widget.TextView {
        val t = android.widget.TextView(ctx)
        t.text = if (up) "▲  More" else "▼  More"
        t.setTextColor(Ui.MUTED)
        t.textSize = 13f
        t.gravity = android.view.Gravity.CENTER
        t.setPadding(0, ctx.dp(2), 0, ctx.dp(2))
        t.visibility = android.view.View.INVISIBLE
        return t
    }

    fun update(lv: android.widget.ListView, up: android.view.View, down: android.view.View) {
        val n = lv.adapter?.count ?: 0
        val first = lv.firstVisiblePosition
        val last = lv.lastVisiblePosition
        val topCut = first > 0 || (lv.childCount > 0 && lv.getChildAt(0).top < lv.paddingTop)
        val bottomCut = last < n - 1 || (lv.childCount > 0 && lv.getChildAt(lv.childCount - 1).bottom > lv.height - lv.paddingBottom)
        up.visibility = if (n > 0 && topCut) android.view.View.VISIBLE else android.view.View.INVISIBLE
        down.visibility = if (n > 0 && bottomCut) android.view.View.VISIBLE else android.view.View.INVISIBLE
    }

    /** Keeps the markers right while the list scrolls. */
    fun bind(lv: android.widget.ListView, up: android.view.View, down: android.view.View) {
        lv.setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: android.widget.AbsListView?, s: Int) {}
            override fun onScroll(v: android.widget.AbsListView?, f: Int, c: Int, t: Int) { update(lv, up, down) }
        })
    }

    /** Opens the list with [index] selected, starting at the top when it fits on the first screen. */
    fun openAt(lv: android.widget.ListView, index: Int, up: android.view.View, down: android.view.View) {
        lv.setSelection(0)
        lv.post {
            val rowH = lv.getChildAt(0)?.height ?: 0
            val fits = rowH > 0 && (index + 1) * rowH <= lv.height - lv.paddingTop - lv.paddingBottom
            if (fits) lv.setSelectionFromTop(index, lv.paddingTop + index * rowH)
            else lv.setSelectionFromTop(index, lv.height / 3)
            lv.post { update(lv, up, down) }
        }
    }
}

/** Touch screens: swipe right to open the category panel, swipe left to close it. Remotes are not affected. */
class PanelSwipe(ctx: android.content.Context, private val onRight: () -> Unit, private val onLeft: () -> Unit) {
    private val d = ctx.resources.displayMetrics.density
    private var x0 = 0f
    private var y0 = 0f
    private var armed = false
    fun feed(ev: android.view.MotionEvent) {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                x0 = ev.x; y0 = ev.y
                // Leave the screen's left edge to Android's own back gesture.
                armed = ev.x > 28 * d
            }
            android.view.MotionEvent.ACTION_UP -> {
                if (!armed) return
                armed = false
                val dx = ev.x - x0
                val dy = Math.abs(ev.y - y0)
                if (Math.abs(dx) < 80 * d || dy > Math.abs(dx) * 0.6f) return
                if (dx > 0) onRight() else onLeft()
            }
            android.view.MotionEvent.ACTION_CANCEL -> armed = false
        }
    }
}
