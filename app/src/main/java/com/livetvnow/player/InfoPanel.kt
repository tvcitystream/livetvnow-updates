package com.livetvnow.player

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Program / movie info card in the app's own navy theme (replaces the plain system popup). */
object InfoPanel {
    class Action(val label: String, val run: () -> Unit)

    /** ScrollView that never grows taller than maxH, so the buttons always stay on screen. */
    private class MaxScroll(ctx: Context, private val maxH: Int) : ScrollView(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
        }
    }

    /**
     * ch = channel or movie. playing = the program being watched (a catch-up program, or null for live).
     * actions = extra buttons (favorite, catch-up, restart...). A Close button is always added.
     */
    fun show(act: AppCompatActivity, ch: Channel, playing: Program?, isFav: Boolean, actions: List<Action>) {
        val d = Dialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dm = act.resources.displayMetrics

        val card = LinearLayout(act)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(act.dp(22), act.dp(18), act.dp(22), act.dp(16))
        card.background = GradientDrawable().apply {
            setColor(Ui.PANEL)
            cornerRadius = act.dp(18).toFloat()
            setStroke(act.dp(2), Ui.PANEL2)
        }

        // ---- header: logo / poster + name + badges ----
        val head = LinearLayout(act)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val logo = ImageView(act)
        if (ch.vod) {
            logo.scaleType = ImageView.ScaleType.CENTER_CROP
            head.addView(logo, LinearLayout.LayoutParams(act.dp(90), act.dp(135)).also { it.marginEnd = act.dp(16) })
            Logos.load(logo, Store.api?.posterUrl(ch.logo), 300)
        } else {
            logo.scaleType = ImageView.ScaleType.FIT_CENTER
            logo.background = GradientDrawable().apply { setColor(Ui.PANEL2); cornerRadius = act.dp(10).toFloat() }
            logo.setPadding(act.dp(6), act.dp(6), act.dp(6), act.dp(6))
            head.addView(logo, LinearLayout.LayoutParams(act.dp(110), act.dp(66)).also { it.marginEnd = act.dp(16) })
            Logos.load(logo, Store.api?.logoUrl(ch.logo), 140)
        }
        val hcol = LinearLayout(act)
        hcol.orientation = LinearLayout.VERTICAL
        val name = TextView(act)
        name.text = withStar((if (ch.vod || ch.number <= 0) "" else Num.of(act, ch).toString() + "   ") + Num.name(act, ch), isFav)
        name.setTextColor(Ui.WHITE)
        name.textSize = 22f
        name.setTypeface(null, Typeface.BOLD)
        name.maxLines = 2
        hcol.addView(name)
        val badges = LinearLayout(act)
        badges.orientation = LinearLayout.HORIZONTAL
        badges.setPadding(0, act.dp(6), 0, 0)
        if (playing != null) badges.addView(badge(act, "CATCH-UP", Ui.ACCENT))
        else if (!ch.vod) badges.addView(badge(act, "LIVE", Color.parseColor("#DC2626")))
        if (!ch.vod && ch.archiveDays > 0) badges.addView(badge(act, "↺  " + ch.archiveDays + " days catch-up", Ui.PANEL2))
        if (isFav) badges.addView(badge(act, "★  Favorite", Ui.PANEL2, Ui.YELLOW))
        if (badges.childCount > 0) hcol.addView(badges)
        head.addView(hcol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(ClockView(act))
        card.addView(head)

        card.addView(divider(act))

        // ---- body ----
        val body = LinearLayout(act)
        body.orientation = LinearLayout.VERTICAL
        if (ch.vod) {
            body.addView(desc(act, ch.info.ifBlank { "No description available." }, 0))
        } else if (playing != null) {
            program(act, body, "WATCHING", playing, true)
        } else {
            val (n, x) = Store.nowNext(ch)
            if (n != null) program(act, body, "NOW", n, true)
            else body.addView(desc(act, "No program information for this channel.", 0))
            if (x != null) {
                body.addView(View(act), LinearLayout.LayoutParams(1, act.dp(14)))
                program(act, body, "NEXT", x, false)
            }
        }
        val scroll = MaxScroll(act, (dm.heightPixels * 0.5f).toInt())
        scroll.isFocusable = true
        scroll.isVerticalScrollBarEnabled = true
        scroll.addView(body)
        card.addView(scroll)

        // ---- buttons ----
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, act.dp(14), 0, 0)
        val all = actions + Action("Close") { }
        var first: View? = null
        for (a in all) {
            val b = btn(act, a.label) { d.dismiss(); a.run() }
            b.background = focusBg(act, Ui.PANEL2, 22)
            // These buttons get an outline (not a gold fill) when focused, so the text stays white.
            // (STB theme still turns it dark on its gold highlight.)
            b.setTextColor(Ui.rowText(Ui.WHITE))
            b.setPadding(act.dp(18), act.dp(10), act.dp(18), act.dp(10))
            if (a.label.startsWith("★")) b.text = withStar(a.label.removePrefix("★").trim(), true)
            row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = act.dp(10) })
            if (first == null) first = b
        }
        val hs = android.widget.HorizontalScrollView(act)
        hs.isHorizontalScrollBarEnabled = false
        hs.addView(row)
        card.addView(hs)

        d.setContentView(card)
        d.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val width = minOf((dm.widthPixels * 0.82f).toInt(), act.dp(900))
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            w.setDimAmount(0.6f)
        }
        d.show()
        first?.requestFocus()
    }

    private fun program(act: AppCompatActivity, body: LinearLayout, label: String, p: Program, main: Boolean) {
        val lab = TextView(act)
        lab.text = label
        lab.setTextColor(if (main) Ui.GREEN else Ui.MUTED)
        lab.textSize = 13f
        lab.setTypeface(null, Typeface.BOLD)
        lab.letterSpacing = 0.12f
        body.addView(lab)
        val t = TextView(act)
        t.text = p.title
        t.setTextColor(Ui.WHITE)
        t.textSize = if (main) 20f else 17f
        t.setTypeface(null, if (main) Typeface.BOLD else Typeface.NORMAL)
        body.addView(t)
        val now = System.currentTimeMillis() / 1000
        val len = maxOf(1L, p.stop - p.start)
        var time = Ui.fmtDT(p.start) + "  -  " + Ui.fmtTime(p.stop) + "     " + (len / 60) + " min"
        if (p.start <= now && p.stop > now) time += "     " + ((p.stop - now) / 60) + " min left"
        val tm = TextView(act)
        tm.text = time
        tm.setTextColor(Ui.MUTED)
        tm.textSize = 14f
        tm.setPadding(0, act.dp(2), 0, act.dp(6))
        body.addView(tm)
        if (main && p.start <= now && p.stop > now) {
            val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 100
            bar.progress = (((now - p.start) * 100) / len).toInt()
            bar.progressTintList = ColorStateList.valueOf(Ui.GREEN)
            bar.progressBackgroundTintList = ColorStateList.valueOf(Ui.PANEL2)
            body.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(6)).also { it.bottomMargin = act.dp(8) })
        }
        body.addView(desc(act, if (p.desc.isNotBlank()) p.desc else "No description available.", if (main) 0 else 3))
    }

    private fun desc(act: AppCompatActivity, s: String, maxLines: Int): TextView {
        val t = TextView(act)
        t.text = s
        t.setTextColor(Ui.TEXT2)
        t.textSize = 16f
        t.setLineSpacing(0f, 1.15f)
        if (maxLines > 0) { t.maxLines = maxLines; t.ellipsize = android.text.TextUtils.TruncateAt.END }
        return t
    }

    private fun badge(act: AppCompatActivity, s: String, bg: Int, fg: Int = Ui.WHITE): TextView {
        val t = TextView(act)
        t.text = s
        t.setTextColor(fg)
        t.textSize = 12f
        t.setTypeface(null, Typeface.BOLD)
        t.setPadding(act.dp(10), act.dp(3), act.dp(10), act.dp(3))
        t.background = GradientDrawable().apply { setColor(bg); cornerRadius = act.dp(12).toFloat() }
        t.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = act.dp(8) }
        return t
    }

    private fun divider(act: AppCompatActivity): View {
        val v = View(act)
        v.setBackgroundColor(Ui.PANEL2)
        v.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(1)).also {
            it.topMargin = act.dp(14); it.bottomMargin = act.dp(14)
        }
        return v
    }

    /** Puts a yellow star in front of text when fav is true. */
    fun withStar(text: String, fav: Boolean): CharSequence {
        if (!fav) return text
        val s = SpannableString("★ " + text)
        s.setSpan(ForegroundColorSpan(Ui.YELLOW), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }
}
