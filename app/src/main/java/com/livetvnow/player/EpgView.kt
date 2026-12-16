package com.livetvnow.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** TiviMate-style program guide: channel column, time header, program grid. */
class EpgView(ctx: Context) : View(ctx) {
    var onOpen: ((Int) -> Unit)? = null
    var onProgram: ((Int, Program?) -> Unit)? = null
    var onSelect: ((Int, Program?) -> Unit)? = null
    /** Asked when the guide shows past times: (row, time) so the screen can load that day's catch-up programs. */
    var onNeedPast: ((Int, Long) -> Unit)? = null
    private var remKeys: Set<String> = emptySet()

    fun setReminders(s: Set<String>) {
        remKeys = s
        invalidate()
    }

    private fun activate(row: Int, p: Program?) {
        val cb = onProgram
        if (cb != null) cb(row, p) else onOpen?.invoke(row)
    }

    private class Cell(val start: Long, val stop: Long, val prog: Program?)

    private var rows: List<Channel> = emptyList()
    private var selRow = 0
    private var selTime = 0L
    private var winStart = 0L
    private var winEnd = 0L
    private var offX = 0f
    private var offY = 0f
    private var needInit = true
    private var playing = 0
    /** Marks which row is playing (the preview / what you're watching): a green bar and a ▶ before the name. */
    fun setPlaying(row: Int) { playing = row; invalidate() }

    private fun d(v: Int) = context.dp(v)
    private val ppm = d(5).toFloat()          // pixels per minute
    /** Settings > Guide size: 0 Small (default), 1 Medium (the old Compact), 2 Large (the old Normal). */
    private val size = Prefs.guideSize(ctx)
    private val rowH = d(when (size) { 0 -> 38; 1 -> 45; else -> 50 })
    /** The time line across the top (date and time at the left, then 1:00, 1:30...): thin, like TiviMate. */
    private val headH = d(when (size) { 0 -> 30; 1 -> 32; else -> 36 })
    private val nameW = d(when (size) { 0 -> 198; 1 -> 212; else -> 230 })
    private val fs = when (size) { 0 -> 0.98f; 1 -> 1.07f; else -> 1.15f }
    private val arrowPath = android.graphics.Path()
    private fun txt(v: Int) = d(v) * fs
    // Channel logos in the guide (same cached pictures as the channel list).
    private val logoH = d(when (size) { 0 -> 22; 1 -> 26; else -> 32 })
    private val logoW = d(when (size) { 0 -> 36; 1 -> 42; else -> 52 })
    /** Space between program boxes (TiviMate's tiny gaps). */
    private val gap = d(3) / 2f
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val logoRect = RectF()
    private val infoH = 0

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint()
    private val dayFmt = SimpleDateFormat("EEE MMM d", Locale.getDefault())

    init {
        text.textSize = txt(15)
        line.strokeWidth = 1f
    }

    /** Widest channel number in this guide (sizes the number column). */
    private var maxNum = "0"

    fun setData(list: List<Channel>, selected: Int) {
        rows = list
        maxNum = "8".repeat((list.maxOfOrNull { Num.of(context, it) } ?: 0).toString().length.coerceAtLeast(1))
        selRow = selected
        playing = selected
        val now = System.currentTimeMillis() / 1000
        winStart = (now / 1800) * 1800 - 3600
        winEnd = winStart + 13 * 3600
        selTime = now
        needInit = true
        invalidate()
    }

    /** How far back the guide may go: the longest catch-up any channel has (capped at 14 days). */
    private fun oldest(): Long {
        val days = minOf(14, rows.maxOfOrNull { it.archiveDays } ?: 0)
        val now = System.currentTimeMillis() / 1000
        return if (days <= 0) (now / 1800) * 1800 - 3600 else ((now - days * 86400L) / 1800) * 1800
    }

    /** Moves the start of the guide 6 hours further back (keeps the picture still). Returns false at the limit. */
    private fun extendBack(): Boolean {
        val lim = oldest()
        if (winStart <= lim) return false
        val ns = maxOf(lim, winStart - 6 * 3600)
        offX += (winStart - ns) / 60f * ppm
        winStart = ns
        return true
    }

    private fun askPast() {
        val now = System.currentTimeMillis() / 1000
        val t = winStart + (offX / ppm * 60).toLong()
        if (t < now - 1800) onNeedPast?.invoke(selRow, minOf(selTime, t + 3600))
    }

    private fun timeToX(t: Long): Float = (t - winStart) / 60f * ppm
    private fun gridW(): Float = (width - nameW).toFloat()
    private fun gridH(): Float = (height - headH - infoH).toFloat()

    private fun cellAt(row: Int, t: Long): Cell {
        val list = Store.progs(rows[row].id)
        var prevStop = winStart
        for (p in list) {
            if (p.stop <= t) { prevStop = maxOf(prevStop, p.stop); continue }
            if (p.start <= t) return Cell(p.start, p.stop, p)
            val block = t - t % 1800
            return Cell(maxOf(prevStop, block), minOf(p.start, block + 1800), null)
        }
        val block = t - t % 1800
        return Cell(maxOf(prevStop, block), minOf(winEnd, block + 1800), null)
    }

    private fun clampOffsets() {
        val maxX = maxOf(0f, timeToX(winEnd) - gridW())
        val maxY = maxOf(0f, rows.size * rowH - gridH())
        offX = offX.coerceIn(0f, maxX)
        offY = offY.coerceIn(0f, maxY)
    }

    private fun ensureVisible() {
        if (rows.isEmpty() || width == 0) return
        val c = cellAt(selRow, selTime)
        val l = timeToX(c.start)
        val r = timeToX(c.stop)
        val gw = gridW()
        // Like TiviMate: a show that started earlier and is still partly on screen stays cut at the left edge
        // (the guide doesn't jump back to its start); it scrolls only when the show is almost out of sight.
        if (l < offX && r > offX + gw) { /* covers the whole width: leave it */ }
        else if (l < offX) { if (r <= offX + d(60)) offX = maxOf(l, r - gw) }
        else if (r > offX + gw) offX = if (r - l >= gw) l else r - gw
        // TiviMate style: the selection moves freely; 1 row from the top or bottom the rows start scrolling.
        val top = (selRow * rowH).toFloat()
        val bot = top + rowH
        val gh = gridH()
        val m = minOf(1f * rowH, maxOf(0f, (gh - rowH) / 2f))
        if (top - offY < m) offY = top - m else if (bot - offY > gh - m) offY = bot - (gh - m)
        clampOffsets()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (needInit && w > 0) {
            needInit = false
            // Starts at the current half hour (12:58 -> 12:30), like TiviMate.
            offX = timeToX((selTime / 1800) * 1800)
            offY = maxOf(0f, (selRow * rowH) - gridH() / 2)
            clampOffsets()
            ensureVisible()
        }
    }

    private fun drawCell(c: Canvas, l: Float, t: Float, r: Float, b: Float, label: String, selected: Boolean, live: Boolean, remind: Boolean, dim: Boolean = false) {
        val rect = RectF(l + gap, t + gap, r - gap, b - gap)
        fill.color = if (selected) Ui.ACCENT else if (live) Ui.PANEL2 else if (dim) Ui.BG else Ui.PANEL
        c.drawRoundRect(rect, 8f, 8f, fill)
        if (Ui.STB && !dim) {
            // STB Classic: a light shine over the top half, a lighter version of the glossy rows (no extra objects per frame).
            fill.color = if (selected) 0x33FFFFFF else 0x12FFFFFF
            c.drawRoundRect(rect.left, rect.top, rect.right, rect.centerY(), 8f, 8f, fill)
        }
        if (selected) {
            line.color = Ui.WHITE
            line.style = Paint.Style.STROKE
            line.strokeWidth = 3f
            c.drawRoundRect(rect, 8f, 8f, line)
            line.style = Paint.Style.FILL
            line.strokeWidth = 1f
        }
        c.save()
        c.clipRect(rect)
        // On the highlighted program: dark text when the highlight is light (gold), white on dark highlights.
        text.color = if (selected) Ui.onAccent() else if (dim) Ui.MUTED else Ui.WHITE
        text.typeface = Typeface.DEFAULT
        text.textSize = txt(14) * 1.1f // 10% bigger (there was room in the boxes)
        val x = maxOf(rect.left, nameW.toFloat()) + d(8)
        c.drawText(label, x, rect.centerY() + text.textSize * 0.35f, text)
        c.restore()
        if (remind) {
            fill.color = 0xFFFFC107.toInt()
            c.drawCircle(minOf(rect.right - d(10), width.toFloat() - d(10)), rect.top + d(10), d(5).toFloat(), fill)
        }
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Ui.BG)
        if (rows.isEmpty()) return
        val now = System.currentTimeMillis() / 1000
        val gw = gridW()
        val gh = gridH()
        val tMin = winStart + (offX / ppm * 60).toLong()
        val tMax = tMin + (gw / ppm * 60).toLong() + 60
        val first = maxOf(0, (offY / rowH).toInt())
        val last = minOf(rows.size - 1, ((offY + gh) / rowH).toInt())
        val selCell = cellAt(selRow, selTime)

        // ---- grid ----
        c.save()
        c.clipRect(nameW.toFloat(), headH.toFloat(), width.toFloat(), (height - infoH).toFloat())
        // 30-minute guide lines
        line.color = 0x22FFFFFF
        var t = ((tMin + 1799) / 1800) * 1800
        while (t <= tMax) {
            val x = nameW + timeToX(t) - offX
            c.drawLine(x, headH.toFloat(), x, (height - infoH).toFloat(), line)
            t += 1800
        }
        for (r in first..last) {
            val top = headH + r * rowH - offY
            val bottom = top + rowH
            val list = Store.progs(rows[r].id)
            Store.wantShort(rows[r].id)
            var cur = maxOf(winStart, tMin - tMin % 1800)
            for (p in list) {
                if (p.stop <= cur) continue
                if (p.start > tMax) break
                if (p.start > cur) {
                    var g = cur
                    while (g < p.start) {
                        val ge = minOf(p.start, (g / 1800 + 1) * 1800)
                        drawCell(c, nameW + timeToX(g) - offX, top, nameW + timeToX(ge) - offX, bottom, "No information", false, false, false, true)
                        g = ge
                    }
                }
                cur = maxOf(cur, p.stop)
                val l = nameW + timeToX(p.start) - offX
                val rr = nameW + timeToX(p.stop) - offX
                val sel = r == selRow && selCell.prog === p
                drawCell(c, l, top, rr, bottom, p.title, sel, p.start <= now && p.stop > now, remKeys.contains(rows[r].id + "|" + p.start))
            }
            var g2 = cur
            val endT = minOf(tMax, winEnd)
            while (g2 < endT) {
                val ge = minOf(endT, (g2 / 1800 + 1) * 1800)
                drawCell(c, nameW + timeToX(g2) - offX, top, nameW + timeToX(ge) - offX, bottom, "No information", false, false, false, true)
                g2 = ge
            }
            if (r == selRow && selCell.prog == null) {
                val l = nameW + timeToX(selCell.start) - offX
                val rr = nameW + timeToX(selCell.stop) - offX
                drawCell(c, l, top, rr, bottom, "No information", true, false, false)
            }
        }
        // now line
        if (now in tMin..tMax) {
            val x = nameW + timeToX(now) - offX
            line.color = 0xFFFF4D4D.toInt()
            line.strokeWidth = 3f
            c.drawLine(x, headH.toFloat(), x, (height - infoH).toFloat(), line)
            line.strokeWidth = 1f
        }
        c.restore()

        // ---- channel column ----
        c.save()
        c.clipRect(0f, headH.toFloat(), nameW.toFloat(), (height - infoH).toFloat())
        fill.color = Ui.BG
        c.drawRect(0f, headH.toFloat(), nameW.toFloat(), (height - infoH).toFloat(), fill)
        for (r in first..last) {
            val top = headH + r * rowH - offY
            if (r == selRow) {
                fill.color = Ui.PANEL2
                c.drawRect(0f, top, nameW.toFloat(), top + rowH, fill)
            }
            val mid = top + rowH / 2f
            if (r == playing) {
                fill.color = Ui.GREEN
                c.drawRect(0f, top + d(4), d(4).toFloat(), top + rowH - d(4), fill)
            }
            // number | ▶ (playing) | logo | name  — the number column is only as wide as the longest number
            text.color = if (r == playing) Ui.GREEN else Ui.MUTED
            text.textSize = txt(13)
            c.drawText(Num.of(context, rows[r]).toString(), d(6).toFloat(), mid + text.textSize * 0.35f, text)
            // Logo hugs the number (left-aligned right after it); the play arrow sits right of the logo.
            val numW = text.measureText(maxNum)
            val lx = d(6) + numW + d(6)
            val bmp = Logos.bitmap(Store.api?.logoUrl(rows[r].logo), 140) { postInvalidate() }
            if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                val sc = minOf(logoW.toFloat() / bmp.width, logoH.toFloat() / bmp.height)
                val bw = bmp.width * sc
                val bh = bmp.height * sc
                logoRect.set(lx, mid - bh / 2f, lx + bw, mid + bh / 2f)
                c.drawBitmap(bmp, null, logoRect, bmpPaint)
            }
            var nx = lx + logoW + d(8)
            if (r == playing) {
                // A clear, larger play arrow between the logo and the channel name.
                val aw = txt(12)
                arrowPath.reset()
                arrowPath.moveTo(nx, mid - aw * 0.62f)
                arrowPath.lineTo(nx + aw, mid)
                arrowPath.lineTo(nx, mid + aw * 0.62f)
                arrowPath.close()
                fill.color = Ui.GREEN
                c.drawPath(arrowPath, fill)
                nx += aw + d(6)
            }
            text.color = Ui.WHITE
            text.textSize = txt(13) * 1.06f
            c.save()
            val cu = rows[r].archiveDays > 0
            c.clipRect(nx, top, nameW.toFloat() - (if (cu) d(24) else d(4)), top + rowH)
            if (r == playing) text.color = Ui.GREEN
            c.drawText(Num.name(context, rows[r]), nx, mid + text.textSize * 0.35f, text)
            c.restore()
            if (cu) {
                text.color = Ui.MUTED
                text.textSize = d(16).toFloat()
                c.drawText("\u21BA", nameW.toFloat() - d(20), top + rowH / 2f + d(6), text)
            }
        }
        c.restore()

        // ---- time line (TiviMate style: no box, a thin line under the times) ----
        fill.color = Ui.BG
        c.drawRect(0f, 0f, width.toFloat(), headH.toFloat(), fill)
        line.color = 0x55FFFFFF
        line.strokeWidth = d(1).toFloat()
        c.drawLine(0f, headH - d(1) / 2f, width.toFloat(), headH - d(1) / 2f, line)
        line.strokeWidth = 1f
        text.typeface = Typeface.DEFAULT_BOLD
        text.color = Ui.GREEN
        text.textSize = txt(14)
        // Today: date and the time now. Another day (scrolled to tomorrow / catch-up days): that day's date.
        val sameDay = dayFmt.format(Date(selTime * 1000)) == dayFmt.format(Date(now * 1000))
        val head = if (sameDay) dayFmt.format(Date(now * 1000)) + "   " + Ui.fmtTime(now) else dayFmt.format(Date(selTime * 1000))
        c.save()
        c.clipRect(0f, 0f, nameW.toFloat() - d(4), headH.toFloat())
        c.drawText(head, d(10).toFloat(), headH / 2f + text.textSize * 0.35f, text)
        c.restore()
        c.save()
        c.clipRect(nameW.toFloat(), 0f, width.toFloat(), headH.toFloat())
        text.color = Ui.WHITE
        text.typeface = Typeface.DEFAULT
        t = ((tMin + 1799) / 1800) * 1800
        while (t <= tMax) {
            val x = nameW + timeToX(t) - offX
            c.drawText(Ui.fmtTime(t), x + d(6), headH / 2f + text.textSize * 0.35f, text)
            t += 1800
        }
        c.restore()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (rows.isEmpty()) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                // Going back past the start of the guide loads older programs (as far as the portal's catch-up goes).
                val want = cellAt(selRow, selTime).start - 1
                if (want < winStart) extendBack()
                selTime = maxOf(winStart, want)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val c = cellAt(selRow, selTime)
                if (c.stop < winEnd) selTime = c.stop
            }
            KeyEvent.KEYCODE_DPAD_UP -> if (selRow > 0) selRow--
            KeyEvent.KEYCODE_DPAD_DOWN -> if (selRow < rows.size - 1) selRow++
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> selRow = maxOf(0, selRow - 8)
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> selRow = minOf(rows.size - 1, selRow + 8)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                activate(selRow, cellAt(selRow, selTime).prog)
                return true
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        ensureVisible()
        invalidate()
        onSelect?.invoke(selRow, cellAt(selRow, selTime).prog)
        askPast()
        return true
    }

    /** Called after past programs arrive. */
    fun pastLoaded() = invalidate()

    private val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            offX += dx
            offY += dy
            if (offX < 0f) extendBack()
            clampOffsets()
            invalidate()
            askPast()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (rows.isEmpty()) return false
            if (e.y >= height - infoH) { onOpen?.invoke(selRow); return true }
            if (e.y < headH) return true
            val row = ((e.y - headH + offY) / rowH).toInt()
            if (row < 0 || row >= rows.size) return true
            if (e.x < nameW) { onOpen?.invoke(row); return true }
            val t = winStart + ((e.x - nameW + offX) / ppm * 60).toLong()
            val before = cellAt(selRow, selTime)
            val target = cellAt(row, t)
            if (row == selRow && target.start == before.start) activate(row, target.prog)
            else { selRow = row; selTime = t; invalidate(); onSelect?.invoke(selRow, cellAt(selRow, selTime).prog) }
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean =
        detector.onTouchEvent(event) || super.onTouchEvent(event)
}
