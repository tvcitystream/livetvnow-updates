package com.livetvnow.player

import android.app.Activity
import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.widget.ListView
import android.widget.ScrollView
import androidx.recyclerview.widget.RecyclerView

/**
 * Scrolling like TiviMate: the highlight moves freely up and down the screen, and when it gets 1 row from the bottom
 * (or top) the list starts scrolling, so the next row is always in view. At the very start and end of a list the
 * highlight goes all the way to the ends: the list never leaves a gap (so Up on the first row reaches the buttons).
 * Runs once after each Up / Down / Page key, only on the list that has the focus.
 */
object Center {
    private fun isMove(e: KeyEvent): Boolean = e.action == KeyEvent.ACTION_DOWN && when (e.keyCode) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> true
        else -> false
    }

    /** Call from a screen's dispatchKeyEvent (before passing the key on): centers the list after the move. */
    fun after(act: Activity, e: KeyEvent) {
        if (!isMove(e)) return
        val d = act.window?.decorView ?: return
        if (d.isInTouchMode) return
        d.post { focused(act.currentFocus) }
    }

    /** Same, for popups (their own window). */
    fun afterDialog(d: android.app.Dialog, e: KeyEvent) {
        if (!isMove(e)) return
        val v = d.window?.decorView ?: return
        if (v.isInTouchMode) return
        v.post { focused(d.currentFocus) }
    }

    fun focused(f: View?) {
        if (f == null) return
        if (f is ListView) { list(f); return }
        var child: View = f
        var up: android.view.ViewParent? = f.parent
        while (true) {
            val pv: View = up as? View ?: break
            when (pv) {
                is ListView -> { list(pv); return }
                is RecyclerView -> {
                    // Only lists that scroll up and down (poster rows that scroll sideways are skipped; their page is centered).
                    if (pv.layoutManager?.canScrollVertically() == true) { recycler(pv, child); return }
                }
                is ScrollView -> { scroll(pv, f); return }
            }
            child = pv
            up = pv.parent
        }
    }

    /** Room to keep between the highlight and the edge: 1 row, or less when the list is too short for that. */
    private fun margin(area: Int, rowH: Int): Int = minOf(rowH, maxOf(0, (area - rowH) / 2))

    /** How far to move so a row from [top] to [bottom] (in the visible area 0..[area]) keeps the margin; 0 = stay. */
    private fun shift(top: Int, bottom: Int, area: Int): Int {
        val m = margin(area, bottom - top)
        return when {
            top < m -> top - m
            bottom > area - m -> bottom - (area - m)
            else -> 0
        }
    }

    private fun list(lv: ListView) {
        val sel = lv.selectedView ?: return
        val pos = lv.selectedItemPosition
        val area = lv.height - lv.paddingTop - lv.paddingBottom
        if (pos < 0 || area <= 0) return
        val top = sel.top - lv.paddingTop
        val d = shift(top, top + sel.height, area)
        if (d == 0) return
        // Never past the ends: the rows above the selection can't be pushed below the top (no gap above the first
        // row), and the rows after it can't leave space at the bottom.
        var newTop = top - d
        newTop = maxOf(newTop, area - (lv.count - pos) * sel.height) // no empty space after the last row
        newTop = minOf(newTop, pos * sel.height)                       // no gap above the first row (this one wins)
        if (newTop != top) lv.setSelectionFromTop(pos, newTop)
    }

    private fun recycler(rv: RecyclerView, child: View) {
        if (rv.height <= 0) return
        val d = shift(child.top, child.bottom, rv.height)
        if (d != 0) rv.smoothScrollBy(0, d)
    }

    private fun scroll(sv: ScrollView, f: View) {
        if (sv.height <= 0) return
        val r = Rect()
        f.getDrawingRect(r)
        try { sv.offsetDescendantRectToMyCoords(f, r) } catch (e: Exception) { return }
        // r is in the scroll view's content coordinates; make it relative to what's on screen.
        val top = r.top - sv.scrollY
        val d = shift(top, top + r.height(), sv.height)
        if (d != 0) sv.smoothScrollBy(0, d)
    }
}
