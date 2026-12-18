package tw.local.timeline.feature

import tw.local.timeline.feature.TimelineData.Pt
import tw.local.timeline.feature.TimelineData.Visit
import java.io.File
import java.io.Writer
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 把時間軸轉成 Google 地球（KML）或運動／導航 App（GPX）看得懂的檔案 */
object TrackExport {
    private val hm = DateTimeFormatter.ofPattern("HH:mm")
    private fun hm(t: Long) = Instant.ofEpochMilli(t).atZone(TimelineData.zone).format(hm)
    private fun iso(t: Long) = Instant.ofEpochMilli(t).toString()
    private fun c(lat: Double, lng: Double) = String.format(Locale.US, "%.6f,%.6f", lng, lat)
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun mapsLink(lat: Double, lng: Double, placeId: String = ""): String {
        val q = String.format(Locale.US, "%.6f,%.6f", lat, lng)
        return "https://www.google.com/maps/search/?api=1&query=$q" + if (placeId.isNotEmpty()) "&query_place_id=$placeId" else ""
    }

    class Result(val file: File, val days: Int, val km: Double)

    private fun dayList(from: LocalDate, to: LocalDate): List<LocalDate> {
        val have = TimelineData.days().toSet()
        val out = ArrayList<LocalDate>()
        var d = from
        while (!d.isAfter(to)) { if (d in have) out += d; d = d.plusDays(1) }
        return out
    }

    /**
     * KML：每天一個資料夾，裡面有「路線」（一般線條，Google 地球網頁／手機／電腦版都看得到）、
     * 停留地點的標記，以及給 Google Earth Pro 用的「時間動畫軌跡」和「沿途飛覽」導覽。
     */
    fun kml(dir: File, from: LocalDate, to: LocalDate): Result {
        val days = dayList(from, to)
        require(days.isNotEmpty()) { "這段期間沒有時間軸資料" }
        val name = if (from == to) "時間軸_$from" else "時間軸_${from}_至_$to"
        dir.mkdirs()
        val f = File(dir, "$name.kml")
        var total = 0.0
        val tourPts = ArrayList<Pt>()
        f.bufferedWriter().use { w ->
            w.write("""<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2" xmlns:gx="http://www.google.com/kml/ext/2.2">
<Document>
<name>${esc(name)}</name>
<description>由「時間軸助手」從 Google 地圖時間軸匯出（只在手機本機轉換）。</description>
<open>1</open>
<Style id="path"><LineStyle><color>ffd57b3a</color><width>5</width></LineStyle></Style>
<Style id="track"><LineStyle><color>ff3ab8ff</color><width>6</width></LineStyle><IconStyle><scale>1.2</scale><Icon><href>http://maps.google.com/mapfiles/kml/shapes/man.png</href></Icon></IconStyle></Style>
<Style id="visit"><IconStyle><scale>1.1</scale><Icon><href>http://maps.google.com/mapfiles/kml/paddle/red-circle.png</href></Icon></IconStyle></Style>
<Style id="home"><IconStyle><scale>1.2</scale><Icon><href>http://maps.google.com/mapfiles/kml/shapes/homegardenbusiness.png</href></Icon></IconStyle></Style>
""")
            for (d in days) {
                val tr = TimelineData.track(d, d)
                val vs = TimelineData.visitsIn(d, d)
                val km = TimelineData.lengthKm(tr)
                total += km
                w.write("<Folder><name>${d}（${String.format(Locale.US, "%.1f", km)} 公里，停留 ${vs.size} 處）</name>\n")
                if (tr.size >= 2) {
                    w.write("<Placemark><name>路線</name><styleUrl>#path</styleUrl><LineString><tessellate>1</tessellate><coordinates>\n")
                    for (p in tr) { w.write(c(p.lat, p.lng)); w.write(",0\n") }
                    w.write("</coordinates></LineString></Placemark>\n")
                }
                vs.forEachIndexed { i, v -> visit(w, i + 1, v) }
                // 時間動畫軌跡：預設不勾，用 Google Earth Pro 勾起來就會出現時間滑桿，可以「播放」一整天的移動
                if (tr.size >= 2) {
                    w.write("<Placemark><name>▶ 時間動畫軌跡（Earth Pro 勾選後用時間滑桿播放）</name><visibility>0</visibility><styleUrl>#track</styleUrl><gx:Track><altitudeMode>clampToGround</altitudeMode>\n")
                    for (p in tr) w.write("<when>${iso(p.t)}</when>\n")
                    for (p in tr) w.write(String.format(Locale.US, "<gx:coord>%.6f %.6f 0</gx:coord>\n", p.lng, p.lat))
                    w.write("</gx:Track></Placemark>\n")
                }
                w.write("</Folder>\n")
                tourPts += sample(tr, if (days.size == 1) 150 else maxOf(10, 300 / days.size))
            }
            tour(w, tourPts)
            w.write("</Document>\n</kml>\n")
        }
        return Result(f, days.size, total)
    }

    private fun visit(w: Writer, n: Int, v: Visit) {
        val label = TimelineData.typeLabel(v.type)
        val style = if (v.type.uppercase().contains("HOME")) "#home" else "#visit"
        val dur = (v.end - v.start) / 60_000
        val durTxt = if (dur >= 60) "${dur / 60} 小時 ${dur % 60} 分" else "$dur 分鐘"
        w.write("<Placemark><name>${n}. ${hm(v.start)}–${hm(v.end)}</name><styleUrl>$style</styleUrl>")
        w.write("<description><![CDATA[$label<br>停留 $durTxt<br><a href=\"${mapsLink(v.lat, v.lng, v.placeId)}\">在 Google 地圖查看這個地點</a>]]></description>")
        w.write("<Point><coordinates>${c(v.lat, v.lng)},0</coordinates></Point></Placemark>\n")
    }

    /** 從路線平均取樣（停留點一定保留） */
    fun sample(tr: List<Pt>, max: Int): List<Pt> {
        if (tr.size <= max) return tr
        val step = tr.size.toDouble() / max
        val out = ArrayList<Pt>()
        var next = 0.0
        tr.forEachIndexed { i, p -> if (p.visit || i >= next) { out += p; if (i >= next) next += step } }
        if (out.last() !== tr.last()) out += tr.last()
        return out
    }

    /** 「沿途飛覽」導覽：Google Earth Pro 在左側清單雙擊即可播放，鏡頭會沿著路線往前飛 */
    private fun tour(w: Writer, pts: List<Pt>) {
        if (pts.size < 2) return
        w.write("<gx:Tour><name>✈ 沿途飛覽（Earth Pro 雙擊播放）</name><gx:Playlist>\n")
        for (i in pts.indices) {
            val p = pts[i]; val q = pts[minOf(i + 1, pts.size - 1)]
            val head = if (i < pts.size - 1) TimelineData.bearing(p.lat, p.lng, q.lat, q.lng) else 0.0
            val gap = if (i == 0) 0.0 else TimelineData.dist(pts[i - 1].lat, pts[i - 1].lng, p.lat, p.lng)
            val dur = when { i == 0 -> 4.0; gap > 20_000 -> 5.0; gap > 2_000 -> 3.0; else -> 1.5 }
            w.write(String.format(Locale.US,
                "<gx:FlyTo><gx:duration>%.1f</gx:duration><gx:flyToMode>%s</gx:flyToMode><LookAt>%s<longitude>%.6f</longitude><latitude>%.6f</latitude><altitude>0</altitude><heading>%.1f</heading><tilt>65</tilt><range>%d</range><altitudeMode>relativeToGround</altitudeMode></LookAt></gx:FlyTo>\n",
                dur, if (i == 0) "bounce" else "smooth", "<gx:TimeStamp><when>${iso(p.t)}</when></gx:TimeStamp>",
                p.lng, p.lat, head, if (gap > 20_000) 3000 else 500))
            if (p.visit) w.write("<gx:Wait><gx:duration>1.0</gx:duration></gx:Wait>\n")
        }
        w.write("</gx:Playlist></gx:Tour>\n")
    }

    /** GPX：給 Strava、Garmin、OsmAnd、Komoot 等軌跡 App 使用 */
    fun gpx(dir: File, from: LocalDate, to: LocalDate): Result {
        val days = dayList(from, to)
        require(days.isNotEmpty()) { "這段期間沒有時間軸資料" }
        val name = if (from == to) "時間軸_$from" else "時間軸_${from}_至_$to"
        dir.mkdirs()
        val f = File(dir, "$name.gpx")
        var total = 0.0
        f.bufferedWriter().use { w ->
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"時間軸助手\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n<metadata><name>${esc(name)}</name></metadata>\n")
            for (d in days) for (v in TimelineData.visitsIn(d, d)) {
                w.write(String.format(Locale.US, "<wpt lat=\"%.6f\" lon=\"%.6f\"><time>%s</time><name>%s</name></wpt>\n",
                    v.lat, v.lng, iso(v.start), esc("${d} ${hm(v.start)}–${hm(v.end)} ${TimelineData.typeLabel(v.type)}")))
            }
            for (d in days) {
                val tr = TimelineData.track(d, d)
                total += TimelineData.lengthKm(tr)
                if (tr.size < 2) continue
                w.write("<trk><name>$d</name><trkseg>\n")
                for (p in tr) w.write(String.format(Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"><time>%s</time></trkpt>\n", p.lat, p.lng, iso(p.t)))
                w.write("</trkseg></trk>\n")
            }
            w.write("</gpx>\n")
        }
        return Result(f, days.size, total)
    }
}
