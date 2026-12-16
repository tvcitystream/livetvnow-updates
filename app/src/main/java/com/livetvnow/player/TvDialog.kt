package com.livetvnow.player

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.widget.AbsListView
import androidx.appcompat.app.AlertDialog

/**
 * Builder for every popup in the app. Same as AlertDialog.Builder, plus: on a list, the Right button jumps to the
 * buttons at the bottom (Back / Cancel first, else OK, else the middle one). Typing boxes, sliders and the bottom
 * buttons themselves keep their normal Left/Right.
 */
class TvDialog(c: Context) : AlertDialog.Builder(c) {
    private var border = false

    /** Gives every row of this popup's list the same outline as the Settings pages (size unchanged). */
    fun bordered(): TvDialog { border = true; return this }

    override fun create(): AlertDialog {
        val d = super.create()
        if (border) d.setOnShowListener {
            val lv = d.listView ?: return@setOnShowListener
            val ctx = lv.context
            val outline = { v: View ->
                v.background = android.graphics.drawable.InsetDrawable(Ui.menuRowBg(ctx), ctx.dp(4), ctx.dp(2), ctx.dp(4), ctx.dp(2))
            }
            for (i in 0 until lv.childCount) outline(lv.getChildAt(i))
            // Rows scrolled into view later get it as they are created (the list's own adapter is left alone, so the
            // checked mark of a choice list is kept).
            lv.setOnHierarchyChangeListener(object : android.view.ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) { if (child != null) outline(child) }
                override fun onChildViewRemoved(parent: View?, child: View?) { }
            })
        }
        d.setOnKeyListener { _, code, ev ->
            // Popup lists keep the highlight in the middle while scrolling (TiviMate style).
            Center.afterDialog(d, ev)
            if (code != KeyEvent.KEYCODE_DPAD_RIGHT || ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (d.currentFocus !is AbsListView) return@setOnKeyListener false
            val b = listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL)
                .mapNotNull { d.getButton(it) }
                .firstOrNull { it.visibility == View.VISIBLE && it.isEnabled }
                ?: return@setOnKeyListener false
            b.requestFocus()
            true
        }
        return d
    }
}
