package com.livetvnow.player

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import io.nayuki.qrcodegen.QrCode

/**
 * Renew page: when the subscription ends, and a QR code to scan with a phone. It opens your website's renewal with
 * this device and service already picked; the customer chooses the length and pays there (Interac e-Transfer).
 */
class RenewActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(32), dp(24), dp(32), dp(24))

        val title = TextView(this)
        title.text = "RENEW YOUR SUBSCRIPTION"
        title.setTextColor(Ui.WHITE)
        title.textSize = 26f
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        title.gravity = Gravity.CENTER
        col.addView(title)

        val info = Sub.info(this)
        val when_ = TextView(this)
        val d = info?.expiry?.let { Sub.daysLeft(it) }
        when_.text = when {
            info == null || info.expiry.isEmpty() -> "Scan to renew or choose a plan."
            d != null && d < 0 -> "Your subscription ended on " + Sub.nice(info.expiry) + "."
            else -> "Active until " + Sub.nice(info.expiry) + "."
        }
        when_.setTextColor(if (d != null && d < 0) Ui.ACCENT else Ui.GREEN)
        when_.textSize = 19f
        when_.gravity = Gravity.CENTER
        when_.setPadding(0, dp(8), 0, dp(14))
        col.addView(when_)

        val url = Sub.renewUrl(this)
        val img = ImageView(this)
        try { img.setImageBitmap(qr(url, dp(260))) } catch (e: Exception) { }
        img.setBackgroundColor(Color.WHITE)
        img.setPadding(dp(10), dp(10), dp(10), dp(10))
        col.addView(img, LinearLayout.LayoutParams(dp(280), dp(280)))

        val how = TextView(this)
        how.text = "Scan with your phone's camera, then choose how many months and pay.\nYour new date shows here once your payment is confirmed."
        how.setTextColor(Ui.TEXT2)
        how.textSize = 16f
        how.gravity = Gravity.CENTER
        how.setPadding(0, dp(14), 0, dp(6))
        col.addView(how)

        val link = TextView(this)
        link.text = url
        link.setTextColor(Ui.MUTED)
        link.textSize = 13f
        link.gravity = Gravity.CENTER
        col.addView(link)

        val close = btn(this, "Close") { finish() }
        col.addView(close, LinearLayout.LayoutParams(dp(220), LinearLayout.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(16) })
        close.requestFocus()

        val sv = ScrollView(this)
        sv.background = Ui.bg()
        sv.isFillViewport = true
        sv.addView(col)
        setContentView(sv)
    }

    /** Black-on-white QR code of [text], [px] pixels wide, with the standard white border. */
    private fun qr(text: String, px: Int): Bitmap {
        val q = QrCode.encodeText(text, QrCode.Ecc.MEDIUM)
        val border = 2
        val n = q.size + border * 2
        val scale = maxOf(1, px / n)
        val bmp = Bitmap.createBitmap(n * scale, n * scale, Bitmap.Config.RGB_565)
        bmp.eraseColor(Color.WHITE)
        val black = IntArray(scale * scale) { Color.BLACK }
        for (y in 0 until q.size) for (x in 0 until q.size) {
            if (q.getModule(x, y)) bmp.setPixels(black, 0, scale, (x + border) * scale, (y + border) * scale, scale, scale)
        }
        return bmp
    }
}
