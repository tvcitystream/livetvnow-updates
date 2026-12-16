package com.livetvnow.player

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** Minimal Stalker / MAG middleware client. */
class Stalker(portalInput: String, val mac: String, serialIn: String = "", deviceIdIn: String = "", private val knownLoad: String = "") {
    companion object {
        private fun idHash(alg: String, s: String): String =
            MessageDigest.getInstance(alg).digest(s.toByteArray()).joinToString("") { "%02X".format(it) }
        /** The serial the app uses when none is typed in (made from the MAC, like STBEmu). */
        fun autoSerial(mac: String): String = idHash("MD5", mac).take(13)
        /** Serial for new profiles: 6 digits + N + 6 digits (MAG box style), always the same for the same MAC. */
        fun magSerial(mac: String): String {
            val n = java.math.BigInteger(1, java.security.MessageDigest.getInstance("MD5").digest(("sn13:" + mac.uppercase()).toByteArray()))
                .mod(java.math.BigInteger.valueOf(1_000_000_000_000L)).toString().padStart(12, '0')
            return n.substring(0, 6) + "N" + n.substring(6)
        }
        /** 8-digit numbers-only serial (STBEmu style) for new profiles; always the same for the same MAC. */
        fun numericSerial(mac: String): String =
            java.math.BigInteger(1, java.security.MessageDigest.getInstance("MD5").digest(("sn8:" + mac.uppercase()).toByteArray()))
                .mod(java.math.BigInteger.valueOf(100_000_000L)).toString().padStart(8, '0')
        fun autoDeviceId(mac: String): String = idHash("SHA-256", mac)
        /** Box model sent to the portal (chosen in Settings). MAG250 = what the app has always sent. */
        @Volatile var model = "MAG250"
        val MODELS = listOf("MAG250", "MAG254", "MAG256", "MAG270", "MAG322", "MAG324", "MAG349", "MAG351", "MAG420", "MAG424", "MAG520", "MAG524")
        /** Device name sent when opening videos: the MAG200 name STBEmu and OTT Navigator use for videos (seen in both apps). */
        const val STREAM_UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

        /** Headers a MAG box sends when it opens a video; some movie servers refuse requests without them. */
        fun streamHeaders(mac: String): Map<String, String> = mapOf(
            "X-User-Agent" to "Model: $model; Link: WiFi",
            "Cookie" to "mac=$mac; stb_lang=en; timezone=America/Toronto"
        )
        /** STBEmu's box description in get_profile (from the IPGuys capture). */
        const val EMU_VER = "ImageDescription: 2.20.02-pub-424; ImageDate: Fri May 8 15:39:55 UTC 2020; PORTAL version: 5.1.0; API Version: JS API version: 343; STB API version: 146; Player Engine version: 0x588"
        const val UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG250 stbapp ver: 4 rev: 2116 Mobile Safari/533.3"
    }

    private var base: String
    var origin: String
        private set
    private var resolved = false
    private var loadUrl = ""
    private var token = ""
    @Volatile private var connected = false
    /** The portal address that worked, so the next login goes straight to it (saved by the login screen). */
    val workingLoad: String get() = if (connected) loadUrl else ""
    @Volatile var lastRaw = ""
    @Volatile var lastVodCmd = ""
    /** Exactly what the portal answered for the link being played (shown when a video won't start). */
    @Volatile var lastLinkRaw = ""
    /** The file record's own direct address (http://...), tried as a fallback when the signed link won't play. */
    @Volatile var recDirect = ""
    /** Serial number and device ID sent to the portal (typed in, or made from the MAC like STBEmu does). */
    val sn: String
    val devId: String

    init {
        var p = portalInput.trim()
        if (!p.startsWith("http://") && !p.startsWith("https://")) p = "http://$p"
        base = p.trimEnd('/')
        val u = URL(p)
        origin = "${u.protocol}://${u.authority}"
        sn = if (serialIn.isNotBlank()) serialIn.trim() else autoSerial(mac)
        // Blank unless the customer enters one, as STBEmu does (an invented ID made portals ask to re-register the box).
        devId = deviceIdIn.trim()
    }

    private fun hash(alg: String, s: String): String =
        MessageDigest.getInstance(alg).digest(s.toByteArray()).joinToString("") { "%02X".format(it) }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun candidates(): List<String> {
        if (base.endsWith(".php")) return listOf(base)
        var path = URL(base).path.trimEnd('/')
        if (path.endsWith("/c")) path = path.removeSuffix("/c")
        val out = LinkedHashSet<String>()
        out.add("$origin$path/server/load.php")
        out.add("$origin$path/portal.php")
        out.add("$origin$path/stalker_portal/server/load.php")
        out.add("$origin/stalker_portal/server/load.php")
        out.add("$origin/server/load.php")
        out.add("$origin/portal.php")
        out.add("$origin$path/c/server/load.php")
        out.add("$origin/load.php")
        out.add("$origin/c/load.php")
        out.add("$origin/c/portal.php")
        out.add("$origin/stb/server/load.php")
        out.add("$origin/stb/portal.php")
        out.add("$origin/stalker_portal/portal.php")
        out.add("$origin/portal/portal.php")
        out.add("$origin/stalker/server/load.php")
        out.add("$origin/stalker_portal/c/server/load.php")
        out.add("$origin/api/portal.php")
        out.add("$origin/mag/portal.php")
        return out.toList()
    }

    private fun openConn(url: String, withToken: Boolean = true): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 12000
        c.readTimeout = 40000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", ua())
        c.setRequestProperty("X-User-Agent", xua())
        c.setRequestProperty("Accept", "*/*")
        // Same cookies a MAG sends, plus any the portal handed out (some portals set a session cookie on
        // their web page and refuse load.php with HTTP 429 when it's missing).
        val extra = synchronized(jar) { jar.entries.joinToString("") { "; " + it.key + "=" + it.value } }
        c.setRequestProperty("Cookie", "mac=$mac; stb_lang=en; timezone=${tz()}$extra")
        c.setRequestProperty("Referer", refPage())
        if (stbEmu) {
            // IPGuys: exactly the headers STBEmu sent (capture of Dec 11), including its misspelled "Referrer" copy.
            c.setRequestProperty("Referrer", refPage())
            c.setRequestProperty("Cache-Control", "no-cache")
        } else c.setRequestProperty("Accept-Language", "en-US,*")
        c.setRequestProperty("Connection", "Keep-Alive")
        if (withToken && token.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    /**
     * Opens a portal request and follows any redirect itself, the way STBEmu was seen doing it on IPGuys
     * (get_epg_info: 302 to 51.79.80.14): the same headers and cookies go to the new address, except the login token,
     * which STBEmu does not send to another server.
     */
    private fun openFollow(url: String): HttpURLConnection {
        var u = url
        val startHost = try { URL(url).host } catch (e: Exception) { "" }
        for (hop in 0 until 5) {
            // (Leaving the header out is the only way: Android ignores a request to clear it.)
            val c = openConn(u, withToken = hop == 0 || URL(u).host == startHost)
            c.instanceFollowRedirects = false
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                if (loc != null) {
                    keepCookies(c)
                    c.disconnect()
                    u = URL(URL(u), loc).toString()
                    continue
                }
            }
            return c
        }
        return openConn(u, withToken = URL(u).host == startHost)
    }

    /** The portal page a MAG box would be showing (sent as Referer). */
    private fun refPage(): String {
        val l = loadUrl
        if (l.contains("/server/load.php")) return l.substringBefore("/server/load.php") + "/c/"
        if (l.isNotEmpty()) return l.substringBeforeLast('/') + "/"
        return "$origin/stalker_portal/c/"
    }

    /** Cookies the portal set (name -> value). mac/stb_lang/timezone are always sent separately. */
    private val jar = LinkedHashMap<String, String>()

    private fun keepCookies(c: HttpURLConnection) {
        val list = c.headerFields?.entries?.firstOrNull { it.key != null && it.key.equals("Set-Cookie", true) }?.value ?: return
        synchronized(jar) {
            for (h in list) {
                val nv = h.substringBefore(';').trim()
                val k = nv.substringBefore('=').trim()
                if (k.isEmpty() || k == "mac" || k == "stb_lang" || k == "timezone") continue
                jar[k] = nv.substringAfter('=', "")
            }
        }
    }

    /** After a "too many requests" answer, no new requests are sent until this time (so retries can't make it worse). */
    @Volatile private var limitedUntil = 0L

    /** Thrown when the portal says "too many requests" (HTTP 429). */
    class RateLimited(val waitSec: Int) : Exception("Portal answered HTTP 429")

    /**
     * Every portal uses the proven FIERCE (build 42) way, whatever address the customer typed.
     * Only TIPTOP (initv) uses the newer way (STBEmu-style episodes, ffmpeg name, OkHttp), so a FIERCE customer on
     * an unusual address can never end up on TIPTOP's code.
     */
    val keepOldConn: Boolean get() {
        val hosts = listOf(loadUrl, base).mapNotNull { try { if (it.isBlank()) null else URL(it).host.lowercase() } catch (e: Exception) { null } }
        return hosts.none { it.contains("initv") }
    }

    /**
     * IPGuys (new.cod123.biz): sign in exactly as STBEmu does (PCAPdroid capture of Dec 11): MAG200 rev 250 name,
     * "Model: MAG424; Link:", stb_type MAG424, image 220, empty serial and device IDs, New York time zone cookie,
     * plain handshake. Every other portal keeps the app's own way.
     */
    val stbEmu: Boolean get() {
        val hosts = listOf(loadUrl, base).mapNotNull { try { if (it.isBlank()) null else URL(it).host.lowercase() } catch (e: Exception) { null } }
        return hosts.any { it.contains("cod123") }
    }
    private fun ua() = if (stbEmu) STREAM_UA else UA
    private fun xua() = if (stbEmu) "Model: MAG424; Link:" else "Model: $model; Link: WiFi"
    private fun tz() = if (stbEmu) "America%2FNew_York" else "America/Toronto"
    private fun handshakeParams() = if (stbEmu) "type=stb&action=handshake&token=" else "type=stb&action=handshake&token=&prehash=0"

    private fun httpOld(url: String): String {
        val c = openFollow(url)
        try {
            val code = c.responseCode
            keepCookies(c)
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.let { readCapped(it) } ?: ""
            if (code == 429) {
                val w = (c.getHeaderField("Retry-After")?.trim()?.toIntOrNull() ?: 5).coerceIn(1, 15)
                limitedUntil = System.currentTimeMillis() + w * 1000L
                throw RateLimited(w)
            }
            if (code >= 400) throw Exception("Portal answered HTTP $code")
            return text
        } finally {
            c.disconnect()
        }
    }

    /**
     * Reads a portal answer, but never more than 24 MB: a portal that sends something huge (TIPTOP's week-long guide
     * for every channel was ~190 MB) gets an error instead of running the Fire Stick out of memory.
     */
    private fun readCapped(input: java.io.InputStream, max: Int = 24 * 1024 * 1024): String {
        input.use { s ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(65536)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > max) throw Exception("Portal answer too big")
            }
            return out.toString("UTF-8")
        }
    }

    private fun http(url: String): String {
        if (keepOldConn) return httpOld(url)
        val extra = synchronized(jar) { jar.entries.joinToString("") { "; " + it.key + "=" + it.value } }
        val rb = okhttp3.Request.Builder().url(url)
            .header("User-Agent", ua())
            .header("X-User-Agent", xua())
            .header("Accept", "*/*")
            .header("Cookie", "mac=$mac; stb_lang=en; timezone=${tz()}$extra")
            .header("Referer", refPage())
            .header("Accept-Language", "en-US,*")
        if (token.isNotEmpty()) rb.header("Authorization", "Bearer $token")
        Net.portal.newCall(rb.build()).execute().use { r ->
            synchronized(jar) {
                for (h in r.headers("Set-Cookie")) {
                    val nv = h.substringBefore(';').trim()
                    val k = nv.substringBefore('=').trim()
                    if (k.isEmpty() || k == "mac" || k == "stb_lang" || k == "timezone") continue
                    jar[k] = nv.substringAfter('=', "")
                }
            }
            val text = r.body?.byteStream()?.let { readCapped(it) } ?: ""
            if (r.code == 429) {
                val w = (r.header("Retry-After")?.trim()?.toIntOrNull() ?: 5).coerceIn(1, 15)
                limitedUntil = System.currentTimeMillis() + w * 1000L
                throw RateLimited(w)
            }
            if (r.code >= 400) throw Exception("Portal answered HTTP ${r.code}")
            return text
        }
    }

    /** Returns the "js" element of the portal response (JSONObject, JSONArray or other). */
    private fun call(params: String): Any? {
        val left = limitedUntil - System.currentTimeMillis()
        if (left > 0) {
            lastRaw = "Portal busy (HTTP 429: too many requests) - try again in a minute"
            throw RateLimited(((left + 999) / 1000).toInt())
        }
        var text = try {
            http("$loadUrl?$params&JsHttpRequest=1-xml")
        } catch (e: RateLimited) {
            lastRaw = "Portal busy (HTTP 429: too many requests) - try again in a minute"
            throw e
        }
        // Standard Stalker: a dead login token is answered HTTP 200 with a plain-text body ("Authorization failed.").
        // Sign in again once and repeat the request (another device using this MAC is the usual cause).
        if (isAuthFail(text) && !params.startsWith("type=stb&action=handshake") && !params.contains("action=get_profile") &&
            !params.startsWith("type=watchdog") && reauth()) {
            text = http("$loadUrl?$params&JsHttpRequest=1-xml")
        }
        lastRaw = text.replace(Regex("\\s+"), " ").trim().take(160)
        val i = text.indexOf('{')
        if (i < 0) throw Exception("Unexpected answer: " + text.replace(Regex("\\s+"), " ").trim().take(120))
        return JSONObject(text.substring(i)).opt("js")
    }

    private val authFailBody = Regex("^(authorization failed\\.?(\\s*\\d+)?|access denied\\.?|unauthorized request\\.?)$", RegexOption.IGNORE_CASE)
    private fun isAuthFail(text: String): Boolean = text.length < 120 && authFailBody.matches(text.trim())

    @Volatile private var lastReauth = 0L
    /** New handshake + profile on the same portal address. True if a new token was received. */
    private fun reauth(): Boolean {
        synchronized(this) {
            // Another request just signed in again: use its token rather than signing in twice.
            if (System.currentTimeMillis() - lastReauth < 10_000L) return token.isNotEmpty()
            lastReauth = System.currentTimeMillis()
            if (loadUrl.isEmpty()) return false
            return try {
                token = ""
                val js = call(handshakeParams())
                if (js is JSONObject) {
                    token = js.optString("token", "")
                    profile()
                    token.isNotEmpty()
                } else false
            } catch (e: Exception) { false }
        }
    }

    /** Returns null on success, otherwise an error message. */
    private fun discover(errs: MutableList<String>): List<String> {
        val found = LinkedHashSet<String>()
        val path0 = URL(base).path.trimEnd('/')
        val pages = LinkedHashSet<String>()
        pages.add("$origin$path0/")
        pages.add("$origin/c/")
        pages.add("$origin/stalker_portal/c/")
        pages.add("$origin/")
        for (pg in pages) {
            try {
                if (pg != pages.first()) Thread.sleep(300)
                val html = http(pg)
                var n = 0
                for (x in Regex("""[\w:/.\-]*load\.php""").findAll(html)) {
                    val full = try { URL(URL(pg), x.value).toString() } catch (e: Exception) { null }
                    if (full != null) { found.add(full); n++ }
                }
                val tm = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)
                val hint = (tm?.groupValues?.get(1) ?: html).replace(Regex("\\s+"), " ").trim().take(70)
                errs.add(pg.removePrefix(origin) + " page OK, load.php refs: " + n + ", starts: " + hint)
            } catch (e: Exception) {
                errs.add(pg.removePrefix(origin) + " page -> " + (e.message ?: "error"))
            }
        }
        return found.toList()
    }

    /**
     * Some portal addresses (e.g. fiercetv.us) just forward to the real server (live.max4k.cc).
     * STBEmu's browser follows that automatically; here we follow it once (redirects, http<->https,
     * and page refresh/JavaScript forwards) and then talk to the real server directly.
     */
    private fun resolveForward(errs: MutableList<String>) {
        if (resolved) return
        resolved = true
        var url = base + (if (base.endsWith(".php")) "" else "/")
        val startHost = URL(url).host
        val reMeta = Regex("http-equiv\\s*=\\s*[\"']?refresh[\"']?[^>]*url\\s*=\\s*['\"]?([^'\">\\s]+)", RegexOption.IGNORE_CASE)
        val reLoc = Regex("(?:window\\.)?location(?:\\.href)?\\s*=\\s*['\"]([^'\"]+)['\"]")
        val reRep = Regex("location\\.replace\\(\\s*['\"]([^'\"]+)['\"]")
        try {
            for (hop in 0 until 6) {
                val c = openConn(url)
                c.instanceFollowRedirects = false
                val code = c.responseCode
                keepCookies(c)
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc == null) break
                    url = URL(URL(url), loc).toString()
                    continue
                }
                val html = try {
                    (if (code >= 400) c.errorStream else c.inputStream)?.let { st -> try { readCapped(st, 4 * 1024 * 1024).take(20000) } catch (e: Exception) { "" } } ?: ""
                } catch (e: Exception) { "" }
                c.disconnect()
                val m = reMeta.find(html) ?: reLoc.find(html) ?: reRep.find(html)
                if (m != null && hop < 5) { url = URL(URL(url), m.groupValues[1]).toString(); continue }
                break
            }
        } catch (e: Exception) {
            errs.add("forward check -> " + (e.message ?: "error"))
            return
        }
        val u = URL(url)
        if (u.host != startHost) {
            origin = "${u.protocol}://${u.authority}"
            var path = u.path.trimEnd('/')
            if (path.endsWith(".html") || path.endsWith(".php")) path = path.substringBeforeLast('/')
            if (path.endsWith("/c")) path = path.removeSuffix("/c")
            base = origin + path
            errs.add("portal forwards to " + origin)
        }
    }

    @Synchronized
    fun connect(): String? {
        connected = false
        val errs = ArrayList<String>()
        // 1) The address that worked last time: one request instead of trying ~20 (portals rate-limit that).
        if (knownLoad.isNotBlank()) {
            try { http(knownLoad.substringBefore("/server/load.php").substringBeforeLast("/portal.php") + "/c/") } catch (e: Exception) { }
            val r0 = tryLoad(knownLoad, errs)
            when {
                r0 == null -> return null
                r0 == "429" -> return busyMessage(errs)
                r0 != null && r0.startsWith("stop:") -> return r0.removePrefix("stop:")
            }
        }
        val firstBase = base
        val firstOrigin = origin
        resolveForward(errs)
        val r1 = search(errs)
        if (r1 != "fail") return r1
        // The forward went somewhere that isn't the portal (e.g. a web page): search the address as typed too.
        if (origin != firstOrigin) {
            base = firstBase
            origin = firstOrigin
            val r2 = search(errs)
            if (r2 != "fail") return r2
        }
        return "Tried:\n" + errs.joinToString("\n")
    }

    /** Looks for the portal's login address on the current server. null = connected, message = stop, "fail" = not found. */
    private fun search(errs: MutableList<String>): String? {
        val found = discover(errs)
        val list = ArrayList<String>()
        list.addAll(found)
        // Portal pages named "stalker_portal": the standard address is almost always this one.
        if (errs.any { it.contains("stalker_portal", ignoreCase = true) }) list.add("$origin/stalker_portal/server/load.php")
        list.addAll(candidates())
        for ((k, u) in list.distinct().withIndex()) {
            if (u == knownLoad) continue
            // One address at a time with a short gap, like a box does: strict portals (TIPTOP) answer a quick burst with 429.
            if (k > 0) try { Thread.sleep(400) } catch (e: InterruptedException) { }
            val r = tryLoad(u, errs)
            when {
                r == null -> return null
                r == "429" -> return busyMessage(errs) // every other address would get the same answer: stop now
                r != null && r.startsWith("stop:") -> return r.removePrefix("stop:") // the portal answered and refused: its words, not a list of addresses
            }
        }
        return "fail"
    }

    /** Handshake on one address. null = connected, "429" = portal is rate-limiting, else failed. */
    private fun tryLoad(u: String, errs: MutableList<String>): String? {
        for (attempt in 0..2) {
            try {
                loadUrl = u
                token = ""
                val js = call(handshakeParams())
                if (js is JSONObject) {
                    token = js.optString("token", "")
                    profileRefusal = ""
                    profile()
                    if (profileRefusal.isNotEmpty()) {
                        // Some panels send odd status values but still work: only stop if the channel categories fail too.
                        val works = try { ((call("type=itv&action=get_genres") as? JSONArray)?.length() ?: 0) > 0 } catch (e: Exception) { false }
                        if (!works) return "stop:" + profileRefusal
                    }
                    connected = true
                    // Logos and posters come from the server that actually answered.
                    try { val lu = URL(u); origin = "${lu.protocol}://${lu.authority}" } catch (e: Exception) { }
                    loadAccountInfo()
                    startWatchdog()
                    return null
                }
                errs.add(u.removePrefix(origin) + " -> no token")
                return "fail"
            } catch (e: RateLimited) {
                errs.add(u.removePrefix(origin) + " -> busy (HTTP 429), waiting " + e.waitSec + "s")
                if (attempt == 2) return "429"
                try { Thread.sleep(e.waitSec * 1000L) } catch (x: InterruptedException) { return "429" }
            } catch (e: Exception) {
                errs.add(u.removePrefix(origin) + " -> " + (e.message ?: "error"))
                return "fail"
            }
        }
        return "429"
    }

    private fun busyMessage(errs: List<String>): String =
        "The portal is limiting connections right now (HTTP 429: too many requests).\n" +
            "Wait 2-3 minutes, then press Connect once. Also check this MAC isn't connecting on another device or app at the same time.\n\n" +
            "Portal cookies received: " + synchronized(jar) { if (jar.isEmpty()) "none" else jar.keys.joinToString(", ") } + "\n" +
            errs.takeLast(4).joinToString("\n")

    private var dog: java.util.Timer? = null
    /** Portal message ids already shown this session, so the same one isn't popped up again every poll. */
    private val shownEventIds = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Real MAG boxes tell the portal "still here" every couple of minutes (the watchdog).
     * Some portals drop the session or refuse stream links for devices that never send it.
     * The portal also uses this same call to hand down messages (e.g. "your service is expiring") - see
     * handlePortalEvent below.
     */
    private fun startWatchdog() {
        dog?.cancel()
        val t = java.util.Timer("ltn-watchdog", true)
        dog = t
        // Standard: one "init=1" right after sign-in, then every watchdog_timeout seconds from the profile.
        // (Some providers refuse video links until the box has sent this.)
        t.schedule(object : java.util.TimerTask() {
            private var first = true
            override fun run() {
                // Stop when this portal connection is no longer the one in use (portal switched or logged out).
                // Not on the first run: during sign-in the previous profile's connection is still the one in use.
                if (!first && Store.api !== this@Stalker && Store.api != null) { cancel(); return }
                try {
                    if (loadUrl.isNotEmpty() && token.isNotEmpty()) {
                        val js = call("type=watchdog&action=get_events&cur_play_type=1&event_active_id=0&init=" + (if (first) "1" else "0"))
                        handlePortalEvent(js as? JSONObject)
                    }
                } catch (e: Exception) {
                }
                first = false
            }
        }, 15_000L, watchdogSec * 1000L) // after the channel list has loaded, so sign-in isn't one burst of requests
    }

    /**
     * Shows a portal message (e.g. an expiring-service notice) the same way a real box would, wherever the
     * customer happens to be in the app, then tells the portal it was seen - exactly what STBEmu does.
     */
    private fun handlePortalEvent(js: JSONObject?) {
        val data = js?.optJSONObject("data") ?: return
        if (data.optString("event") != "send_msg") return
        val id = data.optString("id")
        val msg = data.optString("msg")
        if (id.isEmpty() || msg.isEmpty() || shownEventIds.contains(id)) return
        val needConfirm = data.optString("need_confirm") == "1"
        val act = Store.topActivity
        if (act == null || act.isFinishing || act.isDestroyed) return // try again next poll once a screen is up
        shownEventIds.add(id)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                TvDialog(act)
                    .setTitle("Message from Your Provider")
                    .setMessage(msg)
                    .setCancelable(false)
                    .setPositiveButton("OK") { _, _ -> if (needConfirm) confirmEvent(id) }
                    .show()
            } catch (e: Exception) {
            }
        }
    }

    /** Tells the portal a message was seen (off the main thread - this runs from a dialog button click). */
    private fun confirmEvent(id: String) {
        Thread {
            try { call("type=watchdog&action=confirm_event&event_active_id=" + enc(id)) } catch (e: Exception) { }
        }.start()
    }

    /** Tells the portal which live channel is on now, like a real box, so another box on the same account can
     *  pick up where this one left off (off the main thread - callers are UI code). */
    fun setLastChannel(id: String) {
        if (id.isEmpty()) return
        Thread {
            try { call("type=itv&action=set_last_id&id=" + enc(id)) } catch (e: Exception) { }
        }.start()
    }

    /** This account's expiry from the portal itself ("yyyy-MM-dd"), for logins that don't use an activation code.
     *  Empty when the portal didn't send one. */
    @Volatile var portalExpiry: String = ""
        private set

    /** Reads the portal's own account summary (end date etc.) at sign-in. Never blocks or fails sign-in. */
    private fun loadAccountInfo() {
        try {
            val js = call("type=account_info&action=get_main_info") as? JSONObject ?: return
            // Portal format seen: "01.07.2027 (26 days)". Is that day.month or month.day? The days left in the
            // brackets settle it (that example is 7 January: month.day); without them, a number over 12 settles it.
            val raw = js.optString("end_date")
            val p = raw.substringBefore("(").trim().split(".")
            portalExpiry = ""
            if (p.size == 3 && p[2].length == 4) {
                val a = p[0].toIntOrNull()
                val b = p[1].toIntOrNull()
                val y = p[2].toIntOrNull()
                if (a != null && b != null && y != null) {
                    val left = Regex("\\((-?\\d+)").find(raw)?.groupValues?.get(1)?.toIntOrNull()
                    fun daysTo(m: Int, d: Int): Int? {
                        if (m !in 1..12 || d !in 1..31) return null
                        val t = java.util.Calendar.getInstance()
                        t.set(java.util.Calendar.HOUR_OF_DAY, 0); t.set(java.util.Calendar.MINUTE, 0); t.set(java.util.Calendar.SECOND, 0); t.set(java.util.Calendar.MILLISECOND, 0)
                        val e = java.util.Calendar.getInstance()
                        e.set(y, m - 1, d, 0, 0, 0); e.set(java.util.Calendar.MILLISECOND, 0)
                        return Math.round((e.timeInMillis - t.timeInMillis) / 86400000.0).toInt()
                    }
                    val dm = daysTo(b, a) // day.month
                    val md = daysTo(a, b) // month.day
                    val monthFirst = when {
                        a > 12 -> false
                        b > 12 -> true
                        left != null && dm != null && md != null -> Math.abs(md - left) <= Math.abs(dm - left)
                        else -> true // the portal seen so far writes month.day
                    }
                    val m = if (monthFirst) a else b
                    val d = if (monthFirst) b else a
                    if (m in 1..12 && d in 1..31) portalExpiry = "$y-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}"
                }
            }
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun ensure(): Boolean {
        if (!connected) connect()
        return connected
    }

    /**
     * Forces a brand-new handshake with the portal, even if this session still looks connected - for when
     * it's quietly gone stale or stuck on the portal's side and just refreshing channels/guide over it
     * (reload()) wouldn't help. Returns null on success, or an error message like connect() does.
     */
    @Synchronized
    fun reconnect(): String? {
        connected = false
        token = ""
        return connect()
    }

    /** Hours of guide the portal says to ask for at once (its epg_data_block_period_for_stb); 0 = not given. */
    @Volatile var epgPeriod = 0

    private fun profile() {
        try {
            val ver = "ImageDescription: 0.2.18-r14-pub-250; ImageDate: Fri Jan 15 15:20:44 EET 2016; PORTAL version: 5.6.1; API Version: JS API version: 328; STB API version: 134; Player Engine version: 0x566"
            val metrics = """{"mac":"$mac","sn":"$sn","type":"STB","model":"$model","uid":"","random":""}"""
            val pj = if (stbEmu) call(
                // STBEmu's get_profile on IPGuys, field for field.
                "type=stb&action=get_profile&hd=1&ver=${enc(EMU_VER)}&num_banks=2&sn=&stb_type=MAG424" +
                    "&image_version=220&video_out=hdmi&device_id=&device_id2=&signature=&auth_second_step=1" +
                    "&hw_version=1.7-BD-00&not_valid_token=0"
            ) else call(
                "type=stb&action=get_profile&hd=1&ver=${enc(ver)}&num_banks=2&sn=$sn&stb_type=$model" +
                    "&client_type=STB&image_version=218&video_out=hdmi&device_id=$devId&device_id2=$devId" +
                    "&signature=&auth_second_step=1&hw_version=1.7-BD-00&not_valid_token=0" +
                    "&metrics=${enc(metrics)}&hw_version_2=${hash("SHA-1", mac)}&api_signature=262&prehash="
            )
            val po = pj as? JSONObject
            epgPeriod = po?.optString("epg_data_block_period_for_stb")?.toIntOrNull() ?: 0
            watchdogSec = (po?.optString("watchdog_timeout")?.toIntOrNull() ?: 0).let { if (it <= 0) 120 else it.coerceIn(30, 3600) }
            forceChCheck = po?.optString("force_ch_link_check").let { it == "1" || it == "true" }
            // Parental password for adult (censored) categories; the standard default is 0000.
            parentPassword = (po?.optString("parent_password") ?: "").let { if (it.isBlank() || it == "null") "0000" else it }
            // Standard status: 0 = OK, 1 = refused (blocked, device conflict, bad MAC), 2 = login and password needed.
            val st = po?.optString("status") ?: ""
            val words = listOf(po?.optString("msg") ?: "", po?.optString("block_msg") ?: "")
                .map { it.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim() }
                .filter { it.isNotEmpty() && it != "null" }.distinct().joinToString(" - ")
            profileRefusal = when (st) {
                "1" -> "The portal refused this device" + (if (words.isNotEmpty()) ":\n$words" else ".\nCheck the MAC address with your provider.")
                "2" -> "This portal needs a username and password, which this app doesn't support yet." + (if (words.isNotEmpty()) "\n$words" else "")
                else -> ""
            }
        } catch (e: Exception) {
        }
    }

    /** The portal's parental password (opens adult categories). */
    @Volatile var parentPassword = "0000"
    /** The portal's adult (censored) categories, from the last genres() call. */
    val censoredIds: Set<String> get() = censored

    /** Seconds between "still here" messages, from the portal's profile (standard default 120). */
    @Volatile private var watchdogSec = 120
    /** The portal asks for a fresh link on every channel (its force_ch_link_check setting). */
    @Volatile private var forceChCheck = false
    /** The portal's own refusal from the last profile (empty = accepted). */
    @Volatile private var profileRefusal = ""

    fun genres(): List<Genre> {
        val js = call("type=itv&action=get_genres") as? JSONArray ?: return emptyList()
        val out = ArrayList<Genre>()
        val cens = HashSet<String>()
        for (i in 0 until js.length()) {
            val o = js.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id == "*" || id.isEmpty()) continue
            out.add(Genre(id, o.optString("title")))
            if (o.optString("censored").let { it == "1" || it == "true" }) cens.add(id)
        }
        censored = cens
        lastGenres = out
        return out
    }

    private fun archiveDaysOf(o: JSONObject): Int {
        val dur = o.optInt("tv_archive_duration", 0)
        // The portal sends a plain yes/no "archive" for each channel, and STBEmu follows it. Some providers fill in
        // the hours on channels that have no catch-up, so when the yes/no is there it decides. Otherwise: as before.
        val has = when (o.optString("archive", "").trim().lowercase()) {
            "1", "true" -> true
            "0", "false" -> false
            else -> o.optInt("tv_archive", 0) == 1 || dur > 0
        }
        if (!has) return 0
        // Stalker sends tv_archive_duration in hours (e.g. 72 = 3 days, 168 = 7 days).
        // Small numbers (under 24) are treated as days, which some panels send instead.
        val days = if (dur >= 24) (dur + 23) / 24 else dur
        return if (days <= 0) 7 else minOf(days, 60)
    }

    private fun parseChannels(arr: JSONArray?): List<Channel> {
        if (arr == null) return emptyList()
        val out = ArrayList<Channel>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                Channel(
                    o.optString("id"),
                    o.optString("number").toIntOrNull() ?: (i + 1),
                    o.optString("name"),
                    o.optString("cmd"),
                    o.optString("logo"),
                    o.optString("tv_genre_id"),
                    archiveDaysOf(o),
                    raw = if (playsDirect(o)) "s" else "",
                    xmltvId = o.optString("xmltv_id").let { if (it == "null") "" else it.trim() }
                )
            )
        }
        return out
    }

    /**
     * The portal's own player (player.js) asks for a link only when the channel says so (use_http_tmp_link or
     * use_load_balancing = 1); otherwise it plays the channel's cmd directly. Both keys must be present to count.
     */
    private fun playsDirect(o: JSONObject): Boolean {
        if (!o.has("use_http_tmp_link") || !o.has("use_load_balancing")) return false
        fun on(k: String) = o.optString(k).let { it == "1" || it == "true" }
        return !on("use_http_tmp_link") && !on("use_load_balancing")
    }

    /** Categories from the last genres() call, used to find categories the full list left empty. */
    @Volatile private var lastGenres: List<Genre> = emptyList()
    /** Adult (censored) categories: fetched like the rest, and locked behind the portal's parental password. */
    @Volatile private var censored: Set<String> = emptySet()

    fun channels(): List<Channel> {
        val js = call("type=itv&action=get_all_channels")
        val arr: JSONArray? = when (js) {
            is JSONObject -> js.optJSONArray("data")
            is JSONArray -> js
            else -> null
        }
        var list = parseChannels(arr)
        if (list.isEmpty()) list = orderedList("*")
        if (list.isEmpty()) list = orderedList("0")
        list = list.distinctBy { it.id }
        if (list.isNotEmpty()) {
            // Categories the full list left empty: fetch them page by page, as the standard client does.
            val have = list.map { it.genreId }.toHashSet()
            val ids = list.map { it.id }.toHashSet()
            val extra = ArrayList<Channel>()
            for (g in lastGenres.filter { it.id !in have }.take(8)) {
                try {
                    Thread.sleep(300)
                    for (c in orderedList(g.id, 20)) if (ids.add(c.id)) extra.add(if (c.genreId.isEmpty()) c.copy(genreId = g.id) else c)
                } catch (e: RateLimited) {
                    break // the portal is limiting requests: the main list matters more
                } catch (e: Exception) { }
            }
            list = list + extra
        }
        return list.sortedBy { it.number }
    }

    /** One category (or "*" = all) page by page, stopping on an empty page or a page that repeats the last one. */
    private fun orderedList(genre: String, maxPages: Int = 300): List<Channel> {
        val out = ArrayList<Channel>()
        val seen = HashSet<String>()
        for (p in 1..maxPages) {
            val js = call("type=itv&action=get_ordered_list&genre=${enc(genre)}&force_ch_link_check=&fav=0&sortby=number&hd=0&p=$p") as? JSONObject ?: break
            val data = js.optJSONArray("data") ?: break
            if (data.length() == 0) break
            val page = parseChannels(data)
            val fresh = page.filter { seen.add(it.id) }
            if (fresh.isEmpty()) break // the portal ignores the page number
            out.addAll(fresh)
            val total = js.optInt("total_items", 0)
            if (total > 0 && out.size >= total) break
        }
        return out
    }

    @Volatile var vodDiag = ""
    @Volatile var vodTrail = ""
    private fun recSummary(d: JSONArray?): String {
        if (d == null) return "none"
        val sb = StringBuilder(d.length().toString() + " rec: ")
        for (i in 0 until minOf(4, d.length())) {
            val o = d.optJSONObject(i) ?: continue
            sb.append("{id=").append(o.optString("id")).append(" video=").append(o.optString("video_id"))
                .append(" series=").append(o.optString("series_id")).append(" cmd=").append(o.optString("cmd").take(40))
                .append(" name=").append(o.optString("name").take(30)).append("} ")
        }
        return sb.toString()
    }
    @Volatile var vodTotal = 0
    @Volatile var vodSort = "added"

    private fun storageHints(raw: String): List<String> {
        val out = ArrayList<String>()
        try {
            val o = JSONObject(raw)
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (!k.contains("storage", true)) continue
                val v = o.opt(k)
                if (v is JSONArray) { for (i in 0 until v.length()) out.add(v.optString(i)) }
                else if (v is JSONObject) { val kk = v.keys(); while (kk.hasNext()) out.add(kk.next()) }
                else if (v != null) out.addAll(v.toString().split(","))
            }
        } catch (e: Exception) {
        }
        return out.map { it.trim() }.filter { it.isNotEmpty() && it != "0" }.distinct()
    }

    /** One create_link call with the item's own cmd, the same request STBEmu sends. */
    /** Hosts we tried this session: true = reachable, false = no connection (with the time we checked). */
    private val hostOk = HashMap<String, Pair<Boolean, Long>>()
    /** A link to a server we couldn't reach, kept only as a last resort (so an error can still be shown). */
    @Volatile var deadLink = ""

    /**
     * Quick check (max ~3 s) that the video server in a link accepts connections. Providers like TIPTOP sometimes
     * hand out links to servers that don't answer; other apps end up on working ones. Results are remembered a few minutes.
     */
    fun reachable(url: String): Boolean {
        return try {
            val u = URL(url)
            val host = u.host
            val port = if (u.port > 0) u.port else u.defaultPort
            val key = "$host:$port"
            val now = System.currentTimeMillis()
            synchronized(hostOk) {
                hostOk[key]?.let { (ok, at) -> if (now - at < (if (ok) 300_000L else 120_000L)) return ok }
            }
            val ok = try {
                java.net.Socket().use { s -> s.connect(java.net.InetSocketAddress(host, port), 3000); true }
            } catch (e: Exception) { false }
            synchronized(hostOk) { hostOk[key] = Pair(ok, now) }
            ok
        } catch (e: Exception) {
            true // can't tell: let the player try
        }
    }

    /** True if the link's server answers; otherwise remembers it as a last resort and notes it in the trail. */
    private fun usable(link: String): Boolean {
        if (reachable(link)) return true
        if (deadLink.isEmpty()) deadLink = link
        vodTrail += " | DEAD " + (try { URL(link).host } catch (e: Exception) { "?" })
        return false
    }

    /** Which way to ask for VOD links on this portal ("rec" default, "own" once that's what played). Set by the player. */
    /** True when the last link is an HLS stream whose address doesn't say so (the player then opens it as HLS). */
    @Volatile var lastWasHls = false
    /** Short form of the portal's last answer for the details list: its error word, or the start of what it gave. */
    private fun ans(): String {
        val e = Regex("\"error\"\\s*:\\s*\"([^\"]*)\"").find(lastRaw)?.groupValues?.get(1)
        if (!e.isNullOrEmpty()) return e
        val c = Regex("\"cmd\"\\s*:\\s*\"([^\"]*)\"").find(lastRaw)?.groupValues?.get(1)
        return if (c != null) "cmd=" + (if (c.isEmpty()) "(empty)" else c.replace("\\/", "/").take(60)) else lastRaw.take(50)
    }
    @Volatile var vodMode = "rec"
    /** Which way produced the last link ("own" or "rec"), saved by the player when it actually plays. */
    @Volatile var lastModeUsed = "rec"

    /**
     * Asks with the item's own cmd, as other IPTV apps do. For an episode that's the episode's own cmd,
     * with its episode number (and also without one, since some portals give odd numbers).
     */
    private fun ownLink(cmd: String, raw: String): String? {
        val ep = try { JSONObject(raw) } catch (e: Exception) { null }
        if (ep != null && ep.optString("lk").isNotBlank()) return null // episodes: the portal refuses this form
        if (cmd.isBlank() || cmd == "null") return null
        var sn = ""
        try { sn = JSONObject(raw).optString("sn") } catch (e: Exception) { }
        val tails = LinkedHashSet<String>()
        if (sn.isNotBlank()) tails.add("&series=$sn&forced_storage=undefined&disable_ad=0&download=0&force_ch_link_check=0")
        tails.add("&series=&forced_storage=undefined&disable_ad=0&download=0&force_ch_link_check=0")
        tails.add("&series=&forced_storage=&disable_ad=0&download=0&force_ch_link_check=0")
        val echo = UrlMatch.find(cmd)?.value
        for (t in tails) {
            try {
                val js = call("type=vod&action=create_link&cmd=${enc(cmd)}$t")
                val r = (js as? JSONObject)?.optString("cmd") ?: ""
                val m = UrlMatch.find(r)
                if (m != null && m.value != echo && usable(m.value)) {
                    lastVodCmd = cmd
                    lastLinkRaw = r
                    lastModeUsed = "own"
                    vodTrail += " | OWN " + cmd.take(50) + " " + t.take(30) + " => " + m.value.take(80)
                    return m.value
                }
            } catch (e: RateLimited) {
                return null
            } catch (e: Exception) {
            }
        }
        return null
    }

    /**
     * TIPTOP movies and episodes. As the portal's own program (the one STBEmu runs) plays files: look up the item's
     * file record, then ONE create_link with cmd=/media/file_<file number>.mpg (episodes: series=<episode number>,
     * then empty). Seen working in TIPTOP's own answers; the other forms it was asked in were always refused.
     * On the retry after a failed play, an episode record's own signed address is played as is (as STBEmu does).
     */
    private fun vodLink(cmd: String, id: String, raw: String): String? {
        val realId = id.substringBefore(":")
        var lkq = "movie_id=${enc(realId)}"
        var sn = ""
        var isEp = false
        try {
            val ro = JSONObject(raw)
            if (ro.optString("lk").isNotBlank()) { lkq = ro.optString("lk"); isEp = true }
            sn = ro.optString("sn")
        } catch (e: Exception) {
        }
        vodTrail += (if (vodTrail.isEmpty()) "" else " || ") + "ep=" + isEp + " sn=" + sn + " Q1: " + lkq
        recDirect = ""
        if (realId.isBlank()) return null
        val data = try {
            (call("type=vod&action=get_ordered_list&$lkq&p=1") as? JSONObject)?.optJSONArray("data")
        } catch (e: RateLimited) { return null } catch (e: Exception) { null }
        vodDiag = lastRaw
        vodTrail += " -> " + recSummary(data)
        if (data == null) return null
        val epId = if (isEp) Regex("episode_id=(\\d+)").find(lkq)?.groupValues?.get(1) ?: "" else ""
        for (i in 0 until data.length()) {
            val o = data.optJSONObject(i) ?: continue
            if (epId.isNotBlank() && o.optString("series_id") != epId) continue
            val rc = o.optString("cmd")
            val fid = o.optString("id")
            val u = UrlMatch.find(rc)?.value
            if (isEp && !skipDirect && u != null && !u.contains("localhost")) {
                lastLinkRaw = rc
                lastVodCmd = "(record address, as STBEmu)"
                lastModeUsed = "rec"
                lastWasHls = u.contains(".m3u8")
                vodTrail += " | DIRECT (as STBEmu) => " + u.take(90)
                return u
            }
            if (fid.isBlank() || fid == "null") continue
            val fc = "/media/file_$fid.mpg"
            val serVals = LinkedHashSet<String>()
            if (isEp && sn.isNotBlank() && sn != "null") serVals.add(sn)
            serVals.add("")
            for (sv in serVals) {
                val js = try {
                    call("type=vod&action=create_link&cmd=${enc(fc)}&series=$sv&forced_storage=&disable_ad=0&download=0&force_ch_link_check=0")
                } catch (e: RateLimited) { return null } catch (e: Exception) { continue }
                val r = (js as? JSONObject)?.optString("cmd") ?: ""
                val m = UrlMatch.find(r)
                if (m == null) { vodTrail += " | FILE " + fc + " series=" + sv + ": " + ans(); continue }
                // That video server doesn't answer: try the other form once (it may name another server), then stop.
                if (!usable(m.value)) continue
                lastLinkRaw = r
                lastVodCmd = fc + " series=" + sv
                lastModeUsed = "rec"
                lastWasHls = rc.contains(".m3u8") && !m.value.contains(".m3u8")
                vodTrail += " | FILE " + fc + " series=" + sv + " => " + m.value.take(90)
                return m.value
            }
        }
        return null
    }

    // ===== FIERCE: the exact movie/episode link code from build 42, when FIERCE movies and series all played. =====
    /** One create_link call with the item's own cmd, the same request STBEmu sends. */
    private fun legacyStbLink(cmd: String, raw: String, id: String = ""): String? {
        if (cmd.isBlank()) return null
        var isEp = false
        var sn = ""
        try {
            val ro = JSONObject(raw)
            isEp = ro.optString("lk").isNotBlank()
            sn = ro.optString("sn")
        } catch (e: Exception) {
        }
        if (isEp) return if (isFierce) null else stbEpisodeLink(raw, sn)
        if (!isFierce) return stbMovieLink(cmd, id, sn, raw)
        return try {
            val js = call("type=vod&action=create_link&cmd=${enc(cmd)}&series=${if (sn.isNotBlank()) sn else ""}&forced_storage=&disable_ad=0&download=0&force_ch_link_check=0")
            val m = UrlMatch.find((js as? JSONObject)?.optString("cmd") ?: "")
            // If the portal only echoes the raw address back (no token), let the full lookup try instead.
            if (m != null && UrlMatch.find(cmd)?.value == m.value) return null
            if (m != null) { lastVodCmd = cmd; lastLinkRaw = (js as? JSONObject)?.optString("cmd") ?: ""; vodTrail = "STB-style link: " + cmd.take(60) }
            m?.value
        } catch (e: Exception) {
            null
        }
    }


    /**
     * Movies on every portal except FIERCE and TIPTOP: exactly the request STBEmu sends (captured on IPGuys, Omega):
     *   type=vod&action=create_link&cmd=/media/<movie id>.mpg&series=&forced_storage=&disable_ad=0&download=0
     * The portal answers with the full video address (with its token), which is played as is.
     * If that gives no address, the movie's own cmd is asked the same way. Nothing is guessed or pieced together.
     */
    private fun stbMovieLink(cmd: String, id: String, sn: String, raw: String = ""): String? {
        val realId = id.substringBefore(":")
        val ro = try { JSONObject(raw) } catch (e: Exception) { JSONObject() }
        // 1) Proven on IPGuys: the movie's own number.
        if (realId.isNotBlank() && realId.all { it.isDigit() }) stbAsk("/media/$realId.mpg", sn)?.let { return it }
        // 2) The portal program's rule: an item whose cmd is already a web address (and not "custom") is played as is.
        if (cmd.contains("://") && ro.optString("protocol") != "custom") {
            UrlMatch.find(cmd)?.value?.takeIf { !it.contains("localhost") }?.let { lastVodCmd = cmd; vodTrail = "STB direct"; return it }
        }
        // 3) Otherwise the item's own cmd.
        if (cmd.isNotBlank() && cmd != "null") stbAsk(cmd, sn)?.let { return it }
        // 4) Movies kept as files: open the movie (file list) and play its file, as the portal program does.
        if (realId.isNotBlank()) stbFiles("movie_id=${enc(realId)}&season_id=0&episode_id=0", sn, "")?.let { return it }
        return null
    }

    /**
     * Episodes, exactly as the portal's own program (the one STBEmu runs) plays them: open the episode (its file
     * list), then for the file: a web address (not "custom") is played as is; otherwise one create_link with
     * cmd=/media/file_<file number>.mpg (or /media/<number>.mpg when the file has an rtsp_url) and series=<episode number>.
     */
    private fun stbEpisodeLink(raw: String, sn: String): String? {
        val ro = try { JSONObject(raw) } catch (e: Exception) { return null }
        val lk = ro.optString("lk")
        if (lk.isBlank()) return null
        val epId = Regex("episode_id=(\\d+)").find(lk)?.groupValues?.get(1) ?: ""
        return stbFiles(lk, sn, epId)
    }

    private fun stbFiles(query: String, sn: String, epId: String): String? {
        val data: JSONArray = (try {
            (call("type=vod&action=get_ordered_list&$query&p=1") as? JSONObject)?.optJSONArray("data")
        } catch (e: RateLimited) { return null } catch (e: Exception) { null }) ?: return null
        for (i in 0 until data.length()) {
            val o = data.optJSONObject(i) ?: continue
            // Only real file records of this item (a general list would hold movies, not files).
            val isFile = o.optString("is_file") == "true" || o.optString("is_file") == "1"
            if (!isFile) continue
            val ser = o.optString("series_id")
            if (epId.isNotBlank() && ser.isNotBlank() && ser != "null" && ser != "0" && ser != epId) continue
            val fc = o.optString("cmd")
            if (fc.contains("://") && o.optString("protocol") != "custom") {
                UrlMatch.find(fc)?.value?.takeIf { !it.contains("localhost") }?.let { lastVodCmd = "(file address)"; vodTrail = "STB file direct"; return it }
            }
            val fid = o.optString("id")
            if (fid.isBlank() || fid == "null") continue
            val c = if (o.optString("rtsp_url").let { it.isNotBlank() && it != "null" }) "/media/$fid.mpg" else "/media/file_$fid.mpg"
            stbAsk(c, sn)?.let { return it }
        }
        return null
    }

    /** One create_link worded exactly as STBEmu sent it on IPGuys; returns the address the portal gives, or null. */
    private fun stbAsk(c: String, sn: String): String? {
        val series = if (sn == "0" || sn == "null") "" else sn
        val q = if (Regex("^/media/[A-Za-z0-9_.]+$").matches(c)) c else enc(c) // sent unencoded, as STBEmu does
        val js = try {
            call("type=vod&action=create_link&cmd=$q&series=$series&forced_storage=&disable_ad=0&download=0")
        } catch (e: Exception) { return null }
        val r = (js as? JSONObject)?.optString("cmd") ?: ""
        val m = UrlMatch.find(r) ?: return null
        if (m.value.contains("localhost")) return null
        // The portal only repeated an address we sent (no token): not a real answer.
        if (UrlMatch.find(c)?.value == m.value) return null
        lastVodCmd = c; lastLinkRaw = r; vodTrail = "STB link: " + c.take(60) + " series=" + series
        return m.value
    }

    private fun legacyVodLink(cmd: String, id: String, raw: String): String? {
        val realId = id.substringBefore(":")
        var lkq = "movie_id=${enc(realId)}"
        var sn = ""
        var isEp = false
        try {
            val ro = JSONObject(raw)
            if (ro.optString("lk").isNotBlank()) { lkq = ro.optString("lk"); isEp = true }
            sn = ro.optString("sn")
        } catch (e: Exception) {
        }
        vodTrail = "ep=" + isEp + " sn=" + sn + " Q1: " + lkq
        recDirect = ""
        val cmds = ArrayList<String>()
        val fileUrls = ArrayList<String>()
        val recStore = ArrayList<String>()
        // This portal plays "file records", not movie numbers: look the movie's files up first.
        if (realId.isNotBlank()) {
            try {
                val lk = call("type=vod&action=get_ordered_list&$lkq&p=1") as? JSONObject
                vodDiag = lastRaw
                val data = lk?.optJSONArray("data")
                vodTrail += " -> " + recSummary(data)
                if (data != null && isEp) {
                    // Episode records name their own stream: use the one that belongs to this exact episode.
                    val epId = Regex("episode_id=(\\d+)").find(lkq)?.groupValues?.get(1) ?: ""
                    for (i in 0 until data.length()) {
                        val o = data.optJSONObject(i) ?: continue
                        val ser = o.optString("series_id")
                        if (epId.isNotBlank() && ser != epId) continue
                        val u = UrlMatch.find(o.optString("cmd"))?.value
                        if (u != null && recDirect.isEmpty() && !u.contains("localhost")) recDirect = u
                        val fid0 = o.optString("id")
                        val tryCmds = ArrayList<String>()
                        if (o.optString("cmd").isNotBlank()) tryCmds.add(o.optString("cmd"))
                        if (fid0.isNotBlank()) tryCmds.add("/media/file_$fid0.mpg")
                        val tryTails = listOf("&series=", "&series=0", if (sn.isNotBlank()) "&series=$sn" else "&series=1")
                        for (c in tryCmds) for (t in tryTails) {
                            try {
                                val js = call("type=vod&action=create_link&cmd=${enc(c)}$t&forced_storage=&disable_ad=0&download=0&force_ch_link_check=0")
                                val m = UrlMatch.find((js as? JSONObject)?.optString("cmd") ?: "")
                                if (m != null) {
                                    lastLinkRaw = (js as? JSONObject)?.optString("cmd") ?: ""
                                    lastVodCmd = c
                                    vodTrail += " | PLAYED " + c.take(40) + " " + t + " => " + m.value.take(90)
                                    return m.value
                                }
                                vodTrail += " | FAIL " + c.take(25) + t + ": " + lastRaw.take(50)
                            } catch (e: Exception) {
                            }
                        }
                        if (u != null && !u.contains("localhost")) {
                            vodTrail += " | DIRECT " + u.take(100)
                            return u
                        }
                    }
                }
                if (data != null) {
                    for (i in 0 until data.length()) {
                        val o = data.optJSONObject(i) ?: continue
                        // Order that worked for movies: the file record's own cmd first, then /media/file_<id>.mpg.
                        val fc = o.optString("cmd")
                        if (fc.isNotBlank() && fc != "null") cmds.add(fc)
                        if (recDirect.isEmpty()) UrlMatch.find(fc)?.value?.let { if (!it.contains("localhost")) recDirect = it }
                        val fid = o.optString("id")
                        if (fid.isNotBlank() && fid != realId) cmds.add("/media/file_$fid.mpg")
                        val fu = o.optString("url")
                        if (fu.startsWith("http")) fileUrls.add(fu)
                        else if (fu.isNotBlank() && fu != "null") cmds.add(fu)
                        for (k in listOf("storage_id", "storage", "storage_name")) {
                            val sv = o.optString(k)
                            if (sv.isNotBlank() && sv != "null" && sv != "0") recStore.add(sv)
                        }
                        if (i == 0) vodDiag = o.toString().take(500)
                    }
                    // Raw file addresses are NOT returned here any more: they have no access token and the
                    // movie server answers 404. They are only used at the very end if the portal gives nothing better.
                }
            } catch (e: Exception) {
            }
        }
        // An episode number is not a movie number: guessing /media/<episode id> plays an unrelated movie.
        if (!isEp) {
            if (cmd.isNotBlank()) cmds.add(cmd)
            if (realId.isNotBlank()) cmds.add("/media/$realId.mpg")
        }
        val tails = ArrayList<String>()
        if (sn.isNotBlank()) tails.add("&series=$sn&forced_storage=&disable_ad=0&download=0&force_ch_link_check=0")
        tails.add("&series=&forced_storage=&disable_ad=0&download=0&force_ch_link_check=0")
        tails.add("&series=0&forced_storage=&disable_ad=0&download=0&force_ch_link_check=0")
        tails.add("&series=&forced_storage=undefined&disable_ad=0&download=0")
        tails.add("&series=1&forced_storage=&disable_ad=0&download=0")
        for (h in (storageHints(raw) + recStore).distinct()) tails.add("&series=&forced_storage=${enc(h)}&disable_ad=0&download=0&force_ch_link_check=0")
        var errRaw = ""
        // Limit how many times one movie asks the portal: some providers (TIPTOP) block a line that sends bursts.
        var budget = 14
        var hadErrors = false
        outer@ for (attempt in 0..1) {
            if (attempt == 1 && !hadErrors) break // the portal answered every time; asking again won't change it
            for (c in cmds.distinct()) {
                for (t in tails) {
                    if (budget-- <= 0) break@outer
                    try {
                        val js = call("type=vod&action=create_link&cmd=${enc(c)}$t")
                        val r = (js as? JSONObject)?.optString("cmd") ?: ""
                        val m = UrlMatch.find(r)
                        if (m != null) {
                            lastLinkRaw = r
                            lastVodCmd = c
                            vodTrail += " | PLAYED " + c.take(40) + " " + t.take(20)
                            return m.value
                        }
                        errRaw = lastRaw
                        vodTrail += " | NO " + c.take(25) + t.take(12) + ": " + lastRaw.take(40)
                    } catch (e: RateLimited) {
                        break@outer // portal says "too many": stop asking
                    } catch (e: Exception) {
                        hadErrors = true
                    }
                }
            }
            if (attempt == 0) {
                try { connect() } catch (e: Exception) { }
            }
        }
        // Series fallback: classic portals keep one file record for the whole series and pick the episode with series=<number>.
        val parent = Regex("movie_id=(\\d+)").find(lkq)?.groupValues?.get(1) ?: ""
        val seasonId = Regex("season_id=(\\d+)").find(lkq)?.groupValues?.get(1) ?: "0"
        val lookups = ArrayList<String>()
        if (seasonId != "0") lookups.add("movie_id=$parent&season_id=$seasonId&episode_id=0")
        lookups.add("movie_id=$parent")
        if (isEp && parent.isNotBlank()) for (lq in lookups) {
            try {
                val pl = call("type=vod&action=get_ordered_list&$lq&p=1") as? JSONObject
                val pd = pl?.optJSONArray("data")
                vodTrail += " || Q: " + lq + " -> " + recSummary(pd)
                val nums = ArrayList<String>()
                if (sn.isNotBlank()) nums.add(sn)
                nums.add("1")
                if (pd != null) {
                    vodDiag = (vodDiag + " | PARENT: " + (pd.optJSONObject(0)?.toString() ?: lastRaw)).take(900)
                    for (i in 0 until pd.length()) {
                        val o = pd.optJSONObject(i) ?: continue
                        val c2 = ArrayList<String>()
                        val fc = o.optString("cmd")
                        if (fc.isNotBlank() && fc != "null") c2.add(fc)
                        val fid = o.optString("id")
                        if (fid.isNotBlank()) c2.add("/media/file_$fid.mpg")
                        for (c in c2.distinct()) for (n in nums.distinct()) {
                            try {
                                val js = call("type=vod&action=create_link&cmd=${enc(c)}&series=$n&forced_storage=&disable_ad=0&download=0&force_ch_link_check=0")
                                val m = UrlMatch.find((js as? JSONObject)?.optString("cmd") ?: "")
                                if (m != null) { lastVodCmd = c; vodTrail += " | PLAYED " + c + " series=" + n; return m.value }
                            } catch (e: Exception) {
                            }
                        }
                    }
                }
            } catch (e: Exception) {
            }
        }
        if (errRaw.isNotEmpty()) lastRaw = errRaw
        for (fu in fileUrls) if (!fu.contains("localhost")) { lastVodCmd = "(raw url field)"; return fu }
        val direct = UrlMatch.find(cmd)?.value
        return if (direct != null && !direct.contains("localhost")) direct else null
    }

    // ===== end of build 42 code =====

    /** TIPTOP episodes: true on the first try (portal first, fresh signed link, as STBEmu); false on the retry. */
    @Volatile private var skipDirect = false

    /** The real FIERCE servers. Other portals (IPGuys etc.) share FIERCE's code but ask the standard STB way first. */
    private val isFierce: Boolean get() = listOf(loadUrl, base).any {
        val h = try { URL(it).host.lowercase() } catch (e: Exception) { "" }
        h.contains("max4k") || h.contains("fiercetv")
    }

    /** A channel the portal marks as directly playable: its own cmd, as the portal's player plays it. */
    private fun directLive(id: String, cmd: String): String? {
        if (forceChCheck || id.isEmpty()) return null
        val ch = Store.channels.firstOrNull { it.id == id } ?: return null
        if (ch.raw != "s") return null
        val u = UrlMatch.find(cmd.replace(macTag, mac))?.value ?: return null
        val host = try { URL(u).host.lowercase().trimEnd('.') } catch (e: Exception) { return null }
        // "http://localhost/..." and similar are instructions to the portal, not addresses a box can open.
        if (host == "localhost" || host.endsWith(".localhost") || host.startsWith("127.") || host == "0.0.0.0" || host.contains(":")) return null
        return u
    }
    private val macTag = Regex("%mac%", RegexOption.IGNORE_CASE)

    /** allowDirect: the full-screen player may use a channel's own cmd when the portal says it needs no link. */
    fun createLink(cmd: String, vod: Boolean = false, id: String = "", raw: String = "", stbOrder: Boolean = false, allowDirect: Boolean = false): String? {
        ensure()
        if (!vod && allowDirect) directLive(id, cmd)?.let { return it }
        // Nothing from the previous movie may carry over to this one.
        recDirect = ""
        lastLinkRaw = ""
        lastWasHls = false
        deadLink = ""
        val isEpItem = try { JSONObject(raw).optString("lk").isNotBlank() } catch (e: Exception) { false }
        if (vod && isEpItem && !keepOldConn) {
            // As STBEmu: always ask the portal for a fresh, signed link first. The bare record address (no token)
            // is refused by TIPTOP's video servers (403), so it is only tried on the retry.
            skipDirect = !stbOrder
        } else skipDirect = stbOrder
        if (vod && keepOldConn) {
            // FIERCE: exactly what build 42 did. Other portals: the standard STB request first (one create_link with
            // the movie's own command, as STBEmu asks), then the full lookup.
            if (stbOrder || !isFierce) {
                val own = legacyStbLink(cmd, raw, id)
                if (own != null) return own
            }
            return legacyVodLink(cmd, id, raw)
        }
        if (vod) {
            // Two ways to ask for a movie/episode link:
            //  "own" = the item's own cmd, the way TiviMate / OTT Navigator / STBEmu ask (works on TIPTOP),
            //  "rec" = look up the file record first (what FIERCE needed).
            // Each portal remembers the way that played; the retry after a failure uses the other way.
            deadLink = ""
            vodTrail = ""
            lastWasHls = false
            // Episodes: always start the OTT Navigator way (file record first); movies use what this portal remembered.
            val isEpisode = try { JSONObject(raw).optString("lk").isNotBlank() } catch (e: Exception) { false }
            // Episodes never start with the "own" way (TIPTOP always refuses it; FIERCE uses its own build 42 code).
            val ownFirst = if (isEpisode) false else (vodMode == "own") != stbOrder
            if (ownFirst) {
                val own = ownLink(cmd, raw)
                if (own != null) return own
            }
            val r = vodLink(cmd, id, raw)
            if (r != null) { lastModeUsed = "rec"; return r }
            if (!ownFirst) { val o = ownLink(cmd, raw); if (o != null) return o }
            // Every server offered was unreachable: return one anyway so the player shows the real error.
            return deadLink.ifEmpty { null }
        }
        val type = if (vod) "vod" else "itv"
        for (attempt in 0..1) {
            try {
                val js = call("type=$type&action=create_link&cmd=${enc(cmd)}&series=&forced_storage=0&disable_ad=0&download=0&force_ch_link_check=0")
                val c = ((js as? JSONObject)?.optString("cmd") ?: "").replace(macTag, mac)
                val m = UrlMatch.find(c)
                if (m != null) return m.value
            } catch (e: Exception) {
            }
            if (attempt == 0) {
                try { connect() } catch (e: Exception) { }
            }
        }
        val direct = UrlMatch.find(cmd.replace(macTag, mac))?.value
        return if (direct != null && !direct.contains("localhost")) direct else null
    }

    private fun progs(a: JSONArray?): List<Program> {
        if (a == null) return emptyList()
        val l = ArrayList<Program>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val s = o.optLong("start_timestamp", o.optLong("start", 0))
            val e = o.optLong("stop_timestamp", o.optLong("end", 0))
            if (e > s) l.add(Program(o.optString("name"), s, e, o.optString("id"), o.optString("real_id"), o.optString("descr").let { if (it == "null") "" else it.take(500) }))
        }
        l.sortBy { it.start }
        return l
    }

    private fun str(r: JsonReader): String {
        return when (r.peek()) {
            JsonToken.STRING, JsonToken.NUMBER -> r.nextString()
            JsonToken.BOOLEAN -> r.nextBoolean().toString()
            JsonToken.NULL -> { r.nextNull(); "" }
            else -> { r.skipValue(); "" }
        }
    }

    private fun readProgs(r: JsonReader, minStop: Long): List<Program> {
        val l = ArrayList<Program>()
        r.beginArray()
        while (r.hasNext()) {
            if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
            var name = ""
            var s = 0L
            var e = 0L
            var id = ""
            var real = ""
            var descr = ""
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "name" -> name = str(r)
                    "start_timestamp" -> s = str(r).toLongOrNull() ?: 0L
                    "stop_timestamp" -> e = str(r).toLongOrNull() ?: 0L
                    "id" -> id = str(r)
                    "real_id" -> real = str(r)
                    "descr" -> descr = str(r).take(500)
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (e > s) epgRawCount++
            if (e > s && e >= minStop) l.add(Program(name.take(90), s, e, id, real, descr))
        }
        r.endArray()
        l.sortBy { it.start }
        return l
    }

    /** Streams the guide data straight from the network so it never sits in memory as one huge string. */
    /**
     * The whole guide (get_epg_info). If 12 hours comes back empty it is asked again the portal program's ways: for the
     * hours the portal's profile says, then for 3 (MAG200). Portals that give no full guide at all get it channel by
     * channel as the channels are shown (shortEpg), as the portal's own program does on screen.
     */
    /** Programs the last full-guide download held before old ones were dropped (all old = a frozen guide). */
    @Volatile private var epgRawCount = 0
    /** The portal's full guide is frozen in the past (IPGuys: get_epg_info only has shows from weeks ago). */
    @Volatile var epgStale = false

    fun epg(): Map<String, List<Program>> {
        ensure()
        epgStale = false
        // 12 hours first (what has always worked on TIPTOP and FIERCE), then the portal's own number, then 3.
        val periods = LinkedHashSet<Int>()
        periods.add(12)
        if (epgPeriod in 1..72) periods.add(epgPeriod)
        periods.add(3)
        for (p in periods) {
            epgRawCount = 0
            val out = try { epgFor(p) } catch (e: Exception) { emptyMap() }
            // Counts only if at least one channel has a program; a reply listing channels with no programs ("1381":[]) is not a guide.
            if (out.values.any { it.isNotEmpty() }) return out
            // Full of programs, all of them long over: the portal's full guide is frozen. Other periods give the same
            // old data (several MB each), so stop here; the channel-by-channel guide is what works on this portal.
            if (epgRawCount > 0) { epgStale = true; return emptyMap() }
        }
        return emptyMap()
    }

    private fun epgFor(period: Int): Map<String, List<Program>> {
        val out = HashMap<String, List<Program>>()
        val c = openFollow("$loadUrl?type=itv&action=get_epg_info&period=$period&JsHttpRequest=1-xml")
        try {
            if (c.responseCode >= 400) return out
            val r = JsonReader(InputStreamReader(c.inputStream, "UTF-8"))
            r.isLenient = true
            val minStop = System.currentTimeMillis() / 1000 - 7200
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() == "js" && r.peek() == JsonToken.BEGIN_OBJECT) {
                    r.beginObject()
                    while (r.hasNext()) {
                        if (r.nextName() == "data" && r.peek() == JsonToken.BEGIN_OBJECT) {
                            r.beginObject()
                            while (r.hasNext()) {
                                val k = r.nextName()
                                if (r.peek() == JsonToken.BEGIN_ARRAY) out[k] = readProgs(r, minStop) else r.skipValue()
                            }
                            r.endObject()
                        } else r.skipValue()
                    }
                    r.endObject()
                } else r.skipValue()
            }
            r.endObject()
        } finally {
            c.disconnect()
        }
        return out
    }

    fun shortEpg(chId: String): List<Program> {
        ensure()
        val js = call("type=itv&action=get_short_epg&ch_id=${enc(chId)}&size=10")
        // Usually a list; some portals wrap it as {"data": [...]}.
        return progs((js as? JSONArray) ?: (js as? JSONObject)?.optJSONArray("data"))
    }

    private fun slimItem(o: JSONObject): String {
        val skip = setOf("description", "screenshot_uri", "actors", "director", "o_name", "old_name", "name", "id", "cmd")
        val slim = JSONObject()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (k in skip) continue
            val sv = o.opt(k)?.toString() ?: ""
            if (sv.isBlank() || sv == "0" || sv == "[]" || sv == "null") continue
            slim.put(k, o.opt(k))
        }
        // Not cut short: a cut would break the episode-number list some portals keep here ("series": [1,2,3...]).
        return slim.toString()
    }

    fun vodChildren(query: String): List<JSONObject> {
        ensure()
        val out = ArrayList<JSONObject>()
        for (p in 1..8) {
            val js = call("type=vod&action=get_ordered_list&$query&p=$p&sortby=added") as? JSONObject ?: break
            val data = js.optJSONArray("data") ?: break
            if (data.length() == 0) break
            for (i in 0 until data.length()) {
                val o = data.optJSONObject(i)
                if (o != null) out.add(o)
            }
            val total = js.optInt("total_items", 0)
            if (total <= 0 || out.size >= total) break
        }
        return out
    }

    fun vodCategories(): List<Genre> {
        ensure()
        val js = call("type=vod&action=get_categories") as? JSONArray ?: return emptyList()
        val out = ArrayList<Genre>()
        for (i in 0 until js.length()) {
            val o = js.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id == "*" || id.isEmpty()) continue
            out.add(Genre(id, o.optString("title")))
        }
        return out
    }

    /** Returns (movies on this page, total pages). Series entries are skipped. */
    fun vodList(cat: String, page: Int, query: String): Pair<List<Channel>, Int> {
        ensure()
        var q = "type=vod&action=get_ordered_list&category=${enc(cat)}&sortby=$vodSort&p=$page"
        if (query.isNotBlank()) q += "&search=${enc(query.trim())}"
        val js = call(q) as? JSONObject ?: return Pair(emptyList(), page)
        val data = js.optJSONArray("data") ?: return Pair(emptyList(), page)
        val total = js.optInt("total_items", 0)
        vodTotal = total
        val per = maxOf(1, js.optInt("max_page_items", data.length()))
        val pages = if (total > 0) (total + per - 1) / per else if (data.length() > 0) page + 1 else page
        val out = ArrayList<Channel>()
        for (i in 0 until data.length()) {
            val o = data.optJSONObject(i) ?: continue
            val info = listOf(o.optString("year"), o.optString("description"))
                .filter { it.isNotBlank() && it != "null" }.joinToString("  -  ")
            out.add(
                Channel(
                    o.optString("id"), 0, o.optString("name"), o.optString("cmd"),
                    o.optString("screenshot_uri"), if (o.optString("is_series") == "1" || (o.optJSONArray("series")?.length() ?: 0) > 0) "series" else "", 0, true, info,
                    slimItem(o)
                )
            )
        }
        return Pair(out, pages)
    }

    /** Last portal answer while loading catch-up, shown on screen when nothing is found. */
    @Volatile var archiveDiag = ""

    fun archiveLink(p: Program): String? {
        ensure()
        val ids = listOf(p.id, p.realId).filter { it.isNotBlank() && it != "null" }.distinct()
        if (ids.isEmpty()) {
            archiveDiag = "this program has no recording id from the portal (" + p.title.take(30) + ")"
            return null
        }
        val tails = listOf(
            "&series=&forced_storage=undefined&disable_ad=0&download=0&force_ch_link_check=0",
            "&series=&forced_storage=&disable_ad=0&download=0&force_ch_link_check=0",
            "&series=0&forced_storage=0&disable_ad=0&download=0"
        )
        for (attempt in 0..1) {
            for (id in ids) for (cmd in listOf("auto /media/$id.mpg", "/media/$id.mpg")) for (t in tails) {
                try {
                    val js = call("type=tv_archive&action=create_link&cmd=${enc(cmd)}$t")
                    val m = UrlMatch.find((js as? JSONObject)?.optString("cmd") ?: "")
                    if (m != null) return m.value
                    archiveDiag = lastRaw
                } catch (e: Exception) {
                    archiveDiag = e.message ?: "error"
                }
            }
            if (attempt == 0) try { connect() } catch (e: Exception) { }
        }
        return null
    }

    /** One day of past programs for a channel. Tries the usual call, then other ways portals offer it. */
    fun archiveDay(chId: String, date: String): List<Program> {
        ensure()
        val out = ArrayList<Program>()
        // MAG boxes / STBEmu ask the "epg" module for a day's programs (with catch-up ids); some portals use "itv".
        for (type in listOf("epg", "itv")) {
            for (p in 1..20) {
                val js = try { call("type=$type&action=get_simple_data_table&ch_id=${enc(chId)}&fav=0&date=$date&p=$p") as? JSONObject } catch (e: Exception) { archiveDiag = e.message ?: ""; null } ?: break
                val data = js.optJSONArray("data") ?: break
                if (data.length() == 0) break
                out.addAll(progs(data))
                val total = js.optInt("total_items", 0)
                if (total <= 0 || out.size >= total) break
            }
            if (out.isNotEmpty()) break
            archiveDiag = "simple_data_table($type): " + lastRaw
        }
        if (out.isEmpty()) {
            // Some portals number pages from 0.
            try {
                val js = call("type=itv&action=get_simple_data_table&ch_id=${enc(chId)}&fav=0&date=$date&p=0") as? JSONObject
                out.addAll(progs(js?.optJSONArray("data")))
            } catch (e: Exception) {
            }
        }
        if (out.isEmpty()) {
            // Whole stored guide for the channel, then keep only the wanted day.
            try {
                val js = call("type=epg&action=get_all_program_for_ch&ch_id=${enc(chId)}")
                val arr = (js as? JSONArray) ?: (js as? JSONObject)?.optJSONArray("data")
                val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                out.addAll(progs(arr).filter { fmt.format(java.util.Date(it.start * 1000)) == date })
                if (out.isEmpty()) archiveDiag += " | all_program: " + lastRaw
            } catch (e: Exception) {
            }
        }
        // (Removed: asking for a whole week of guide for ALL channels. On TIPTOP that answer is about 190 MB and
        //  crashed the app with "out of memory" - seen in the crash report.)
        return out.distinctBy { it.start }.sortedBy { it.start }
    }

    fun posterUrl(p: String): String? {
        if (p.isBlank() || p == "null") return null
        if (p.startsWith("http")) return p
        return if (p.startsWith("/")) origin + p else "$origin/$p"
    }

    fun logoUrl(logo: String): String? {
        if (logo.isBlank()) return null
        if (logo.startsWith("http")) return logo
        if (logo.startsWith("/")) return origin + logo
        return "$origin/stalker_portal/misc/logos/320/$logo"
    }
}


/**
 * Pulls the stream address out of a portal reply such as "ffmpeg http://host/Movie Name (2019).mkv".
 * Movie file names often contain spaces: cutting at the first space (the old way) gave a broken
 * address and the server answered 404. Spaces are kept and encoded instead.
 */
object UrlMatch {
    class M(val value: String)

    fun find(s: String?): M? {
        if (s.isNullOrBlank()) return null
        val i = s.indexOf("http://").let { a -> val b = s.indexOf("https://"); if (a < 0) b else if (b < 0) a else minOf(a, b) }
        if (i < 0) return null
        var u = s.substring(i).trim()
        // Drop trailing player options like " position:0 media_len:5400" that some portals append.
        u = u.replace(Regex("(\\s+(position|media_len|duration|timeshift|archive|start|stop):\\S*)+$"), "").trim()
        u = u.replace(" ", "%20").replace("\"", "%22")
        return M(u)
    }
}
