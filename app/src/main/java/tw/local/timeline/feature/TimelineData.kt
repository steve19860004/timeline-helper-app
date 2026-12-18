package tw.local.timeline.feature

import android.util.JsonReader
import android.util.JsonToken
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 讀取 Google 地圖時間軸匯出檔（全部在手機本機處理，不上傳）。
 * 支援：Android 裝置上匯出的 Timeline.json、iPhone 匯出的 location-history.json、舊版 Takeout 的 Records.json。
 * 用串流方式讀，幾十 MB 的檔案也不會一次塞進記憶體。
 */
object TimelineData {

    class Pt(val t: Long, val lat: Double, val lng: Double, val visit: Boolean = false)
    class Visit(val start: Long, val end: Long, val lat: Double, val lng: Double, val type: String, val placeId: String)
    class Stats(val days: Int, val first: LocalDate?, val last: LocalDate?, val points: Int, val visits: Int)

    @Volatile var points: List<Pt> = emptyList(); private set
    @Volatile var visits: List<Visit> = emptyList(); private set
    @Volatile private var loaded = false
    val zone: ZoneId get() = ZoneId.systemDefault()

    // ---------------- 解析 ----------------
    private class Seg(val parent: Seg?) {
        var start: Long? = null; var end: Long? = null
        var loc: DoubleArray? = null
        fun st(): Long? = start ?: parent?.st()
        fun en(): Long? = end ?: parent?.en()
    }
    private class RP(val lat: Double, val lng: Double, val time: Long?, val offMin: Double?, val seg: Seg, val atEnd: Boolean)
    private class RV(val lat: Double, val lng: Double, val seg: Seg, val type: String, val placeId: String)

    private class Ctx { val rps = ArrayList<RP>(); val rvs = ArrayList<RV>() }

    private val coordRe = Regex("(-?\\d{1,3}(?:\\.\\d+)?)\\s*°?\\s*,\\s*(-?\\d{1,3}(?:\\.\\d+)?)")

    fun coords(s: String?): DoubleArray? {
        if (s == null) return null
        val m = coordRe.find(s.removePrefix("geo:")) ?: return null
        val a = m.groupValues[1].toDoubleOrNull() ?: return null
        val b = m.groupValues[2].toDoubleOrNull() ?: return null
        if (a < -90 || a > 90 || b < -180 || b > 180 || (a == 0.0 && b == 0.0)) return null
        return doubleArrayOf(a, b)
    }

    fun time(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        s.toLongOrNull()?.let { return if (it > 100_000_000_000L) it else it * 1000 }
        return runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
    }

    private val SKIP = setOf("rawSignals", "userLocationProfile", "timelineMemory")

    private fun value(r: JsonReader, key: String?, seg: Seg, c: Ctx): String? = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> { obj(r, key, seg, c); null }
        JsonToken.BEGIN_ARRAY -> { r.beginArray(); while (r.hasNext()) value(r, key, seg, c); r.endArray(); null }
        JsonToken.STRING, JsonToken.NUMBER -> r.nextString()
        JsonToken.BOOLEAN -> r.nextBoolean().toString()
        JsonToken.NULL -> { r.nextNull(); null }
        else -> { r.skipValue(); null }
    }

    private fun obj(r: JsonReader, key: String?, parent: Seg, c: Ctx) {
        val seg = Seg(parent)
        val f = HashMap<String, String>()
        r.beginObject()
        while (r.hasNext()) {
            val n = r.nextName()
            if (n in SKIP) { r.skipValue(); continue }
            value(r, n, seg, c)?.let { f[n] = it }
        }
        r.endObject()
        time(f["startTime"])?.let { seg.start = it }
        time(f["endTime"])?.let { seg.end = it }

        // 軌跡點（Android / iPhone）
        coords(f["point"])?.let { p ->
            c.rps += RP(p[0], p[1], time(f["time"]), f["durationMinutesOffsetFromStartTime"]?.toDoubleOrNull(), parent, false)
        }
        // 舊版 Records.json
        val la = f["latitudeE7"]?.toDoubleOrNull(); val lo = f["longitudeE7"]?.toDoubleOrNull()
        if (la != null && lo != null) coords("${la / 1e7},${lo / 1e7}")?.let { p ->
            c.rps += RP(p[0], p[1], time(f["timestamp"]) ?: time(f["timestampMs"]), null, parent, false)
        }
        // 停留地點：Android 是 placeLocation:{latLng}，iPhone 是 placeLocation:"geo:…"
        if (key == "placeLocation") coords(f["latLng"])?.let { parent.loc = it }
        if (key == "topCandidate") {
            val loc = coords(f["placeLocation"]) ?: seg.loc
            if (loc != null) c.rvs += RV(loc[0], loc[1], seg, f["semanticType"] ?: "", f["placeId"] ?: f["placeID"] ?: "")
        }
        // 移動的起點／終點
        if ((key == "start" || key == "end")) coords(f["latLng"])?.let { p -> c.rps += RP(p[0], p[1], null, null, parent, key == "end") }
        if (key == "activity") {
            coords(f["start"])?.let { p -> c.rps += RP(p[0], p[1], null, null, seg, false) }
            coords(f["end"])?.let { p -> c.rps += RP(p[0], p[1], null, null, seg, true) }
        }
    }

    /** 解析匯出檔並存成本機快取；回傳統計 */
    fun importFile(input: InputStream, cacheFile: File): Stats {
        val c = Ctx()
        JsonReader(InputStreamReader(BufferedInputStream(input, 1 shl 16), Charsets.UTF_8)).use { r ->
            r.isLenient = true
            value(r, null, Seg(null), c)
        }
        val pts = ArrayList<Pt>(c.rps.size + c.rvs.size * 2)
        for (p in c.rps) {
            val t = p.time
                ?: p.offMin?.let { off -> p.seg.st()?.let { it + (off * 60_000).toLong() } }
                ?: (if (p.atEnd) p.seg.en() else p.seg.st())
                ?: continue
            pts += Pt(t, p.lat, p.lng)
        }
        val vs = ArrayList<Visit>(c.rvs.size)
        for (v in c.rvs) {
            val s = v.seg.st() ?: continue
            val e = v.seg.en() ?: s
            vs += Visit(s, maxOf(s, e), v.lat, v.lng, v.type, v.placeId)
        }
        if (pts.isEmpty() && vs.isEmpty()) throw IllegalArgumentException("檔案裡找不到時間軸資料，請確認選的是「匯出時間軸資料」產生的 JSON 檔")
        pts.sortBy { it.t }
        vs.sortBy { it.start }
        save(cacheFile, pts, vs)
        points = pts; visits = vs; loaded = true
        return stats()
    }

    // ---------------- 本機快取 ----------------
    private const val MAGIC = 0x544C4831 // "TLH1"

    private fun save(f: File, pts: List<Pt>, vs: List<Visit>) {
        val tmp = File(f.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { o ->
            o.writeInt(MAGIC); o.writeInt(pts.size)
            for (p in pts) { o.writeLong(p.t); o.writeFloat(p.lat.toFloat()); o.writeFloat(p.lng.toFloat()) }
            o.writeInt(vs.size)
            for (v in vs) { o.writeLong(v.start); o.writeLong(v.end); o.writeDouble(v.lat); o.writeDouble(v.lng); o.writeUTF(v.type); o.writeUTF(v.placeId) }
        }
        tmp.renameTo(f)
    }

    /** 讀本機快取（只讀一次）；沒有資料時回傳 false */
    fun ensureLoaded(f: File): Boolean {
        if (loaded) return points.isNotEmpty() || visits.isNotEmpty()
        if (!f.exists()) { loaded = true; return false }
        runCatching {
            DataInputStream(f.inputStream().buffered(1 shl 16)).use { i ->
                if (i.readInt() != MAGIC) error("bad")
                val n = i.readInt(); val pts = ArrayList<Pt>(n)
                repeat(n) { pts += Pt(i.readLong(), i.readFloat().toDouble(), i.readFloat().toDouble()) }
                val m = i.readInt(); val vs = ArrayList<Visit>(m)
                repeat(m) { vs += Visit(i.readLong(), i.readLong(), i.readDouble(), i.readDouble(), i.readUTF(), i.readUTF()) }
                points = pts; visits = vs
            }
        }.onFailure { f.delete() }
        loaded = true
        return points.isNotEmpty() || visits.isNotEmpty()
    }

    fun clear(f: File) { f.delete(); points = emptyList(); visits = emptyList(); loaded = true }

    // ---------------- 查詢 ----------------
    fun date(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
    private fun dayStart(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()

    @Volatile private var daysCache: List<LocalDate>? = null

    fun days(): List<LocalDate> {
        daysCache?.let { return it }
        val s = java.util.TreeSet<LocalDate>()
        for (p in points) s += date(p.t)
        for (v in visits) { s += date(v.start); s += date(v.end) }
        return s.toList().also { daysCache = it }
    }

    fun stats(): Stats {
        val d = days()
        return Stats(d.size, d.firstOrNull(), d.lastOrNull(), points.size, visits.size)
    }

    private fun <T> range(list: List<T>, key: (T) -> Long, from: Long, to: Long): List<T> {
        var lo = 0; var hi = list.size
        while (lo < hi) { val mid = (lo + hi) / 2; if (key(list[mid]) < from) lo = mid + 1 else hi = mid }
        val out = ArrayList<T>()
        var i = lo
        while (i < list.size && key(list[i]) < to) { out += list[i]; i++ }
        return out
    }

    /** 某段日期（含頭尾）的停留地點 */
    fun visitsIn(from: LocalDate, to: LocalDate): List<Visit> {
        val a = dayStart(from); val b = dayStart(to.plusDays(1))
        return visits.filter { it.end >= a && it.start < b }
    }

    /** 某段日期的完整路線：軌跡點＋停留點，依時間排序，太近的點會省略 */
    fun track(from: LocalDate, to: LocalDate, minGapM: Double = 10.0): List<Pt> {
        val a = dayStart(from); val b = dayStart(to.plusDays(1))
        val all = ArrayList<Pt>(range(points, { it.t }, a, b))
        for (v in visitsIn(from, to)) {
            if (v.start in a until b) all += Pt(v.start, v.lat, v.lng, true)
            if (v.end in a until b && v.end != v.start) all += Pt(v.end, v.lat, v.lng, true)
        }
        all.sortBy { it.t }
        val out = ArrayList<Pt>(all.size)
        for (p in all) {
            val l = out.lastOrNull()
            if (l == null || p.visit || dist(l.lat, l.lng, p.lat, p.lng) >= minGapM) out += p
        }
        return out
    }

    fun lengthKm(track: List<Pt>): Double {
        var m = 0.0
        for (i in 1 until track.size) m += dist(track[i - 1].lat, track[i - 1].lng, track[i].lat, track[i].lng)
        return m / 1000
    }

    /** 跟今天同月同日、往年有資料的日期 */
    fun onThisDay(today: LocalDate = LocalDate.now()): List<LocalDate> =
        days().filter { it.monthValue == today.monthValue && it.dayOfMonth == today.dayOfMonth && it.year < today.year }.reversed()

    class Place(val lat: Double, val lng: Double, val count: Int, val minutes: Long, val type: String, val placeId: String, val last: Long)

    /** 常去地點：約 100 公尺內的停留合併計算 */
    fun topPlaces(n: Int = 10): List<Place> {
        class Acc(var lat: Double, var lng: Double, var c: Int = 0, var min: Long = 0, var type: String = "", var pid: String = "", var last: Long = 0)
        val m = HashMap<String, Acc>()
        for (v in visits) {
            val k = v.placeId.ifEmpty { "${(v.lat * 1000).roundToInt()},${(v.lng * 1000).roundToInt()}" }
            val a = m.getOrPut(k) { Acc(v.lat, v.lng) }
            a.c++; a.min += (v.end - v.start) / 60_000; a.last = maxOf(a.last, v.start)
            if (a.type.isEmpty() || a.type == "UNKNOWN") a.type = v.type
            if (a.pid.isEmpty()) a.pid = v.placeId
        }
        return m.values.sortedWith(compareByDescending<Acc> { it.c }.thenByDescending { it.min }).take(n)
            .map { Place(it.lat, it.lng, it.c, it.min, it.type, it.pid, it.last) }
    }

    fun typeLabel(t: String) = when (t.uppercase()) {
        "HOME" -> "🏠 住家"; "INFERRED_HOME" -> "🏠 住家（推測）"
        "WORK" -> "🏢 公司"; "INFERRED_WORK" -> "🏢 公司（推測）"
        "SEARCHED_ADDRESS" -> "🔎 搜尋過的地址"; "ALIASED_LOCATION" -> "⭐ 已命名地點"
        else -> "📍 停留地點"
    }

    // ---------------- 地理計算 ----------------
    fun dist(a1: Double, o1: Double, a2: Double, o2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(a2 - a1); val dLng = Math.toRadians(o2 - o1)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(a1)) * cos(Math.toRadians(a2)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }

    fun bearing(a1: Double, o1: Double, a2: Double, o2: Double): Double {
        val p1 = Math.toRadians(a1); val p2 = Math.toRadians(a2); val dl = Math.toRadians(o2 - o1)
        val y = sin(dl) * cos(p2); val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }
}
