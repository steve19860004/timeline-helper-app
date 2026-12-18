package tw.local.timeline.feature

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import tw.local.timeline.core.Prefs
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 街景散步：把某一天的路線每隔 N 公尺取一個點，依序用 Google 地圖的街景打開，
 * 鏡頭方向朝著下一個點。用通知列上的「上一點／下一點」切換，不用回到 App。
 * 走的是 Google 地圖 App 本身的街景，不需要 API Key、不花錢。
 */
object StreetWalk {
    class WP(val t: Long, val lat: Double, val lng: Double, val head: Double, val visit: Boolean, val toNextM: Double)

    private const val CH = "street_walk"
    private const val NID = 7301
    const val K_SPACING = "tl_walk_spacing"
    private const val K_IDX = "tl_walk_idx"
    private const val K_DAY = "tl_walk_day"

    private var cache: List<WP>? = null
    private fun file(ctx: Context) = File(ctx.filesDir, "walk.bin")
    private val hm = DateTimeFormatter.ofPattern("HH:mm")

    /** 依間距取樣，停留地點一定保留 */
    fun build(track: List<TimelineData.Pt>, spacingM: Int): List<WP> {
        val keep = ArrayList<TimelineData.Pt>()
        var acc = 0.0
        for ((i, p) in track.withIndex()) {
            if (i > 0) acc += TimelineData.dist(track[i - 1].lat, track[i - 1].lng, p.lat, p.lng)
            if (i == 0 || i == track.size - 1 || acc >= spacingM || (p.visit && keep.lastOrNull()?.visit != true)) {
                val l = keep.lastOrNull()
                if (l == null || TimelineData.dist(l.lat, l.lng, p.lat, p.lng) >= 15) { keep += p; acc = 0.0 }
            }
        }
        return keep.mapIndexed { i, p ->
            val n = keep.getOrNull(i + 1)
            val pr = keep.getOrNull(i - 1)
            val head = when {
                n != null -> TimelineData.bearing(p.lat, p.lng, n.lat, n.lng)
                pr != null -> TimelineData.bearing(pr.lat, pr.lng, p.lat, p.lng)
                else -> 0.0
            }
            WP(p.t, p.lat, p.lng, head, p.visit, if (n != null) TimelineData.dist(p.lat, p.lng, n.lat, n.lng) else 0.0)
        }
    }

    fun start(ctx: Context, day: String, pts: List<WP>) {
        DataOutputStream(file(ctx).outputStream().buffered()).use { o ->
            o.writeInt(pts.size)
            for (p in pts) { o.writeLong(p.t); o.writeDouble(p.lat); o.writeDouble(p.lng); o.writeDouble(p.head); o.writeBoolean(p.visit); o.writeDouble(p.toNextM) }
        }
        cache = pts
        Prefs.put(K_DAY, day); Prefs.put(K_IDX, 0)
        go(ctx, 0)
    }

    private fun load(ctx: Context): List<WP> {
        cache?.let { return it }
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        return runCatching {
            DataInputStream(f.inputStream().buffered()).use { i ->
                List(i.readInt()) { WP(i.readLong(), i.readDouble(), i.readDouble(), i.readDouble(), i.readBoolean(), i.readDouble()) }
            }
        }.getOrDefault(emptyList()).also { cache = it }
    }

    fun active(ctx: Context) = load(ctx).isNotEmpty()

    /** 跳到第 idx 點：開街景＋更新通知 */
    fun go(ctx: Context, idx: Int) {
        val pts = load(ctx)
        if (pts.isEmpty()) return
        val i = idx.coerceIn(0, pts.size - 1)
        Prefs.put(K_IDX, i)
        val p = pts[i]
        notify(ctx, i, pts)
        openStreetView(ctx, p.lat, p.lng, p.head)
    }

    fun step(ctx: Context, delta: Int) = go(ctx, Prefs.int(K_IDX, 0) + delta)

    fun stop(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(NID)
        file(ctx).delete(); cache = null
    }

    fun openStreetView(ctx: Context, lat: Double, lng: Double, head: Double) {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK
        val sv = Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US, "google.streetview:cbll=%.6f,%.6f&cbp=0,%.0f,0,0,0", lat, lng, head)))
            .setPackage("com.google.android.apps.maps").addFlags(flags)
        val web = Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US,
            "https://www.google.com/maps/@?api=1&map_action=pano&viewpoint=%.6f,%.6f&heading=%.0f", lat, lng, head))).addFlags(flags)
        runCatching { ctx.startActivity(sv) }.recoverCatching { ctx.startActivity(web) }
            .onFailure { Toast.makeText(ctx, "找不到 Google 地圖", Toast.LENGTH_SHORT).show() }
    }

    private fun pi(ctx: Context, code: Int, action: String): PendingIntent =
        PendingIntent.getActivity(ctx, code, Intent(ctx, WalkStepActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun notify(ctx: Context, i: Int, pts: List<WP>) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CH, "街景散步", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val p = pts[i]
        val time = Instant.ofEpochMilli(p.t).atZone(TimelineData.zone).format(hm)
        val next = if (i < pts.size - 1) {
            if (p.toNextM >= 1000) String.format(Locale.US, "下一點 %.1f 公里", p.toNextM / 1000) else "下一點 ${p.toNextM.toInt()} 公尺"
        } else "最後一點"
        val n = Notification.Builder(ctx, CH)
            .setSmallIcon(android.R.drawable.ic_menu_mapmode)
            .setContentTitle("街景散步 ${Prefs.str(K_DAY)}　${i + 1}/${pts.size}")
            .setContentText("$time${if (p.visit) "・停留地點" else ""}｜$next")
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setContentIntent(pi(ctx, 1, "again"))
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "◀ 上一點", pi(ctx, 2, "prev")).build())
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "下一點 ▶", pi(ctx, 3, "next")).build())
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "結束", pi(ctx, 4, "stop")).build())
            .build()
        runCatching { nm.notify(NID, n) }
    }
}

/** 通知按鈕的中繼畫面：透明、一閃即過，負責切換點並打開街景 */
class WalkStepActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            "prev" -> StreetWalk.step(this, -1)
            "next" -> StreetWalk.step(this, 1)
            "again" -> StreetWalk.step(this, 0)
            "stop" -> { StreetWalk.stop(this); Toast.makeText(this, "已結束街景散步", Toast.LENGTH_SHORT).show() }
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
