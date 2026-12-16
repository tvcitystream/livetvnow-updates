package com.livetvnow.player

import android.content.Context
import android.view.KeyEvent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

/**
 * Custom remote buttons: any button on the customer's remote can be set to act as one of the app's functions.
 * Stored as "button pressed" -> "function". Applied on every screen before the app sees the key.
 */
object KeyMap {
    class Fn(val label: String, val code: Int)

    /** The functions a button can be set to (the keys the app understands). */
    val functions = listOf(
        Fn("OK / Select", KeyEvent.KEYCODE_DPAD_CENTER),
        Fn("Back", KeyEvent.KEYCODE_BACK),
        Fn("Up", KeyEvent.KEYCODE_DPAD_UP),
        Fn("Down", KeyEvent.KEYCODE_DPAD_DOWN),
        Fn("Left (TV Guide)", KeyEvent.KEYCODE_DPAD_LEFT),
        Fn("Right (Catch-Up)", KeyEvent.KEYCODE_DPAD_RIGHT),
        Fn("Menu / Settings", KeyEvent.KEYCODE_MENU),
        Fn("Info", KeyEvent.KEYCODE_INFO),
        Fn("TV Guide", KeyEvent.KEYCODE_GUIDE),
        Fn("Channel Up", KeyEvent.KEYCODE_CHANNEL_UP),
        Fn("Channel Down", KeyEvent.KEYCODE_CHANNEL_DOWN),
        Fn("Page Up", KeyEvent.KEYCODE_PAGE_UP),
        Fn("Page Down", KeyEvent.KEYCODE_PAGE_DOWN),
        Fn("Play / Pause", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE),
        Fn("Rewind", KeyEvent.KEYCODE_MEDIA_REWIND),
        Fn("Fast Forward", KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
    )

    private val protectedKeys = setOf(
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT
    )

    @Volatile private var cache: Map<Int, Int>? = null

    private fun sp(c: Context) = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)

    fun all(c: Context): Map<Int, Int> {
        cache?.let { return it }
        val m = HashMap<Int, Int>()
        try {
            val o = JSONObject(sp(c).getString("keymap", "{}") ?: "{}")
            for (k in o.keys()) m[k.toInt()] = o.getInt(k)
        } catch (e: Exception) {
        }
        cache = m
        return m
    }

    private fun save(c: Context, m: Map<Int, Int>) {
        val o = JSONObject()
        for ((k, v) in m) o.put(k.toString(), v)
        sp(c).edit().putString("keymap", o.toString()).apply()
        cache = HashMap(m)
    }

    /** Swaps a pressed button for the function it was set to. Unmapped buttons pass through unchanged. */
    fun translate(c: Context, e: KeyEvent): KeyEvent {
        val out = translateKey(c, e)
        // Every screen passes its keys through here: lists keep the highlight in the middle (TiviMate style).
        if (c is android.app.Activity) Center.after(c, out)
        return out
    }

    private fun translateKey(c: Context, e: KeyEvent): KeyEvent {
        val to = all(c)[e.keyCode] ?: return e
        if (to == e.keyCode) return e
        return KeyEvent(e.downTime, e.eventTime, e.action, to, e.repeatCount, e.metaState, e.deviceId, e.scanCode, e.flags, e.source)
    }

    private fun keyName(code: Int): String =
        KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_', ' ').lowercase()
            .replaceFirstChar { it.uppercase() } + " (" + code + ")"

    /** Settings > Remote buttons. */
    fun show(act: AppCompatActivity) {
        val m = all(act)
        val labels = ArrayList<String>()
        labels.add("Assign a Button")
        val entries = m.entries.sortedBy { it.key }
        for (en in entries) {
            val fn = functions.firstOrNull { it.code == en.value }?.label ?: keyName(en.value)
            labels.add(keyName(en.key) + "   →   " + fn)
        }
        labels.add("Reset All Buttons")
        TvDialog(act)
            .setTitle("Remote Control")
            .setItems(labels.toTypedArray()) { _, w ->
                when {
                    w == 0 -> pickFunction(act)
                    w == labels.size - 1 -> TvDialog(act).setTitle("Reset All Buttons?")
                        .setMessage("Every remote button goes back to what it normally does.")
                        .setPositiveButton("Reset") { _, _ ->
                            save(act, emptyMap())
                            Toast.makeText(act, "All buttons reset", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Cancel") { _, _ -> show(act) }.show()
                    else -> {
                        val en = entries[w - 1]
                        TvDialog(act)
                            .setTitle(keyName(en.key))
                            .setMessage("Remove this button assignment?")
                            .setPositiveButton("Remove") { _, _ ->
                                val n = HashMap(all(act)); n.remove(en.key); save(act, n)
                                show(act)
                            }
                            .setNegativeButton("Cancel") { _, _ -> show(act) }
                            .show()
                    }
                }
            }
            .show()
    }

    private fun pickFunction(act: AppCompatActivity) {
        TvDialog(act)
            .setTitle("Choose an Action")
            .setItems(functions.map { it.label }.toTypedArray()) { _, w -> capture(act, functions[w]) }
            .setNegativeButton("Cancel") { _, _ -> show(act) }
            .show()
    }

    /** Waits for the customer to press the button they want to use. */
    private fun capture(act: AppCompatActivity, fn: Fn) {
        var done = false
        val d = TvDialog(act)
            .setTitle(fn.label)
            .setMessage("Press the button on your remote that should work as \"" + fn.label + "\".\n\n(Press Back to cancel.)")
            .create()
        d.setOnKeyListener { dlg, code, ev ->
            if (done) return@setOnKeyListener true
            if (ev.action != KeyEvent.ACTION_UP) return@setOnKeyListener true
            if (code == KeyEvent.KEYCODE_BACK) { dlg.dismiss(); show(act); return@setOnKeyListener true }
            if (code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_POWER) return@setOnKeyListener false
            if (code in protectedKeys) {
                // Arrows and OK must keep working, or the menus (and this screen) can't be used any more.
                Toast.makeText(act, "That button is needed to move around the app. Pick another one.", Toast.LENGTH_LONG).show()
                return@setOnKeyListener true
            }
            done = true
            dlg.dismiss()
            val n = HashMap(all(act))
            if (code == fn.code) n.remove(code) else n[code] = fn.code
            save(act, n)
            Toast.makeText(act, keyName(code) + " now works as " + fn.label, Toast.LENGTH_LONG).show()
            show(act)
            true
        }
        d.show()
    }
}
