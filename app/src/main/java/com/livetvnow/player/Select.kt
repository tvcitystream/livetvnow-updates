package com.livetvnow.player

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * List rows with a tick box beside each item: [ box ] [ item ]. OK on the box ticks/unticks it; OK on the item opens
 * it; hold OK on the item removes just that one. Right/Left moves between the box and the item.
 */
object Select {
    class Row(val view: LinearLayout, val box: TextView, val main: LinearLayout)

    fun boxBg(c: Context): StateListDrawable {
        val s = StateListDrawable()
        val on = GradientDrawable().apply {
            setColor(Ui.ACCENT); cornerRadius = c.dp(6).toFloat(); setStroke(c.dp(2), Color.WHITE)
        }
        s.addState(intArrayOf(android.R.attr.state_focused), on)
        s.addState(intArrayOf(android.R.attr.state_pressed), on)
        s.addState(intArrayOf(), GradientDrawable().apply {
            setColor(Color.TRANSPARENT); cornerRadius = c.dp(6).toFloat(); setStroke(c.dp(2), Ui.MUTED)
        })
        return s
    }

    fun row(c: Context, title: String, sub: String?, ticked: Boolean, onTick: (Boolean) -> Unit,
            onOpen: () -> Unit, onLong: (() -> Unit)?): Row {
        val r = LinearLayout(c)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL

        val box = TextView(c)
        box.text = if (ticked) "✓" else ""
        box.setTextColor(Color.WHITE)
        box.textSize = 22f
        box.setTypeface(null, Typeface.BOLD)
        box.gravity = Gravity.CENTER
        box.isFocusable = true
        box.isClickable = true
        box.background = boxBg(c)
        var on = ticked
        box.setOnClickListener {
            on = !on
            box.text = if (on) "✓" else ""
            onTick(on)
        }
        r.addView(box, LinearLayout.LayoutParams(c.dp(36), c.dp(36)).also { it.marginStart = c.dp(6); it.marginEnd = c.dp(10) })

        val main = LinearLayout(c)
        main.orientation = LinearLayout.VERTICAL
        main.isFocusable = true
        main.isClickable = true
        main.background = focusBg(c, Color.TRANSPARENT, 10)
        main.setPadding(c.dp(12), c.dp(8), c.dp(12), c.dp(8))
        val t = TextView(c)
        t.text = title
        t.setTextColor(Ui.rowText(Ui.WHITE))
        t.isDuplicateParentStateEnabled = true
        t.textSize = 18f
        t.setSingleLine(true)
        t.ellipsize = TextUtils.TruncateAt.END
        main.addView(t)
        if (sub != null) {
            val s = TextView(c)
            s.text = sub
            s.setTextColor(Ui.rowText(Ui.MUTED))
            s.isDuplicateParentStateEnabled = true
            s.textSize = 14f
            s.setSingleLine(true)
            s.ellipsize = TextUtils.TruncateAt.END
            main.addView(s)
        }
        main.setOnClickListener { onOpen() }
        if (onLong != null) main.setOnLongClickListener { onLong(); true }
        r.addView(main, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return Row(r, box, main)
    }
}
