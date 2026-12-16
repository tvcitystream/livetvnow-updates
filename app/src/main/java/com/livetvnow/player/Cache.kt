package com.livetvnow.player

import android.content.Context
import android.util.JsonReader
import android.util.JsonWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/** Saves the channel list so the app opens instantly. */
object Cache {
    private fun file(c: Context) = File(c.filesDir, "channels.json")

    fun save(c: Context) {
        try {
            val o = JSONObject()
            o.put("portal", Prefs.portal(c))
            o.put("mac", Prefs.mac(c))
            o.put("at", System.currentTimeMillis())
            o.put("v", 2)   // 2: catch-up marks follow the portal's own yes/no flag
            val g = JSONArray()
            for (x in Store.genres) g.put(JSONObject().put("id", x.id).put("t", x.title))
            val ch = JSONArray()
            for (x in Store.channels) {
                ch.put(
                    JSONObject().put("id", x.id).put("n", x.number).put("name", x.name)
                        .put("cmd", x.cmd).put("logo", x.logo).put("g", x.genreId).put("a", x.archiveDays).put("r", x.raw).put("x", x.xmltvId)
                )
            }
            o.put("genres", g)
            o.put("channels", ch)
            file(c).writeText(o.toString())
            Store.cacheAt = System.currentTimeMillis()
        } catch (e: Exception) {
        }
    }

    fun load(c: Context, portal: String, mac: String): Boolean {
        try {
            val f = file(c)
            if (!f.exists()) return false
            val o = JSONObject(f.readText())
            if (o.optString("portal") != portal || o.optString("mac") != mac) return false
            // Saved by an older version, whose catch-up marks came from the old rule: loaded fresh from the portal once.
            if (o.optInt("v", 0) < 2) return false
            val ga = o.optJSONArray("genres") ?: return false
            val ca = o.optJSONArray("channels") ?: return false
            val genres = ArrayList<Genre>()
            for (i in 0 until ga.length()) {
                val x = ga.optJSONObject(i) ?: continue
                genres.add(Genre(x.optString("id"), x.optString("t")))
            }
            val chans = ArrayList<Channel>()
            for (i in 0 until ca.length()) {
                val x = ca.optJSONObject(i) ?: continue
                chans.add(
                    Channel(
                        x.optString("id"), x.optInt("n"), x.optString("name"), x.optString("cmd"),
                        x.optString("logo"), x.optString("g"), x.optInt("a", 0), raw = x.optString("r"), xmltvId = x.optString("x")
                    )
                )
            }
            if (chans.isEmpty()) return false
            // Saved by a version that didn't keep each channel's guide ID (needed for regional guide times):
            // loaded fresh from the portal once instead.
            if (ca.optJSONObject(0)?.has("x") != true) return false
            Store.genres = genres
            Store.channels = chans
            Store.epg.clear()
            Store.epgAt = 0L
            Store.cacheAt = o.optLong("at", 0L)
            return true
        } catch (e: Exception) {
            return false
        }
    }

    private fun epgFile(c: Context) = File(c.filesDir, "epg.json")

    fun saveEpg(c: Context, snap: Map<String, List<Program>>, at: Long) {
        try {
            val tmp = File(c.filesDir, "epg.tmp")
            JsonWriter(OutputStreamWriter(FileOutputStream(tmp), "UTF-8")).use { w ->
                w.beginObject()
                // Whose guide this is: it is only loaded again for the same portal and MAC.
                w.name("portal").value(Prefs.portal(c))
                w.name("mac").value(Prefs.mac(c))
                w.name("at").value(at)
                // Saved with regional channels already moved to their own times (older saves weren't: not reused).
                w.name("gs").value(1)
                w.name("d").beginObject()
                for ((k, list) in snap) {
                    w.name(k).beginArray()
                    for (p in list) {
                        w.beginArray()
                        w.value(p.start)
                        w.value(p.stop)
                        w.value(p.title)
                        w.value(p.id)
                        w.value(p.realId)
                        w.value(p.desc)
                        w.endArray()
                    }
                    w.endArray()
                }
                w.endObject()
                w.endObject()
            }
            tmp.renameTo(epgFile(c))
        } catch (e: Exception) {
        }
    }

    fun loadEpg(c: Context): Boolean {
        try {
            val f = epgFile(c)
            if (!f.exists()) return false
            val map = HashMap<String, List<Program>>()
            var at = 0L
            var owner = ""
            var ownerMac = "\u0000"
            var gs = 0
            JsonReader(InputStreamReader(FileInputStream(f), "UTF-8")).use { r ->
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "portal" -> owner = r.nextString()
                        "mac" -> ownerMac = r.nextString()
                        "at" -> at = r.nextLong()
                        "gs" -> gs = r.nextInt()
                        "d" -> {
                            r.beginObject()
                            while (r.hasNext()) {
                                val k = r.nextName()
                                val l = ArrayList<Program>()
                                r.beginArray()
                                while (r.hasNext()) {
                                    r.beginArray()
                                    val s = r.nextLong()
                                    val e = r.nextLong()
                                    val t = r.nextString()
                                    val id = r.nextString()
                                    val re = r.nextString()
                                    val ds = if (r.hasNext()) r.nextString() else ""
                                    r.endArray()
                                    l.add(Program(t, s, e, id, re, ds))
                                }
                                r.endArray()
                                map[k] = l
                            }
                            r.endObject()
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
            if (map.isEmpty()) return false
            // A guide saved for another profile (or by an older version, which didn't say whose it was) is not used:
            // it would hide this profile's own guide for hours.
            if (owner != Prefs.portal(c) || ownerMac != Prefs.mac(c)) return false
            // Saved before regional channels were moved to their own times: downloaded again instead.
            if (gs != 1) return false
            Store.epg.clear()
            Store.epg.putAll(map)
            Store.epgAt = at
            return true
        } catch (e: Exception) {
            return false
        }
    }
}
