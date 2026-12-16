package com.livetvnow.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle

/**
 * Quick Tips: one small screen with a Fire TV remote (Menu button highlighted) and the main ways around the app.
 * A new customer sees it once, the next time the main page is up after they activate; Settings > Quick Tips
 * shows it again. The remote is drawn in code, so there is no picture to load.
 */
object Tips {
    private val ORANGE = Color.parseColor("#FF9800")

    /** Shows the tips once if a customer has just activated; leaves it for next time if the main page isn't in front. */
    fun maybeShow(act: AppCompatActivity) {
        if (!Prefs.tipsPending(act)) return
        act.window.decorView.post {
            if (act.isFinishing || act.isDestroyed || !act.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@post
            if (!Prefs.tipsPending(act)) return@post
            Prefs.setTipsPending(act, false)
            show(act)
        }
    }

    fun show(act: AppCompatActivity) {
        val width = minOf(act.dp(640), act.resources.displayMetrics.widthPixels - act.dp(90))
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumWidth = width
        row.setPadding(act.dp(22), act.dp(8), act.dp(22), act.dp(4))
        row.addView(RemoteView(act), LinearLayout.LayoutParams(act.dp(112), act.dp(236)))
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(act.dp(20), 0, 0, 0)
        col.addView(tip(act, "Menu Button", "The three lines on your remote jump to the top buttons. Up from the top of the list does the same.", ORANGE))
        col.addView(tip(act, "Live TV Guide", "The first top button opens the full TV guide."))
        col.addView(tip(act, "Categories", "Press Left on the channel list to open the category slider."))
        col.addView(tip(act, "Catch-Up", "Press Right on a channel to watch shows you missed. An orange mark means it has catch-up."))
        col.addView(tip(act, "OK Button", "Once to preview, again for full screen. Hold it to add a favorite."))
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        TvDialog(act).setTitle("Quick Tips").setView(row).setPositiveButton("Got It", null).show()
    }

    private fun tip(act: AppCompatActivity, lead: String, rest: String, leadColor: Int = Color.WHITE): TextView {
        val s = SpannableStringBuilder(lead)
        s.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, s.length, 0)
        s.setSpan(android.text.style.ForegroundColorSpan(leadColor), 0, s.length, 0)
        s.append("   ").append(rest)
        val t = TextView(act)
        t.text = s
        t.textSize = 15f
        t.setTextColor(Ui.TEXT2)
        t.setPadding(0, act.dp(5), 0, act.dp(5))
        return t
    }

    /** A plain Fire TV style remote: direction ring with OK, Back / Home / Menu (highlighted), then two rows of buttons. */
    private class RemoteView(c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        init { contentDescription = "Fire TV remote with the Menu button, three lines, highlighted" }

        override fun onDraw(cv: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val d = resources.displayMetrics.density
            val line = Color.parseColor("#9FB3D9")
            val body = RectF(w * 0.08f, h * 0.01f, w * 0.92f, h * 0.99f)
            p.style = Paint.Style.FILL
            p.color = Color.parseColor("#22FFFFFF")
            cv.drawRoundRect(body, w * 0.3f, w * 0.3f, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.5f * d
            p.color = line
            cv.drawRoundRect(body, w * 0.3f, w * 0.3f, p)
            // Direction ring and OK
            val cx = w / 2f
            val ry = h * 0.21f
            cv.drawCircle(cx, ry, w * 0.34f, p)
            cv.drawCircle(cx, ry, w * 0.14f, p)
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            p.textSize = 11f * d
            p.textAlign = Paint.Align.CENTER
            cv.drawText("OK", cx, ry + 4f * d, p)
            // Back / Home / Menu
            val r1 = h * 0.47f
            val br = w * 0.105f
            val xs = floatArrayOf(w * 0.28f, w * 0.5f, w * 0.72f)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.5f * d
            p.color = line
            cv.drawCircle(xs[0], r1, br, p)
            cv.drawCircle(xs[1], r1, br, p)
            // Back: a small arrow head. Home: a small square.
            p.strokeCap = Paint.Cap.ROUND
            cv.drawLine(xs[0] + 3f * d, r1 - 5f * d, xs[0] - 3f * d, r1, p)
            cv.drawLine(xs[0] - 3f * d, r1, xs[0] + 3f * d, r1 + 5f * d, p)
            cv.drawRect(xs[1] - 4f * d, r1 - 4f * d, xs[1] + 4f * d, r1 + 4f * d, p)
            // Menu, highlighted: orange with three lines
            p.style = Paint.Style.FILL
            p.color = ORANGE
            cv.drawCircle(xs[2], r1, br + 2f * d, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2f * d
            p.color = Color.parseColor("#3A2000")
            cv.drawLine(xs[2] - 5f * d, r1 - 4.5f * d, xs[2] + 5f * d, r1 - 4.5f * d, p)
            cv.drawLine(xs[2] - 5f * d, r1, xs[2] + 5f * d, r1, p)
            cv.drawLine(xs[2] - 5f * d, r1 + 4.5f * d, xs[2] + 5f * d, r1 + 4.5f * d, p)
            // Two plain rows
            p.strokeWidth = 1.5f * d
            p.color = line
            for (y in floatArrayOf(h * 0.63f, h * 0.79f)) for (x in xs) cv.drawCircle(x, y, br, p)
        }
    }
}
