package com.turktv.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Episode(var title: String, var sources: MutableList<String>)

class Season(var name: String, var episodes: MutableList<Episode>)

/** kind: 0 = kanal, 1 = film, 2 = dizi */
class Item(
    val kind: Int,
    var title: String,
    var categories: MutableList<String> = mutableListOf(),
    var sources: MutableList<String> = mutableListOf(),
    var seasons: MutableList<Season> = mutableListOf()
)

class Library {
    val sections: Array<MutableList<Item>> =
        arrayOf(mutableListOf(), mutableListOf(), mutableListOf())
    val tabOrder: Array<MutableList<String>> =
        arrayOf(mutableListOf(), mutableListOf(), mutableListOf())

    fun isEmpty(): Boolean = sections.all { it.isEmpty() }

    /** Sekme adları: önce kayıtlı sıra, sonra ilk görünme sırası. */
    fun categories(kind: Int): List<String> {
        val present = LinkedHashSet<String>()
        for (item in sections[kind]) for (c in item.categories) present.add(c)
        val out = ArrayList<String>()
        for (c in tabOrder[kind]) if (present.contains(c) && !out.contains(c)) out.add(c)
        for (c in present) if (!out.contains(c)) out.add(c)
        return out
    }

    fun toJson(): String {
        val root = JSONObject()
        val tabs = JSONObject()
        for (k in 0..2) {
            tabs.put(SECTION_KEYS[k], JSONArray(categories(k)))
            val arr = JSONArray()
            for (item in sections[k]) arr.put(itemToJson(item))
            root.put(SECTION_KEYS[k], arr)
        }
        root.put("tabs", tabs)
        return root.toString(2)
    }

    private fun itemToJson(item: Item): JSONObject {
        val o = JSONObject()
        o.put(if (item.kind == 0) "name" else "title", item.title)
        o.put("category", JSONArray(item.categories))
        if (item.kind == 2) {
            val seasons = JSONArray()
            for (s in item.seasons) {
                val so = JSONObject()
                so.put("name", s.name)
                val eps = JSONArray()
                for (e in s.episodes) {
                    val eo = JSONObject()
                    eo.put("title", e.title)
                    eo.put("sources", JSONArray(e.sources))
                    eps.put(eo)
                }
                so.put("episodes", eps)
                seasons.put(so)
            }
            o.put("seasons", seasons)
        } else {
            o.put("sources", JSONArray(item.sources))
        }
        return o
    }

    companion object {
        val SECTION_KEYS = arrayOf("channels", "movies", "series")

        /** Silinmesi istenen kanallar: liste nereden gelirse gelsin gösterilmez. */
        private val REMOVED = setOf(
            "Kanal 7 Avrupa", "A News", "FB TV", "TJK TV 2", "Zarok TV", "Med Muzik",
            "Al-Zahra TV Turkic", "Semerkand TV", "Lalegul TV", "4U TV", "Almahriah TV", "ARAS TV",
            "Bir TV", "Edessa TV", "Guneydogu TV", "Mekameleen TV", "Meltem TV", "Moj TV",
            "On4 TV", "Saban TV", "TV Den"
        )

        fun fromJson(text: String): Library {
            val root = JSONObject(text)
            val lib = Library()
            for (k in 0..2) {
                val arr = root.optJSONArray(SECTION_KEYS[k]) ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val item = parseItem(k, o)
                    if (item != null && !(k == 0 && item.title in REMOVED)) lib.sections[k].add(item)
                }
            }
            val tabs = root.optJSONObject("tabs")
            if (tabs != null) {
                for (k in 0..2) {
                    val arr = tabs.optJSONArray(SECTION_KEYS[k]) ?: continue
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i).trim()
                        if (s.isNotEmpty()) lib.tabOrder[k].add(s)
                    }
                }
            }
            return lib
        }

        private fun readStrings(o: JSONObject, vararg keys: String): MutableList<String> {
            val out = mutableListOf<String>()
            for (k in keys) {
                val v = o.opt(k) ?: continue
                if (v is JSONArray) {
                    for (i in 0 until v.length()) {
                        val s = v.optString(i).trim()
                        if (s.isNotEmpty()) out.add(s)
                    }
                } else if (v is String) {
                    val s = v.trim()
                    if (s.isNotEmpty()) out.add(s)
                }
                if (out.isNotEmpty()) break
            }
            return out
        }

        private fun readCategories(o: JSONObject): MutableList<String> {
            val out = mutableListOf<String>()
            for (k in arrayOf("category", "categories")) {
                val v = o.opt(k) ?: continue
                if (v is JSONArray) {
                    for (i in 0 until v.length()) {
                        val s = v.optString(i).trim()
                        if (s.isNotEmpty() && !out.contains(s)) out.add(s)
                    }
                } else if (v is String) {
                    for (part in v.split(",")) {
                        val s = part.trim()
                        if (s.isNotEmpty() && !out.contains(s)) out.add(s)
                    }
                }
                if (out.isNotEmpty()) break
            }
            return out
        }

        private fun parseItem(kind: Int, o: JSONObject): Item? {
            if (!o.optBoolean("enabled", true)) return null
            var title = o.optString("title").trim()
            if (title.isEmpty()) title = o.optString("name").trim()
            if (title.isEmpty()) return null
            val item = Item(kind, title)
            item.categories = readCategories(o)
            if (kind == 2) {
                val arr = o.optJSONArray("seasons") ?: return null
                for (i in 0 until arr.length()) {
                    val so = arr.optJSONObject(i) ?: continue
                    val eps = so.optJSONArray("episodes") ?: continue
                    var sName = so.optString("name").trim()
                    if (sName.isEmpty()) sName = "${i + 1}. Sezon"
                    val season = Season(sName, mutableListOf())
                    for (j in 0 until eps.length()) {
                        val eo = eps.optJSONObject(j) ?: continue
                        var eTitle = eo.optString("title").trim()
                        if (eTitle.isEmpty()) eTitle = "${j + 1}. Bölüm"
                        val src = readStrings(eo, "sources", "source", "url")
                        if (src.isNotEmpty()) season.episodes.add(Episode(eTitle, src))
                    }
                    if (season.episodes.isNotEmpty()) item.seasons.add(season)
                }
                if (item.seasons.isEmpty()) return null
            } else {
                item.sources = readStrings(o, "sources", "source", "url")
                if (item.sources.isEmpty()) return null
            }
            return item
        }

        /** Dizi düzenleme metni:  "# 1. Sezon"  ve  "1. Bölüm | adres1 | adres2" */
        fun seasonsToText(seasons: List<Season>): String {
            val sb = StringBuilder()
            for (s in seasons) {
                sb.append("# ").append(s.name).append("\n")
                for (e in s.episodes) {
                    sb.append(e.title)
                    for (src in e.sources) sb.append(" | ").append(src)
                    sb.append("\n")
                }
            }
            return sb.toString().trimEnd()
        }

        fun textToSeasons(text: String): MutableList<Season> {
            val out = mutableListOf<Season>()
            var cur: Season? = null
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#")) {
                    var name = line.substring(1).trim()
                    if (name.isEmpty()) name = "${out.size + 1}. Sezon"
                    cur = Season(name, mutableListOf())
                    out.add(cur)
                    continue
                }
                val parts = line.split("|").map { it.trim() }
                val title = parts[0]
                val sources = parts.drop(1).filter { it.isNotEmpty() }.toMutableList()
                if (title.isEmpty() || sources.isEmpty()) continue
                if (cur == null) {
                    cur = Season("1. Sezon", mutableListOf())
                    out.add(cur)
                }
                cur.episodes.add(Episode(title, sources))
            }
            return out.filter { it.episodes.isNotEmpty() }.toMutableList()
        }
    }
}

object Config {
    var listUrl: String = ""
    var updateRepo: String = ""

    fun load(ctx: Context) {
        try {
            val text = ctx.assets.open("config.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val o = JSONObject(text)
            listUrl = o.optString("listUrl").trim()
            updateRepo = o.optString("updateRepo").trim()
        } catch (e: Exception) {
            // yapılandırma yok: varsayılanlarla devam
        }
    }
}

object LibraryStore {
    private const val CACHE = "library_cache.json"

    @Volatile
    var current: Library = Library()

    @Volatile
    var version: Int = 0

    /** Telefonda son düzenleme zamanı: hemen ardından eski kopyayı indirip ezmemek için. */
    @Volatile
    var localEditAt: Long = 0L

    @Volatile
    private var lastRaw: String = ""

    private fun assetText(ctx: Context): String =
        ctx.assets.open("list.json").bufferedReader(Charsets.UTF_8).use { it.readText() }

    /** Önce cihazdaki son çalışan liste, yoksa uygulamanın içindeki varsayılan liste. */
    fun loadInitial(ctx: Context) {
        var lib: Library? = null
        val cache = File(ctx.filesDir, CACHE)
        // Uygulama güncellendiyse eski saklanan liste yeni listeyi ezmesin.
        val updatedAt = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
        if (cache.exists() && cache.lastModified() < updatedAt) cache.delete()
        if (cache.exists()) {
            try {
                val raw = cache.readText(Charsets.UTF_8)
                val l = Library.fromJson(raw)
                if (!l.isEmpty()) {
                    lib = l
                    lastRaw = raw
                }
            } catch (e: Exception) {
                // bozuk önbellek: yok say
            }
        }
        if (lib == null) {
            try {
                lib = Library.fromJson(assetText(ctx))
            } catch (e: Exception) {
                lib = Library()
            }
        }
        current = lib ?: Library()
        version++
    }

    fun replace(ctx: Context, lib: Library, jsonText: String) {
        try {
            val cache = File(ctx.filesDir, CACHE)
            val tmp = File(ctx.filesDir, "$CACHE.tmp")
            tmp.writeText(jsonText, Charsets.UTF_8)
            if (!tmp.renameTo(cache)) {
                cache.writeText(jsonText, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            // yazılamazsa bellekteki liste yine de kullanılır
        }
        current = lib
        lastRaw = jsonText
        version++
    }

    /** Dış listeyi arka planda indirir. Bozuk ya da boş dosya yok sayılır, eski liste kalır. */
    fun fetchRemote(ctx: Context, url: String, onDone: () -> Unit) {
        val appCtx = ctx.applicationContext
        Thread {
            try {
                val sep = if (url.contains("?")) "&" else "?"
                val text = Net.get(url + sep + "_=" + System.currentTimeMillis())
                if (text == lastRaw) return@Thread
                val lib = Library.fromJson(text)
                if (!lib.isEmpty()) {
                    replace(appCtx, lib, text)
                    onDone()
                }
            } catch (e: Exception) {
                // internet yok ya da dosya bozuk: eldeki liste ile devam
            }
        }.start()
    }
}
