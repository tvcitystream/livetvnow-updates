package com.livetvnow.player

import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Networking for video streams.
 *
 * TIPTOP sends many videos on to servers named like "rt-vod-load7.xxx-cdn.org". Home routers, internet providers
 * and family filters often block names containing "xxx" by answering with a wrong address, so the video never
 * connects. OTT Navigator has its own secure DNS built in (seen in its app), which is why it plays them.
 * This client does the same: it looks names up through secure DNS (Cloudflare, then Google) and only falls back
 * to the device's normal lookup if those fail. IPv4 addresses are tried first.
 */
object Net {
    private fun v4first(l: List<InetAddress>) = l.filterIsInstance<Inet4Address>() + l.filter { it !is Inet4Address }

    private val isIp = Regex("^[0-9.]+$|:")

    private val bootstrap: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    }

    private val cloudflare: Dns by lazy {
        DnsOverHttps.Builder().client(bootstrap)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("1.0.0.1"))
            .build()
    }

    private val google: Dns by lazy {
        DnsOverHttps.Builder().client(bootstrap)
            .url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("8.8.4.4"))
            .build()
    }

    /** Device DNS, IPv4 first (portal requests). */
    val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = v4first(Dns.SYSTEM.lookup(hostname))
    }

    private val cache = HashMap<String, Pair<List<InetAddress>, Long>>()

    /**
     * Video DNS: the device's own answer FIRST, then Google's secure-DNS answer as a backup address.
     * OkHttp tries the addresses in order and moves to the next one if a connection fails, so:
     *  - normally the video goes to the server the provider meant for this area (the device's answer), and
     *  - if that address doesn't answer (e.g. 23.235.200.54 timing out on this home connection),
     *    it falls through to Google's answer (93.93.11.134 for TIPTOP's series server) instead of failing.
     * Google first was wrong for everyone: its server is missing some episode files ("No such file", 404).
     */
    val videoDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (isIp.containsMatchIn(hostname)) return Dns.SYSTEM.lookup(hostname)
            val now = System.currentTimeMillis()
            synchronized(cache) { cache[hostname]?.let { if (now - it.second < 300_000L) return it.first } }
            val sys = try { v4first(Dns.SYSTEM.lookup(hostname)) } catch (e: Exception) { emptyList() }
            var sec: List<InetAddress> = emptyList()
            for (d in listOf(google, cloudflare)) {
                try {
                    val r = d.lookup(hostname)
                    if (r.isNotEmpty()) { sec = v4first(r); break }
                } catch (e: Exception) {
                }
            }
            val all = (sys + sec).distinctBy { it.hostAddress }
            if (all.isEmpty()) return Dns.SYSTEM.lookup(hostname)
            synchronized(cache) { cache[hostname] = Pair(all, now) }
            return all
        }
    }

    /**
     * Client for portal requests, IPv4 first like the video requests. If the portal were reached over IPv6 while
     * videos go over IPv4, the provider would see two different addresses for one box; panels that only let a
     * MAG play from the address it logged in from then refuse the video (TIPTOP's series server answers 403).
     */
    val portal: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(dns)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(videoDns)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** Video data source: the same User-Agent OTT Navigator sends for videos, plus the MAC cookie. */
    /**
     * Name STBEmu's video engine (ffmpeg) sends - seen in a traffic recording of STBEmu playing a TIPTOP episode.
     * With it, TIPTOP sends the video to rt-vod-load16.packetcdn.me; with a MAG name it sends rt-vod-load7.xxx-cdn.org,
     * which doesn't answer some connections and is missing files.
     */
    const val FFMPEG_UA = "Lavf53.32.100"

    /** Video requests for non-FIERCE portals (the player sets the device name per item: ffmpeg's for movies/episodes). */
    @Suppress("UNUSED_PARAMETER")
    fun dataSource(mac: String): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(client)
            .setUserAgent(FFMPEG_UA)

    /** What the device's DNS and secure DNS each say for a host (for the diagnostics screen). */
    fun addresses(host: String): String {
        fun show(f: () -> List<InetAddress>) = try { f().joinToString(",") { it.hostAddress ?: "?" }.take(60) } catch (e: Exception) { "fail" }
        if (isIp.containsMatchIn(host)) return host
        return "device DNS " + show { Dns.SYSTEM.lookup(host) } + " / Google secure DNS " + show { google.lookup(host) }
    }
}
