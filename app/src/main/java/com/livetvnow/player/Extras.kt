package com.livetvnow.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Date and time label that keeps itself up to date. */
class ClockView(ctx: Context) : TextView(ctx) {
    private val h = Handler(Looper.getMainLooper())
    private val fmt = SimpleDateFormat("EEE, MMM d   h:mm a", Locale.getDefault())
    private val run = object : Runnable {
        override fun run() {
            text = fmt.format(Date())
            h.postDelayed(this, 15000)
        }
    }

    init {
        setTextColor(Ui.MUTED)
        textSize = 16f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        h.removeCallbacks(run)
        h.post(run)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        h.removeCallbacks(run)
    }
}

/** Parental password (PIN). */
object Parental {
    @Volatile var unlocked = false

    private fun sp(c: Context) = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)
    fun pin(c: Context): String = sp(c).getString("pin", "") ?: ""
    fun setPin(c: Context, v: String) { sp(c).edit().putString("pin", v).apply() }
    fun has(c: Context) = pin(c).isNotEmpty()
    /** Password for locked groups: the app's own if set, otherwise the portal's (opens its adult categories, as on a MAG box). */
    fun groupPin(c: Context): String = pin(c).ifEmpty { Prefs.portalPin(c) }

    /**
     * Asks for the password (if one is set) and then runs onOk. remember = keep locked groups open until the app
     * closes. onCancel (optional) runs if Cancel/Back is pressed instead — for places where leaving the screen
     * doing nothing isn't an option (e.g. the "Who's Watching" picker still needs to proceed with something).
     */
    fun ask(ctx: Context, remember: Boolean, onCancel: (() -> Unit)? = null, onOk: () -> Unit) {
        // remember = opening a locked group (the portal's password works there too); otherwise the app's own only.
        val want = if (remember) groupPin(ctx) else pin(ctx)
        if (want.isEmpty()) { onOk(); return }
        if (remember && unlocked) { onOk(); return }
        val e = EditText(ctx)
        e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        e.hint = "Password"
        var ok = false
        TvDialog(ctx)
            .setTitle("Parental Password")
            .setView(e)
            .setPositiveButton("OK") { _, _ ->
                if (e.text.toString() == want) {
                    ok = true
                    if (remember) unlocked = true
                    onOk()
                } else Toast.makeText(ctx, "Wrong password", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel") { _, _ -> onCancel?.invoke() }
            .setOnCancelListener { if (!ok) onCancel?.invoke() }
            .show()
    }

    /** Set, change or remove the password. [back], when given, is where the remote's Back key returns to. */
    fun manage(ctx: Context, back: (() -> Unit)? = null) {
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (has(ctx)) {
            labels.add("Change Password"); acts.add { enter(ctx, "New Password (Numbers)", back) }
            labels.add("Remove Password")
            acts.add {
                TvDialog(ctx).setTitle("Remove Password?")
                    .setMessage("Locked groups will open without a password.")
                    .setPositiveButton("Remove") { _, _ -> setPin(ctx, ""); unlocked = false; Toast.makeText(ctx, "Password removed", Toast.LENGTH_SHORT).show(); back?.invoke() }
                    .setNegativeButton("Cancel") { _, _ -> manage(ctx, back) }
                    .setOnCancelListener { manage(ctx, back) }
                    .show()
            }
        } else {
            labels.add("Set Password"); acts.add { enter(ctx, "Choose a Password (Numbers)", back) }
        }
        val d = TvDialog(ctx).bordered()
            .setTitle("Parental Password")
            .setItems(labels.toTypedArray()) { _, w -> acts[w]() }
        if (back != null) d.setOnCancelListener { back() }
        d.show()
    }

    private fun enter(ctx: Context, title: String, back: (() -> Unit)? = null) {
        val e = EditText(ctx)
        e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        TvDialog(ctx)
            .setTitle(title)
            .setView(e)
            .setPositiveButton("Save") { _, _ ->
                val v = e.text.toString().trim()
                if (v.length < 3) Toast.makeText(ctx, "Use at least 3 digits", Toast.LENGTH_SHORT).show()
                else { setPin(ctx, v); Toast.makeText(ctx, "Password saved", Toast.LENGTH_SHORT).show(); back?.invoke() }
            }
            .setNegativeButton("Cancel") { _, _ -> manage(ctx, back) }
            .setOnCancelListener { manage(ctx, back) }
            .show()
    }
}

/**
 * Profiles, like STBEmu: each has a name and its own portal, MAC, serial and device ID.
 * Favorites, group changes, watch history and "continue watching" belong to the PROFILE, so two people can share
 * one MAC account (e.g. "Dad" and "Mom") and each keep their own favorites.
 */
object Profiles {
    /** [act] = set up with an activation code: its portal, MAC and serial are never shown. */
    /** [actId] = the activation code's ID (not the code), used to ask the server if the code is still on and when the
     *  subscription ends. */
    /** [locked] = switching into this profile asks for the app's own Parental Password first (off by default). */
    class P(val portal: String, val mac: String, val serial: String, val devId: String, val id: String = "", val name: String = "", val act: Boolean = false, val actId: String = "", val locked: Boolean = false) {
        fun host(): String = portal.removePrefix("http://").removePrefix("https://").trimEnd('/')
        /** Portal key used for portal names and grouping. */
        fun hostKey(): String = host().lowercase(java.util.Locale.ROOT)
        fun label(): String = if (act) name.ifBlank { "Profile" } else (if (name.isNotBlank()) name + "   \u2022   " else "") + host() + "   " + mac
        /** Same profile with another name / connection (keeps its id and activated mark). */
        fun with(portal: String = this.portal, mac: String = this.mac, serial: String = this.serial, devId: String = this.devId,
                 name: String = this.name, act: Boolean = this.act, actId: String = this.actId, locked: Boolean = this.locked) = P(portal, mac, serial, devId, id, name, act, actId, locked)
    }

    // ----- Portal names (Settings > Profiles shows these instead of the address) -----
    private fun pnames(c: Context): JSONObject = try { JSONObject(sp(c).getString("portal_names", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
    fun portalName(c: Context, hostKey: String): String = pnames(c).optString(hostKey, "")
    fun setPortalName(c: Context, hostKey: String, name: String) {
        val o = pnames(c)
        if (name.isBlank()) o.remove(hostKey) else o.put(hostKey, name.trim())
        sp(c).edit().putString("portal_names", o.toString()).apply()
    }
    /** Name typed under Add Portal, given to the new portal once it connects. */
    fun setPendingPortalName(c: Context, name: String) { sp(c).edit().putString("portal_name_next", name.trim()).apply() }
    private fun usePendingPortalName(c: Context, hostKey: String) {
        val n = sp(c).getString("portal_name_next", "") ?: ""
        if (n.isEmpty()) return
        sp(c).edit().remove("portal_name_next").apply()
        if (portalName(c, hostKey).isEmpty()) setPortalName(c, hostKey, n)
    }
    /** Is the profile in use set up with an activation code? */
    fun currentActivated(c: Context): Boolean = current(c)?.act == true

    /** For an activated profile, takes its portal address and MAC out of a message before it is shown. */
    fun scrub(c: Context, text: String): String {
        val p = current(c) ?: return text
        if (!p.act) return text
        var s = text
        val m = p.mac.uppercase()
        for (x in listOf(p.portal.trim(), p.host(), m, m.replace(":", "%3A"), m.replace(":", ""))) if (x.isNotBlank()) s = s.replace(x, "...", ignoreCase = true)
        return s
    }

    private fun sp(c: Context) = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)

    private fun newId() = "p" + System.currentTimeMillis().toString(36) + (0..999).random()

    private fun read(c: Context): MutableList<P> {
        val out = ArrayList<P>()
        try {
            val a = JSONArray(Vault.open(sp(c).getString("profiles", "[]")).ifEmpty { "[]" })
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                out.add(P(o.optString("p"), o.optString("m"), o.optString("s"), o.optString("d"), o.optString("id"), o.optString("n"), o.optBoolean("a", false), o.optString("ai"), o.optBoolean("lk", false)))
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun write(c: Context, l: List<P>) {
        val a = JSONArray()
        for (p in l) a.put(JSONObject().put("p", p.portal).put("m", p.mac).put("s", p.serial).put("d", p.devId).put("id", p.id).put("n", p.name).put("a", p.act).put("ai", p.actId).put("lk", p.locked))
        sp(c).edit().putString("profiles", Vault.seal(a.toString())).apply()
    }

    /** Turns "ask for the Parental Password before switching into this profile" on or off. */
    fun setLocked(c: Context, p: P, v: Boolean) {
        val l = ensure(c)
        val i = l.indexOfFirst { it.id == p.id }
        if (i < 0) return
        l[i] = l[i].with(locked = v)
        write(c, l)
    }

    /**
     * One-time upgrade from the old portal list: gives every saved portal a name and id, and copies the existing
     * favorites, group changes and watch lists over so nothing is lost.
     */
    @Synchronized
    private fun ensure(c: Context): MutableList<P> {
        val e = sp(c)
        var l = read(c)
        if (!e.getBoolean("profiles_v2", false)) {
            val cur = Prefs.portal(c)
            if (cur.isNotBlank() && l.none { it.portal == cur && it.mac == Prefs.mac(c) }) l.add(0, P(cur, Prefs.mac(c), Prefs.serial(c), Prefs.devId(c)))
            l = l.map { if (it.id.isBlank()) P(it.portal, it.mac, it.serial, it.devId, newId(), it.host()) else it }.toMutableList()
            val ed = e.edit()
            val favs = e.getStringSet("favs", emptySet()) ?: emptySet()
            val cl = e.getString("cust_l", null)
            val cv = e.getString("cust_v", null)
            val all = e.all
            for (p in l) {
                ed.putStringSet("favs_" + p.id, HashSet(favs))
                if (cl != null) ed.putString("cust_l_" + p.id, cl)
                if (cv != null) ed.putString("cust_v_" + p.id, cv)
                val old = "|" + p.portal.trim().lowercase() + "|" + p.mac.trim().uppercase()
                for ((k, v) in all) if (k.endsWith(old) && v is String) ed.putString(k.removeSuffix(old) + "|pid:" + p.id, v)
            }
            val curP = l.firstOrNull { it.portal == cur && it.mac == Prefs.mac(c) }
            if (curP != null) ed.putString("cur_pid", curP.id)
            ed.putBoolean("profiles_v2", true).apply()
            write(c, l)
        }
        return l
    }

    fun list(c: Context): MutableList<P> = ensure(c)

    /** The profile in use (made from the current connection if there isn't one yet). */
    fun current(c: Context): P? {
        val l = ensure(c)
        val id = sp(c).getString("cur_pid", "") ?: ""
        l.firstOrNull { it.id == id }?.let { return it }
        val m = l.firstOrNull { it.portal == Prefs.portal(c) && it.mac == Prefs.mac(c) }
        if (m != null) { sp(c).edit().putString("cur_pid", m.id).apply(); return m }
        return null
    }

    /** Key that keeps favorites, groups and watch lists separate for each profile. */
    fun scope(c: Context): String = current(c)?.id ?: "default"

    // The unlock is only meant to last within a profile's own locked groups; switching profiles must never carry
    // a leftover "unlocked" flag into a different profile's groups.
    fun setCurrent(c: Context, p: P) { sp(c).edit().putString("cur_pid", p.id).apply(); Parental.unlocked = false }

    /** Saves a successful connection: updates the profile in use, or makes a new one (named after the portal). */
    fun saveConnection(c: Context, portal: String, mac: String, serial: String, devId: String, makeNew: Boolean, name: String = "") {
        val l = ensure(c)
        val cur = if (makeNew) null else current(c)
        if (cur != null) {
            val i = l.indexOfFirst { it.id == cur.id }
            if (i >= 0) l[i] = cur.with(portal = portal, mac = mac, serial = serial, devId = devId, name = name.ifBlank { cur.name })
            write(c, l)
            usePendingPortalName(c, l.getOrNull(i)?.hostKey() ?: "")
        } else {
            val host = portal.removePrefix("http://").removePrefix("https://").trimEnd('/')
            val p = P(portal, mac, serial, devId, newId(), name.ifBlank { host })
            l.add(p)
            write(c, l)
            setCurrent(c, p)
            usePendingPortalName(c, p.hostKey())
        }
    }

    /**
     * Saves a connection made with an activation code: the profile with the same portal and MAC is updated (and
     * marked activated), otherwise a new activated profile is made. It becomes the profile in use.
     */
    fun saveActivated(c: Context, portal: String, mac: String, serial: String, devId: String, name: String, actId: String = "") {
        val l = ensure(c)
        val i = l.indexOfFirst { it.portal.trim().equals(portal.trim(), true) && it.mac.equals(mac, true) && it.act }
        val p = if (i >= 0) l[i].with(serial = serial, devId = devId, name = name.ifBlank { l[i].name }, act = true, actId = actId.ifEmpty { l[i].actId }).also { l[i] = it }
                else P(portal, mac, serial, devId, newId(), name.ifBlank { "Home" }, true, actId).also { l.add(it) }
        write(c, l)
        setCurrent(c, p)
        usePendingPortalName(c, p.hostKey())
    }

    /** A new profile on the same account (same portal and MAC), with its own empty favorites. */
    fun copyFor(c: Context, src: P, name: String): P {
        val l = ensure(c)
        val p = P(src.portal, src.mac, src.serial, src.devId, newId(), name, src.act, src.actId)
        l.add(p)
        write(c, l)
        return p
    }

    fun rename(c: Context, p: P, name: String) {
        val l = ensure(c)
        val i = l.indexOfFirst { it.id == p.id }
        if (i >= 0) { l[i] = l[i].with(name = name); write(c, l) }
    }

    fun remove(c: Context, p: P) {
        write(c, ensure(c).filterNot { it.id == p.id })
        sp(c).edit().remove("favs_" + p.id).remove("cust_l_" + p.id).remove("cust_v_" + p.id).apply()
    }

    fun isCurrent(c: Context, p: P) = p.id == current(c)?.id

    // Kept for older callers: saving a connection the old way updates the profile in use.
    fun add(c: Context, p: P) = saveConnection(c, p.portal, p.mac, p.serial, p.devId, false)
}

/** Per-group customization: hide, lock, rename, merge. scope "l" = live TV, "v" = video on demand. */
class Cust(private val c: Context, val scope: String) {
    val hidden = HashSet<String>()
    /** Provider groups the customer deleted from the list (they can't be erased, so they stay hidden; Reset brings them back). */
    val deleted = HashSet<String>()
    val locked = HashSet<String>()
    val names = HashMap<String, String>()
    val merge = HashMap<String, String>()
    /** Groups the customer made: id ("c...") -> name. */
    val custom = LinkedHashMap<String, String>()
    /** Channels moved to another group: channel id -> group id. */
    val moved = HashMap<String, String>()
    /** Order of the groups in the list (ids); groups not listed keep their place after these. */
    val order = ArrayList<String>()
    /** Order of channels inside a group: group id -> channel ids. */
    val chOrder = HashMap<String, List<String>>()
    /** Groups where duplicate channels (same name) are shown only once. */
    val dedupe = HashSet<String>()
    /** Groups with their own channel numbers: group id -> first number (Renumber Channels). */
    val renum = HashMap<String, Int>()

    init {
        try {
            val o = JSONObject(c.getSharedPreferences("ltn", Context.MODE_PRIVATE).getString("cust_${scope}_" + Profiles.scope(c), "{}") ?: "{}")
            o.optJSONArray("hidden")?.let { for (i in 0 until it.length()) hidden.add(it.optString(i)) }
            o.optJSONArray("deleted")?.let { for (i in 0 until it.length()) deleted.add(it.optString(i)) }
            o.optJSONArray("locked")?.let { for (i in 0 until it.length()) locked.add(it.optString(i)) }
            o.optJSONObject("names")?.let { n -> n.keys().forEach { names[it] = n.optString(it) } }
            o.optJSONObject("merge")?.let { n -> n.keys().forEach { merge[it] = n.optString(it) } }
            o.optJSONArray("custom")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { custom[it.optString("id")] = it.optString("n") } }
            o.optJSONObject("moved")?.let { n -> n.keys().forEach { moved[it] = n.optString(it) } }
            o.optJSONArray("order")?.let { for (i in 0 until it.length()) order.add(it.optString(i)) }
            o.optJSONObject("chOrder")?.let { n -> n.keys().forEach { k -> n.optJSONArray(k)?.let { a -> chOrder[k] = (0 until a.length()).map { a.optString(it) } } } }
            o.optJSONArray("dedupe")?.let { for (i in 0 until it.length()) dedupe.add(it.optString(i)) }
            o.optJSONObject("renum")?.let { n -> n.keys().forEach { k -> n.optInt(k, -1).let { v -> if (v >= 0) renum[k] = v } } }
        } catch (e: Exception) {
        }
    }

    fun save() {
        val o = JSONObject()
        o.put("hidden", JSONArray(hidden.toList()))
        o.put("deleted", JSONArray(deleted.toList()))
        o.put("locked", JSONArray(locked.toList()))
        o.put("names", JSONObject(names as Map<*, *>))
        o.put("merge", JSONObject(merge as Map<*, *>))
        val ca = JSONArray()
        for ((k, v) in custom) ca.put(JSONObject().put("id", k).put("n", v))
        o.put("custom", ca)
        o.put("moved", JSONObject(moved as Map<*, *>))
        o.put("order", JSONArray(order))
        val co = JSONObject()
        for ((k, v) in chOrder) co.put(k, JSONArray(v))
        o.put("chOrder", co)
        o.put("dedupe", JSONArray(dedupe.toList()))
        val rn = JSONObject()
        for ((k, v) in renum) rn.put(k, v)
        o.put("renum", rn)
        c.getSharedPreferences("ltn", Context.MODE_PRIVATE).edit().putString("cust_${scope}_" + Profiles.scope(c), o.toString()).apply()
        Num.ver++
    }

    /** The group a group finally shows in (follows merges, e.g. A into B into C). */
    fun eff(id: String): String {
        var g = id
        repeat(10) { val n = merge[g] ?: return g; if (n == id) return g; g = n }
        return g
    }

    /** The group a channel shows in: where it was moved to, otherwise its own (merged) group. */
    fun groupOf(ch: Channel): String = moved[ch.id]?.let { eff(it) } ?: eff(ch.genreId)

    /** Groups shown in the list, in the customer's order: their own groups and the provider's (not hidden or merged). */
    fun visibleGroups(gs: List<Genre>, withHidden: Boolean = false): List<Genre> {
        val all = custom.map { Genre(it.key, it.value) } +
            gs.filter { !merge.containsKey(it.id) && (withHidden || !hidden.contains(it.id)) }.map { Genre(it.id, name(it.id, it.title)) }
        val pos = order.withIndex().associate { it.value to it.index }
        return all.withIndex().sortedBy { pos[it.value.id] ?: (order.size + it.index) }.map { it.value }
    }

    /** Applies the channel order and the duplicate removal of one group. */
    fun arrange(gid: String, list: List<Channel>): List<Channel> {
        var l = list
        if (dedupe.contains(gid)) l = l.distinctBy { norm(it.name) }
        val ord = chOrder[gid]
        if (ord != null && ord.isNotEmpty()) {
            val p = ord.withIndex().associate { it.value to it.index }
            l = l.withIndex().sortedBy { p[it.value.id] ?: (ord.size + it.index) }.map { it.value }
        }
        return l
    }

    fun deleteGroup(id: String) {
        custom.remove(id); order.remove(id); chOrder.remove(id); dedupe.remove(id); renum.remove(id)
        moved.entries.removeAll { it.value == id }
        merge.entries.removeAll { it.value == id }
    }
    fun name(id: String, def: String): String = names[id] ?: def
    fun isHidden(id: String) = hidden.contains(id) || hidden.contains(eff(id))
    /** The portal's adult categories (Live TV): always locked, like on a MAG box. */
    private val censored: Set<String> = if (scope == "l") Prefs.censored(c) else emptySet()
    fun isLocked(id: String) = locked.contains(id) || locked.contains(eff(id)) || censored.contains(id) || censored.contains(eff(id))
    /** True if a locked group is currently closed. */
    fun closed(id: String) = isLocked(id) && groupPin.isNotEmpty() && !Parental.unlocked
    /** Read once per list build (closed() runs for every channel; reading settings each time made scrolling lag). */
    private val groupPin: String by lazy { Parental.groupPin(c) }

    companion object {
        /** Same channel name, ignoring capitals, spaces and punctuation ("CTV HD" = "ctv-hd"). */
        fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "")

        /** Check-box list of groups to lock behind the parental password. [back] is where the remote's Back key returns to. */
        fun pickLocks(act: androidx.appcompat.app.AppCompatActivity, scope: String, back: (() -> Unit)? = null) {
            if (!Parental.has(act)) {
                Toast.makeText(act, "Set a parental password first", Toast.LENGTH_LONG).show()
                return
            }
            fun show(all: List<Genre>) {
                val cu = Cust(act, scope)
                // Movie & Series: your own groups can be locked too.
                val gs = if (scope == "v") cu.custom.map { Genre(it.key, it.value) } + all else all
                val checked = BooleanArray(gs.size) { cu.locked.contains(gs[it].id) }
                val d = TvDialog(act).bordered()
                    .setTitle(if (scope == "l") "Lock Live TV Groups" else "Lock Movie & Series Groups")
                    .setMultiChoiceItems(gs.map { it.title }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
                    .setPositiveButton("Save") { _, _ ->
                        val c2 = Cust(act, scope)
                        for (i in gs.indices) { if (checked[i]) c2.locked.add(gs[i].id) else c2.locked.remove(gs[i].id) }
                        c2.save()
                        Parental.unlocked = false
                        done(act)
                    }
                    .setNegativeButton("Cancel", null)
                if (back != null) d.setOnCancelListener { back() }
                d.show()
            }
            if (scope == "l") show(Store.genres)
            else if (Store.vodCats.isNotEmpty()) show(Store.vodCats)
            else {
                Toast.makeText(act, "Loading...", Toast.LENGTH_SHORT).show()
                act.lifecycleScope.launch {
                    val l = withContext(Dispatchers.IO) { try { Store.api?.vodCategories() } catch (e: Exception) { null } }
                    if (l != null) { Store.vodCats = l; show(l) } else Toast.makeText(act, "Could not load groups", Toast.LENGTH_SHORT).show()
                }
            }
        }

        /** Opens the "Customize groups" dialogs from Settings. [back] is where the remote's Back key returns to. */
        fun manage(act: androidx.appcompat.app.AppCompatActivity, back: (() -> Unit)? = null) {
            val d = TvDialog(act).bordered()
                .setTitle("Customize Groups")
                .setItems(arrayOf("Live TV Groups", "Movie & Series Groups")) { _, w ->
                    if (w == 0) liveMenu(act, back) else vodMenu(act, back)
                }
            if (back != null) d.setOnCancelListener { back() }
            d.show()
        }

        // ====================== Movie & Series groups: order, hide, delete ======================

        /** The provider's movie groups (loaded once, then kept), for the screens below. */
        private fun vodCatsThen(act: androidx.appcompat.app.AppCompatActivity, then: (List<Genre>) -> Unit) {
            val have = Store.vodCats
            if (have.isNotEmpty()) { then(have); return }
            Toast.makeText(act, "Loading...", Toast.LENGTH_SHORT).show()
            act.lifecycleScope.launch {
                val l = withContext(Dispatchers.IO) { try { Store.api?.vodCategories() } catch (e: Exception) { null } }
                if (l != null) { Store.vodCats = l; then(l) }
                else Toast.makeText(act, "Could not load groups", Toast.LENGTH_SHORT).show()
            }
        }

        private fun vodMenu(act: androidx.appcompat.app.AppCompatActivity, back: (() -> Unit)? = null) {
            val items = arrayOf(
                "Reorder Groups",
                "Edit Groups   (Rename, Hide, Lock & Delete)",
                "Reset All Groups   (Undo All Changes)"
            )
            val d = TvDialog(act).bordered()
                .setTitle("Movie & Series Groups")
                .setItems(items) { _, w ->
                    when (w) {
                        0 -> vodCatsThen(act) { cats ->
                            val cu = Cust(act, "v")
                            reorder(act, "Reorder Groups", cu.visibleGroups(cats).map { it.id to it.title }.toMutableList(), { vodMenu(act, back) }) { ids ->
                                val c2 = Cust(act, "v"); c2.order.clear(); c2.order.addAll(ids); c2.save(); done(act); vodMenu(act, back)
                            }
                        }
                        1 -> vodCatsThen(act) { cats ->
                            val cu = Cust(act, "v")
                            list(act, "v", cats.filter { !cu.deleted.contains(it.id) })
                        }
                        2 -> TvDialog(act).setTitle("Reset All Groups?")
                            .setMessage("Renames, hidden and deleted groups and the order go back to how the provider has them. Locked groups stay locked.")
                            .setPositiveButton("Reset") { _, _ ->
                                val c2 = Cust(act, "v")
                                c2.hidden.clear(); c2.deleted.clear(); c2.names.clear(); c2.order.clear()
                                c2.save(); done(act)
                                Toast.makeText(act, "Groups reset", Toast.LENGTH_SHORT).show()
                            }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
                .setNegativeButton("Close") { _, _ -> back?.invoke() }
            d.setOnCancelListener { back?.invoke() }
            d.show()
        }

        // ====================== Live TV groups: simple menu ======================

        private fun liveMenu(act: androidx.appcompat.app.AppCompatActivity, back: (() -> Unit)? = null) {
            val items = arrayOf(
                "New Group",
                "Merge Groups   (Combine Into One)",
                "Move Channels   (To Another Group)",
                "Reorder Groups",
                "Reorder Channels   (In a Group)",
                "Renumber Channels   (Start a Group From Any Number)",
                "Edit Groups   (Rename, Hide, Lock, Duplicates & Delete)",
                "Reset All Groups   (Undo All Changes)"
            )
            val d = TvDialog(act).bordered()
                .setTitle("Live TV Groups")
                .setItems(items) { _, w ->
                    when (w) {
                        0 -> askText(act, "New Group Name", "") { n -> createGroup(act, n, true) }
                        1 -> combine(act)
                        2 -> pickGroup(act, "Move Channels From", false, true) { src -> moveChannels(act, src) }
                        3 -> {
                            val cu = Cust(act, "l")
                            reorder(act, "Reorder Groups", cu.visibleGroups(Store.genres).map { it.id to it.title }.toMutableList()) { ids ->
                                val c2 = Cust(act, "l"); c2.order.clear(); c2.order.addAll(ids); c2.save(); done(act); liveMenu(act, back)
                            }
                        }
                        4 -> pickGroup(act, "Reorder Channels In", false, false) { g ->
                            val cu = Cust(act, "l")
                            val chs = cu.arrange(g, Store.channels.filter { cu.groupOf(it) == g })
                            reorder(act, "Reorder Channels", chs.map { it.id to (Num.of(act, it).toString() + "   " + it.name) }.toMutableList()) { ids ->
                                val c2 = Cust(act, "l"); c2.chOrder[g] = ids; c2.save(); done(act); liveMenu(act, back)
                            }
                        }
                        5 -> pickGroup(act, "Renumber Channels In", false, false) { g -> renumber(act, g) }
                        6 -> {
                            val cu = Cust(act, "l")
                            list(act, "l", cu.custom.map { Genre(it.key, it.value) } + Store.genres)
                        }
                        7 -> TvDialog(act).setTitle("Reset All Groups?")
                            .setMessage("Your own groups, moved channels, merges, renames, hidden groups, channel numbers and the order go back to how the provider has them. Locked groups stay locked.")
                            .setPositiveButton("Reset") { _, _ ->
                                val c2 = Cust(act, "l")
                                c2.hidden.clear(); c2.names.clear(); c2.merge.clear(); c2.custom.clear(); c2.moved.clear()
                                c2.order.clear(); c2.chOrder.clear(); c2.dedupe.clear(); c2.renum.clear()
                                c2.save(); done(act)
                                Toast.makeText(act, "Groups reset", Toast.LENGTH_SHORT).show()
                            }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
                .setNegativeButton("Close") { _, _ -> back?.invoke() }
            d.setOnCancelListener { back?.invoke() }
            d.show()
        }

        /**
         * Gives a group its own channel numbers: the first channel gets the start number, the rest follow in the
         * group's order (and keep following it when the group is reordered or channels are moved in).
         */
        private fun renumber(act: androidx.appcompat.app.AppCompatActivity, g: String) {
            val cu = Cust(act, "l")
            val chs = cu.arrange(g, Store.channels.filter { !it.vod && cu.groupOf(it) == g })
            if (chs.isEmpty()) { Toast.makeText(act, "No channels in that group", Toast.LENGTH_SHORT).show(); liveMenu(act); return }
            val gName = cu.visibleGroups(Store.genres, true).firstOrNull { it.id == g }?.title ?: ""
            val cur = cu.renum[g]
            val e = EditText(act)
            e.inputType = android.text.InputType.TYPE_CLASS_NUMBER
            e.setSingleLine(true)
            e.hint = "Start Number"
            if (cur != null) e.setText(cur.toString())
            val b = TvDialog(act)
                .setTitle("Renumber " + gName)
                .setMessage(chs.size.toString() + " channels. The first gets this number, the rest follow in the group's order." +
                    (if (cur != null) "\nNow: " + cur + " to " + (cur + chs.size - 1) else ""))
                .setView(e)
                .setPositiveButton("Renumber") { _, _ ->
                    val start = e.text.toString().trim().toIntOrNull()
                    if (start == null || start < 1 || start > 99999 - chs.size) {
                        Toast.makeText(act, "Enter a number from 1 to " + (99999 - chs.size), Toast.LENGTH_LONG).show()
                        renumber(act, g)
                        return@setPositiveButton
                    }
                    val end = start + chs.size - 1
                    val mine = chs.map { it.id }.toHashSet()
                    // Other visible channels already showing a number in this range.
                    val clash = Store.channels.filter { ch ->
                        !ch.vod && ch.id !in mine && !cu.isHidden(cu.groupOf(ch)) && Num.of(act, ch) in start..end
                    }.sortedBy { Num.of(act, it) }
                    val save = {
                        val c2 = Cust(act, "l"); c2.renum[g] = start; c2.save(); done(act)
                        Toast.makeText(act, gName + ": channels " + start + " to " + end, Toast.LENGTH_SHORT).show()
                        liveMenu(act)
                    }
                    if (clash.isEmpty()) save()
                    else TvDialog(act)
                        .setTitle("Numbers Already Used")
                        .setMessage(clash.size.toString() + " other channel(s) already use numbers from " + start + " to " + end +
                            ", for example " + Num.of(act, clash[0]) + "   " + clash[0].name + ".\n\n" +
                            "Both will show the number, with (Custom) beside yours. Typing a shared number asks which channel you want.")
                        .setPositiveButton("Renumber Anyway") { _, _ -> save() }
                        .setNegativeButton("Change Number") { _, _ -> renumber(act, g) }
                        .show()
                }
                .setNegativeButton("Cancel") { _, _ -> liveMenu(act) }
            if (cur != null) b.setNeutralButton("Original Numbers") { _, _ ->
                val c2 = Cust(act, "l"); c2.renum.remove(g); c2.save(); done(act)
                Toast.makeText(act, gName + ": provider's numbers back", Toast.LENGTH_SHORT).show()
                liveMenu(act)
            }
            val d = b.create()
            d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            d.show()
        }

        private fun askText(act: androidx.appcompat.app.AppCompatActivity, title: String, def: String, ok: (String) -> Unit) {
            val e = EditText(act)
            e.setText(def)
            e.setSingleLine(true)
            TvDialog(act).setTitle(title).setView(e)
                .setPositiveButton("OK") { _, _ -> val v = e.text.toString().trim(); if (v.isNotEmpty()) ok(v) }
                .setNegativeButton("Cancel", null).show()
        }

        private fun createGroup(act: androidx.appcompat.app.AppCompatActivity, name: String, offerFill: Boolean): String {
            val c2 = Cust(act, "l")
            val id = "c" + System.currentTimeMillis()
            c2.custom[id] = name
            // New groups go to the top of the list.
            val cur = c2.visibleGroups(Store.genres).map { it.id }.filter { it != id }
            c2.order.clear(); c2.order.add(id); c2.order.addAll(cur)
            c2.save(); done(act)
            if (offerFill) {
                TvDialog(act).setTitle("\"$name\" created")
                    .setMessage("Add channels to it now?")
                    .setPositiveButton("Add channels") { _, _ ->
                        pickGroup(act, "Take channels FROM which group?", false, true) { src -> moveChannels(act, src, id) }
                    }
                    .setNegativeButton("Later") { _, _ -> liveMenu(act) }
                    .show()
            }
            return id
        }

        /** Pick one group. allChannels adds "All channels" at the top; withNew adds "New group...". */
        private fun pickGroup(act: androidx.appcompat.app.AppCompatActivity, title: String, withNew: Boolean, allChannels: Boolean,
                              exclude: Set<String> = emptySet(), onPick: (String) -> Unit) {
            val cu = Cust(act, "l")
            val gs = cu.visibleGroups(Store.genres, true).filter { !exclude.contains(it.id) }
            val ids = ArrayList<String>(); val labels = ArrayList<String>()
            if (withNew) { ids.add("+new"); labels.add("New Group") }
            if (allChannels) { ids.add("all"); labels.add("All Channels") }
            for (g in gs) { ids.add(g.id); labels.add(g.title + (if (cu.hidden.contains(g.id)) "   (Hidden)" else "") + (if (cu.custom.containsKey(g.id))  "   (Custom)" else "")) }
            TvDialog(act).bordered().setTitle(title)
                .setItems(labels.toTypedArray()) { _, w ->
                    if (ids[w] == "+new") askText(act, "New Group Name", "") { n -> onPick(createGroup(act, n, false)) }
                    else onPick(ids[w])
                }
                .setNegativeButton("Cancel") { _, _ -> liveMenu(act) }
                .show()
        }

        private fun moveChannels(act: androidx.appcompat.app.AppCompatActivity, src: String, dest: String? = null) {
            val cu = Cust(act, "l")
            val chs = if (src == "all") Store.channels else cu.arrange(src, Store.channels.filter { cu.groupOf(it) == src })
            if (chs.isEmpty()) { Toast.makeText(act, "No channels in that group", Toast.LENGTH_SHORT).show(); return }
            val checked = BooleanArray(chs.size)
            TvDialog(act).bordered().setTitle("Select Channels to Move")
                .setMultiChoiceItems(chs.map { Num.of(act, it).toString() + "   " + it.name }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
                .setPositiveButton("Next") { _, _ ->
                    val pick = chs.filterIndexed { i, _ -> checked[i] }
                    if (pick.isEmpty()) { Toast.makeText(act, "No channels ticked", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                    val put = { to: String ->
                        val c2 = Cust(act, "l")
                        for (ch in pick) { if (c2.eff(ch.genreId) == to) c2.moved.remove(ch.id) else c2.moved[ch.id] = to }
                        c2.save(); done(act)
                        Toast.makeText(act, pick.size.toString() + " channel(s) moved", Toast.LENGTH_SHORT).show()
                        liveMenu(act)
                    }
                    if (dest != null) put(dest)
                    else pickGroup(act, "Move them TO which group?", true, false, setOf(src)) { to -> put(to) }
                }
                .setNegativeButton("Cancel") { _, _ -> liveMenu(act) }
                .show()
        }

        private fun combine(act: androidx.appcompat.app.AppCompatActivity) {
            val cu = Cust(act, "l")
            val gs = cu.visibleGroups(Store.genres, true)
            val checked = BooleanArray(gs.size)
            TvDialog(act).bordered().setTitle("Select Groups to Merge")
                .setMultiChoiceItems(gs.map { it.title }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
                .setPositiveButton("Next") { _, _ ->
                    val sel = gs.filterIndexed { i, _ -> checked[i] }
                    if (sel.size < 2) { Toast.makeText(act, "Tick at least 2 groups", Toast.LENGTH_LONG).show(); return@setPositiveButton }
                    val names = (sel.map { it.title } + "\u2795  A new group...").toTypedArray()
                    TvDialog(act).bordered().setTitle("Merge Into")
                        .setItems(names) { _, k ->
                            val finish = { target: String ->
                                val c2 = Cust(act, "l")
                                for (g in sel) {
                                    if (g.id == target) continue
                                    if (c2.custom.containsKey(g.id)) {
                                        // One of your own groups: its channels move over, then it's removed.
                                        for (e in c2.moved.entries) if (e.value == g.id) e.setValue(target)
                                        c2.deleteGroup(g.id)
                                    } else c2.merge[g.id] = target
                                }
                                c2.save(); done(act)
                                TvDialog(act).setTitle("Groups Merged")
                                    .setMessage("Remove duplicate channels (same name) in the combined group?")
                                    .setPositiveButton("Remove Duplicates") { _, _ ->
                                        val c3 = Cust(act, "l"); c3.dedupe.add(target); c3.save(); done(act); liveMenu(act)
                                    }
                                    .setNegativeButton("Keep all") { _, _ -> liveMenu(act) }
                                    .show()
                            }
                            if (k < sel.size) finish(sel[k].id)
                            else askText(act, "New Group Name", "") { n -> finish(createGroup(act, n, false)) }
                        }
                        .setNegativeButton("Cancel") { _, _ -> liveMenu(act) }
                        .show()
                }
                .setNegativeButton("Cancel") { _, _ -> liveMenu(act) }
                .show()
        }

        /**
         * Rearrange a list with the remote: OK picks an item up (shown with arrows), Up/Down moves it,
         * OK puts it down. Save keeps the new order.
         */
        private fun reorder(act: androidx.appcompat.app.AppCompatActivity, title: String, items: MutableList<Pair<String, String>>,
                            back: () -> Unit = { liveMenu(act) }, onSave: (List<String>) -> Unit) {
            if (items.isEmpty()) { Toast.makeText(act, "Nothing to rearrange", Toast.LENGTH_SHORT).show(); return }
            var grabbed = -1
            val lv = android.widget.ListView(act)
            val ad = object : android.widget.BaseAdapter() {
                override fun getCount() = items.size
                override fun getItem(p: Int) = items[p]
                override fun getItemId(p: Int) = p.toLong()
                override fun getView(p: Int, cv: android.view.View?, parent: android.view.ViewGroup?): android.view.View {
                    val v = (cv ?: android.view.LayoutInflater.from(act).inflate(android.R.layout.simple_list_item_1, parent, false)) as TextView
                    v.text = (if (p == grabbed) "\u25B2\u25BC   " else "        ") + items[p].second
                    v.setTypeface(null, if (p == grabbed) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    return v
                }
            }
            lv.adapter = ad
            lv.setOnItemClickListener { _, _, p, _ -> grabbed = if (grabbed == p) -1 else p; ad.notifyDataSetChanged() }
            lv.setOnKeyListener { _, code, ev ->
                if (grabbed >= 0 && (code == android.view.KeyEvent.KEYCODE_DPAD_UP || code == android.view.KeyEvent.KEYCODE_DPAD_DOWN)) {
                    if (ev.action == android.view.KeyEvent.ACTION_DOWN) {
                        val to = grabbed + if (code == android.view.KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                        if (to in items.indices) {
                            java.util.Collections.swap(items, grabbed, to)
                            grabbed = to
                            ad.notifyDataSetChanged()
                            lv.setSelection(to)
                        }
                    }
                    true
                } else false
            }
            val box = android.widget.LinearLayout(act)
            box.orientation = android.widget.LinearLayout.VERTICAL
            val hint = TextView(act)
            hint.text = "OK on an item to pick it up, Up/Down to move it, OK again to put it down."
            hint.setPadding(act.dp(20), act.dp(8), act.dp(20), act.dp(8))
            box.addView(hint)
            box.addView(lv, android.widget.LinearLayout.LayoutParams(-1, act.dp(380)))
            TvDialog(act).setTitle(title).setView(box)
                .setPositiveButton("Save") { _, _ -> onSave(items.map { it.first }) }
                .setNegativeButton("Cancel") { _, _ -> back() }
                .show()
            lv.requestFocus()
        }

        // ====================== Edit one group ======================

        private fun list(act: androidx.appcompat.app.AppCompatActivity, scope: String, gs: List<Genre>) {
            val cu = Cust(act, scope)
            val labels = gs.map { g ->
                var s = cu.name(g.id, g.title)
                if (cu.hidden.contains(g.id)) s += "   (Hidden)"
                if (cu.locked.contains(g.id)) s += "   [locked]"
                val m = cu.merge[g.id]
                if (m != null) s += "   -> merged into " + (gs.firstOrNull { it.id == m }?.title ?: m)
                s
            }
            TvDialog(act).bordered()
                .setTitle(if (scope == "l") "Live TV Groups" else "Movie & Series Groups")
                .setItems(labels.toTypedArray()) { _, w -> options(act, scope, gs, gs[w]) }
                .setNegativeButton("Close", null)
                .show()
        }

        private fun options(act: androidx.appcompat.app.AppCompatActivity, scope: String, gs: List<Genre>, g: Genre) {
            val cu = Cust(act, scope)
            val labels = ArrayList<String>()
            val acts = ArrayList<() -> Unit>()
            labels.add(if (cu.hidden.contains(g.id)) "Show Group" else "Hide Group")
            acts.add { if (!cu.hidden.remove(g.id)) cu.hidden.add(g.id) }
            labels.add(if (cu.locked.contains(g.id)) "Unlock Group" else "Lock Group   (Parental Password)")
            acts.add {
                if (!Parental.has(act)) Toast.makeText(act, "Set a parental password first (Settings)", Toast.LENGTH_LONG).show()
                else if (cu.locked.contains(g.id)) {
                    // Unlocking needs the password, so the lock can't be bypassed from Customize groups.
                    Parental.ask(act, false) {
                        val c2 = Cust(act, scope)
                        c2.locked.remove(g.id)
                        c2.save(); done(act); relist(act, scope, gs)
                    }
                } else cu.locked.add(g.id)
            }
            labels.add("Rename")
            acts.add {
                val e = EditText(act)
                e.setText(cu.custom[g.id] ?: cu.name(g.id, g.title))
                TvDialog(act).setTitle("Rename Group").setView(e)
                    .setPositiveButton("Save") { _, _ ->
                        val v = e.text.toString().trim()
                        val c2 = Cust(act, scope)
                        if (c2.custom.containsKey(g.id)) { if (v.isNotEmpty()) c2.custom[g.id] = v }
                        else if (v.isEmpty() || v == g.title) c2.names.remove(g.id) else c2.names[g.id] = v
                        c2.save(); done(act)
                    }
                    .setNegativeButton("Cancel", null).show()
            }
            if (scope == "l") {
                labels.add(if (cu.dedupe.contains(g.id)) "Show Duplicates" else "Remove Duplicates   (Same Name)")
                acts.add { if (!cu.dedupe.remove(g.id)) cu.dedupe.add(g.id) }
            }
            if (scope == "v" && !cu.custom.containsKey(g.id)) {
                labels.add("Delete Group   (Removes It From the List)")
                acts.add {
                    TvDialog(act).setTitle("Delete \"" + cu.name(g.id, g.title) + "\"?")
                        .setMessage("It is taken out of your list. Reset All Groups brings it back.")
                        .setPositiveButton("Delete") { _, _ ->
                            val c2 = Cust(act, scope); c2.hidden.add(g.id); c2.deleted.add(g.id)
                            c2.save(); done(act); relist(act, scope, gs)
                        }
                        .setNegativeButton("Cancel", null).show()
                }
            }
            if (cu.custom.containsKey(g.id)) {
                val what = if (scope == "l") "channels" else "movies"
                labels.add("Delete Group   (" + what.replaceFirstChar { it.uppercase() } + " Go Back to Their Groups)")
                acts.add {
                    TvDialog(act).setTitle("Delete \"" + cu.name(g.id, g.title) + "\"?")
                        .setMessage("Its $what go back to their original groups.")
                        .setPositiveButton("Delete") { _, _ ->
                            val c2 = Cust(act, scope); c2.deleteGroup(g.id)
                            c2.save(); done(act); relist(act, scope, gs)
                        }
                        .setNegativeButton("Cancel", null).show()
                }
            }
            if (scope == "l" && !cu.custom.containsKey(g.id)) {
                if (cu.merge.containsKey(g.id)) {
                    labels.add("Unmerge Group"); acts.add { cu.merge.remove(g.id) }
                } else {
                    labels.add("Merge Into")
                    acts.add {
                        val others = gs.filter { it.id != g.id && !cu.merge.containsKey(it.id) }
                        TvDialog(act).bordered().setTitle("Merge " + g.title + " Into")
                            .setItems(others.map { cu.name(it.id, it.title) }.toTypedArray()) { _, k ->
                                val c2 = Cust(act, scope)
                                c2.merge[g.id] = others[k].id
                                c2.save(); done(act)
                            }.show()
                    }
                }
            }
            labels.add("Reset Group")
            acts.add {
                cu.hidden.remove(g.id); cu.names.remove(g.id); cu.merge.remove(g.id)
                if (cu.locked.contains(g.id) && Parental.has(act)) {
                    Parental.ask(act, false) {
                        val c2 = Cust(act, scope)
                        c2.locked.remove(g.id)
                        c2.save(); done(act); relist(act, scope, gs)
                    }
                } else cu.locked.remove(g.id)
            }
            // Same order every time: name, show/hide, lock, combine, duplicates, then delete and reset last.
            val rank = { l: String ->
                when {
                    l.startsWith("Rename") -> 0
                    l.startsWith("Hide") || l.startsWith("Show Group") -> 1
                    l.startsWith("Lock") || l.startsWith("Unlock") -> 2
                    l.startsWith("Merge") || l.startsWith("Unmerge") -> 3
                    l.contains("Duplicates") -> 4
                    l.startsWith("Delete") -> 5
                    else -> 6
                }
            }
            val ord = labels.indices.sortedBy { rank(labels[it]) }
            val labelsS = ord.map { labels[it] }
            val actsS = ord.map { acts[it] }
            TvDialog(act).bordered()
                .setTitle(g.title)
                .setItems(labelsS.toTypedArray()) { _, w ->
                    actsS[w]()
                    if (labelsS[w].startsWith("Delete Group")) return@setItems // it asks first, then saves and relists itself
                    cu.save()
                    done(act)
                    relist(act, scope, gs)
                }
                .show()
        }

        /** Shows the group list again, rebuilt so new or deleted groups of your own appear correctly. */
        private fun relist(act: androidx.appcompat.app.AppCompatActivity, scope: String, gs: List<Genre>) {
            if (scope == "l") list(act, "l", Cust(act, "l").custom.map { Genre(it.key, it.value) } + Store.genres)
            else { val cd = Cust(act, scope); list(act, scope, Store.vodCats.filter { !cd.deleted.contains(it.id) }) }
        }

        private fun done(act: androidx.appcompat.app.AppCompatActivity) {
            if (act is MainActivity) act.reloadList()
        }
    }
}


/**
 * Crash log: if the app ever crashes, what happened is saved to a file. Settings > "Last crash report" shows it,
 * so a photo of that screen tells exactly where the problem is instead of guessing.
 */
object CrashLog {
    @Volatile private var installed = false

    fun install(c: Context) {
        if (installed) return
        installed = true
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                val ver = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName } catch (x: Exception) { "?" }
                val txt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "   v" + ver +
                    "   thread " + t.name + "\n" + sw.toString().take(6000)
                java.io.File(app.filesDir, "crash.txt").writeText(txt)
            } catch (x: Exception) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    /** The app's own crash report if it is new (not shown yet, from the last day); marks it as shown. */
    fun unseen(c: Context): String? = try {
        val f = java.io.File(c.filesDir, "crash.txt")
        val sp = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)
        val m = if (f.exists()) f.lastModified() else 0L
        if (m == 0L || m <= sp.getLong("crash_seen", 0L) || System.currentTimeMillis() - m > 24 * 3600 * 1000L) null
        else { sp.edit().putLong("crash_seen", m).apply(); f.readText() }
    } catch (e: Exception) { null }

    fun last(c: Context): String? {
        val own = try {
            val f = java.io.File(c.filesDir, "crash.txt")
            if (f.exists()) f.readText() else null
        } catch (e: Exception) { null }
        val sys = exits(c)
        return when {
            own != null && sys != null -> own + "\n\n" + sys
            else -> own ?: sys
        }
    }

    /**
     * Android 11+ keeps a record of why it closed the app (frozen, out of memory, video decoder crash...), even when
     * the app had no chance to write anything itself. The last few unusual ones, from the past 3 days.
     */
    private fun exits(c: Context): String? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        return try {
            val am = c.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val cleared = c.getSharedPreferences("ltn", Context.MODE_PRIVATE).getLong("crash_cleared", 0L)
            val since = maxOf(System.currentTimeMillis() - 3 * 24 * 3600 * 1000L, cleared)
            val normal = setOf(1, 10, 11) // closed by the app itself, or by the user
            val list = am.getHistoricalProcessExitReasons(c.packageName, 0, 10)
                .filter { it.timestamp >= since && it.reason !in normal }.take(3)
            if (list.isEmpty()) return null
            val names = mapOf(0 to "Unknown", 2 to "Stopped by Android (signal)", 3 to "Out of memory", 4 to "App crash",
                5 to "Video/system library crash (native)", 6 to "Frozen (not responding)", 7 to "Failed to start",
                9 to "Used too much battery/CPU", 12 to "A service it needed stopped", 13 to "Other", 14 to "Frozen by Android")
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            val sb = StringBuilder("Closed by Android (system record):")
            for (x in list) {
                sb.append("\n\n").append(fmt.format(Date(x.timestamp))).append("   ").append(names[x.reason] ?: ("Reason " + x.reason))
                if (!x.description.isNullOrBlank()) sb.append("\n").append(x.description)
                sb.append("\nMemory in use: ").append(x.pss / 1024).append(" MB")
                if (x.reason == 6) {
                    // What the app was busy with when it froze (start of Android's report).
                    val tr = try { x.traceInputStream?.bufferedReader()?.use { r -> r.readText() } } catch (e: Exception) { null }
                    if (!tr.isNullOrBlank()) {
                        val main = tr.indexOf("\"main\"").let { if (it >= 0) tr.substring(it) else tr }
                        sb.append("\n").append(main.take(2500))
                    }
                }
            }
            sb.toString()
        } catch (e: Exception) { null }
    }

    fun clear(c: Context) {
        try { java.io.File(c.filesDir, "crash.txt").delete() } catch (e: Exception) { }
        c.getSharedPreferences("ltn", Context.MODE_PRIVATE).edit().putLong("crash_cleared", System.currentTimeMillis()).apply()
    }
}
