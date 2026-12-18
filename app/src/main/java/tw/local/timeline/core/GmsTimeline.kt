package tw.local.timeline.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import org.xmlpull.v1.XmlPullParser

/**
 * 陸版 ROM（vivo OriginOS、小米 HyperOS 等）的「設定 → 位置」不會顯示 Google 注入的「時間軸」項目，
 * 所以找不到「匯出時間軸資料」。這裡直接向 Google Play 服務查它註冊給系統設定的位置頁面
 * （android.location.SettingInjectorService），把「時間軸」那頁直接打開。
 */
object GmsTimeline {
    private const val GMS = "com.google.android.gms"
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private val timelineRe = Regex("時間軸|时间轴|時間表|Timeline|定位記錄|位置記錄|定位记录|Location History", RegexOption.IGNORE_CASE)

    class Entry(val title: String, val activity: ComponentName) {
        val isTimeline get() = timelineRe.containsMatchIn(title)
    }

    /** 列出 Play 服務提供給「設定 → 位置」的所有頁面 */
    fun entries(ctx: Context): List<Entry> {
        val pm = ctx.packageManager
        val res = runCatching { pm.getResourcesForApplication(GMS) }.getOrNull() ?: return emptyList()
        val services = runCatching {
            pm.queryIntentServices(Intent("android.location.SettingInjectorService").setPackage(GMS), PackageManager.GET_META_DATA)
        }.getOrDefault(emptyList())
        val out = ArrayList<Entry>()
        for (ri in services) {
            val si = ri.serviceInfo ?: continue
            runCatching {
                si.loadXmlMetaData(pm, "android.location.SettingInjectorService")?.use { p ->
                    while (p.next() != XmlPullParser.END_DOCUMENT) {
                        if (p.eventType != XmlPullParser.START_TAG) continue
                        val tid = p.getAttributeResourceValue(ANDROID_NS, "title", 0)
                        val title = if (tid != 0) runCatching { res.getString(tid) }.getOrNull() else p.getAttributeValue(ANDROID_NS, "title")
                        var act = p.getAttributeValue(ANDROID_NS, "settingsActivity") ?: continue
                        if (act.startsWith(".")) act = GMS + act
                        out += Entry(title ?: act.substringAfterLast('.'), ComponentName(GMS, act))
                        break
                    }
                }
            }
        }
        return out.distinctBy { it.activity.className }
    }

    private val actRe = Regex("semanticlocationhistory|timeline|locationhistory|odlh", RegexOption.IGNORE_CASE)

    /** Play 服務裡所有名稱跟時間軸有關的頁面（exported=可以從外部打開） */
    fun activities(ctx: Context): List<Pair<String, Boolean>> = runCatching {
        @Suppress("DEPRECATION")
        val pi = ctx.packageManager.getPackageInfo(GMS, PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS)
        (pi.activities ?: emptyArray()).filter { actRe.containsMatchIn(it.name) }.map { it.name to it.exported }
    }.getOrDefault(emptyList())

    /** 可以試著打開的候選頁：先放系統設定注入的時間軸頁，再放 Play 服務裡名稱相關、可外部開啟的頁面 */
    fun candidates(ctx: Context): List<Entry> {
        val out = ArrayList<Entry>()
        out += entries(ctx).filter { it.isTimeline }
        for ((name, exported) in activities(ctx)) {
            if (!exported) continue
            val short = name.removePrefix("$GMS.").replace("semanticlocationhistory", "時間軸")
            out += Entry(short, ComponentName(GMS, name))
        }
        return out.distinctBy { it.activity.className }
    }

    fun open(ctx: Context, e: Entry): Boolean = runCatching {
        ctx.startActivity(Intent().setComponent(e.activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /** Google 設定頁（部分陸版 ROM 沒有入口）：裡面 位置資訊 → 時間軸 也找得到 */
    fun openGoogleSettings(ctx: Context): Boolean = listOf(
        Intent().setComponent(ComponentName(GMS, "$GMS.app.settings.GoogleSettingsLink")),
        Intent("com.google.android.gms.settings.GOOGLE_SETTINGS").setPackage(GMS),
    ).any { i -> runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
}
