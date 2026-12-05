package io.legado.app.help.ai

import com.google.gson.JsonParser
import io.legado.app.help.http.okHttpClient
import okhttp3.Request

/**
 * 地图地名库：从 fftdsh.com/map 拉取六幅沙盘的地名标注与经纬度，
 * 把 AI 概括出的地名解析为地图坐标。首次使用时联网，之后进程内复用。
 */
object PlaceGazetteer {

    data class Place(val name: String, val lon: Double, val lat: Double, val rank: Int)

    private const val BASE = "https://fftdsh.com/map/data/"
    private val FILES = listOf(
        "annotations.json",
        "annotations-yongzhou.json",
        "annotations-bingzhou.json",
        "annotations-wuchuan.json",
        "annotations-xiangzhou.json",
        "annotations-yanzhou.json",
    )
    private const val SUFFIXES = "县郡州城关镇堡寨戍津渡道路府台陵邑仓塞驿亭铺治"

    /** 站点地名库缺失但本书常见的地名，按今地坐标补充 */
    private val FALLBACKS = listOf(
        Place("马邑", 112.43, 39.32, -1),
        Place("鲁口", 115.75, 38.18, -1),
        Place("汴梁", 114.31, 34.80, -1),
        Place("浚仪", 114.31, 34.80, -1),
        Place("中山", 114.99, 38.52, -1),
        Place("卢奴", 114.99, 38.52, -1),
        Place("真定", 114.57, 38.14, -1),
        Place("巨鹿", 115.04, 37.22, -1),
        Place("信都", 115.55, 37.55, -1),
        Place("河间", 116.10, 38.44, -1),
        Place("平原", 116.42, 37.16, -1),
        Place("乐陵", 117.21, 37.73, -1),
        Place("南皮", 116.70, 38.04, -1),
        Place("濮阳", 115.03, 35.76, -1),
        Place("睢阳", 115.65, 34.41, -1),
        Place("梁国", 115.65, 34.41, -1),
        Place("谯", 115.78, 33.85, -1),
        Place("彭城", 117.18, 34.26, -1),
        Place("下邳", 117.96, 34.31, -1),
        Place("郯", 118.37, 34.61, -1),
        Place("朐", 119.13, 34.57, -1),
        Place("广陵", 119.44, 32.39, -1),
        Place("寿春", 116.79, 32.59, -1),
        Place("合肥", 117.27, 31.86, -1),
        Place("襄城", 113.49, 33.85, -1),
        Place("蓝田", 109.32, 34.15, -1),
        Place("长安", 108.94, 34.34, -1),
        Place("涿", 115.97, 39.49, -1),
        Place("范阳", 115.97, 39.49, -1),
        Place("平城", 113.30, 40.09, -1),
        Place("蓟", 116.40, 39.90, -1),
        Place("宛", 112.53, 33.00, -1),
        Place("邺", 114.35, 36.32, -1),
        Place("陈", 114.88, 33.73, 4),
    )

    @Volatile
    private var places: List<Place>? = null

    @Volatile
    private var index: Map<String, Place> = emptyMap()

    @Synchronized
    fun all(): List<Place> {
        places?.let { return it }
        val collected = ArrayList<Place>(4000)
        FILES.forEach { file -> runCatching { fetchInto(file, collected) } }
        val merged = LinkedHashMap<String, Place>()
        collected.forEach { place ->
            val old = merged[place.name]
            if (old == null || place.rank < old.rank) merged[place.name] = place
        }
        FALLBACKS.forEach { merged.putIfAbsent(it.name, it) }
        val list = merged.values.toList()
        val map = HashMap<String, Place>(list.size * 2)
        list.forEach { map.putIfAbsent(it.name, it) }
        index = map
        places = list
        return list
    }

    fun resolve(name: String): Place? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        all()
        index[trimmed]?.let { return it }
        val norm = normalize(trimmed)
        if (norm.length >= 2) index[norm]?.let { return it }
        var best: Place? = null
        var bestLen = 1
        for ((key, place) in index) {
            if (key.length <= bestLen) continue
            if (trimmed.contains(key) || (norm.length >= 2 && norm.contains(key))) {
                best = place
                bestLen = key.length
            }
        }
        return best
    }

    private fun normalize(name: String): String {
        var n = name.replace('（', '(').replace('）', ')')
        n = n.substringBefore('(').trim()
        while (n.length > 2 && n.last() in SUFFIXES) n = n.dropLast(1)
        return n
    }

    private fun fetchInto(file: String, out: MutableList<Place>) {
        val request = Request.Builder().url(BASE + file).build()
        val body = okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return
            resp.body?.string().orEmpty()
        }
        if (body.isEmpty()) return
        val root = JsonParser.parseString(body).asJsonObject
        val items = root.getAsJsonArray("items") ?: return
        items.forEach { element ->
            runCatching {
                val obj = element.asJsonObject
                val name = obj.get("name")?.asString?.trim().orEmpty()
                val lon = obj.get("lon")?.asDouble ?: return@runCatching
                val lat = obj.get("lat")?.asDouble ?: return@runCatching
                val layer = obj.get("layer")?.asString.orEmpty()
                val quality = obj.get("quality")?.asString.orEmpty()
                val rank = when {
                    layer == "curated" && quality == "exact" -> 0
                    layer == "curated" -> 1
                    quality == "exact" -> 2
                    quality == "approx" -> 3
                    else -> 4
                }
                if (name.length >= 2) out.add(Place(name, lon, lat, rank))
                obj.getAsJsonArray("aliases")?.forEach { aliasElement ->
                    val alias = runCatching { aliasElement.asString.trim() }.getOrNull().orEmpty()
                    if (alias.length >= 2) out.add(Place(alias, lon, lat, rank))
                }
            }
        }
    }
}
