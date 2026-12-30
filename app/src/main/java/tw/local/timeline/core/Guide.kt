package tw.local.timeline.core

import android.app.Activity
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import tw.local.timeline.feature.TimelineFlow
import tw.local.timeline.feature.TimelineShizuku

/** 使用前設定引導：依廠牌與執行方式列出步驟，能自動檢查的自動打勾，查不到的由使用者確認。 */
object Guide {
    enum class Brand(val label: String) { XIAOMI("小米／紅米"), VIVO("vivo／iQOO"), OPPO("OPPO／一加／realme"), OTHER("") }

    /** ok：true 已完成、false 未完成、null 系統不給查（由使用者確認） */
    class Step(val id: String, val title: String, val how: String, val ok: Boolean?, val open: ((Activity) -> Unit)?) {
        val done get() = ok ?: Prefs.bool(KEY + id)
    }

    private const val KEY = "tl_guide_"
    fun confirm(id: String, v: Boolean) = Prefs.put(KEY + id, v)

    fun brand(): Brand {
        val m = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        return when {
            listOf("xiaomi", "redmi", "poco").any { it in m } -> Brand.XIAOMI
            listOf("vivo", "iqoo").any { it in m } -> Brand.VIVO
            listOf("oppo", "oneplus", "realme").any { it in m } -> Brand.OPPO
            else -> Brand.OTHER
        }
    }

    /** 小米專屬權限：10021 後台彈出介面、10008 自啟動。讀不到就回傳 null */
    private fun miOp(ctx: Context, op: Int): Int? = runCatching {
        val m = AppOpsManager::class.java.getMethod("checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
        m.invoke(ctx.getSystemService(AppOpsManager::class.java), op, Process.myUid(), ctx.packageName) as Int
    }.getOrNull()

    fun popupAllowed(ctx: Context): Boolean? {
        if (brand() != Brand.XIAOMI) return null
        return when (miOp(ctx, 10021)) { AppOpsManager.MODE_ALLOWED -> true; AppOpsManager.MODE_IGNORED -> false; else -> null }
    }

    private fun details(ctx: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))

    private fun comp(p: String, c: String) = Intent().setComponent(ComponentName(p, c))

    private fun first(a: Activity, vararg list: Intent) {
        for (i in list) if (runCatching { a.startActivity(i); true }.getOrDefault(false)) return
        runCatching { a.startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    fun openPopup(a: Activity) = when (brand()) {
        Brand.XIAOMI -> first(a,
            Intent("miui.intent.action.APP_PERM_EDITOR")
                .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                .putExtra("extra_pkgname", a.packageName).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            details(a))
        else -> first(a, details(a))
    }

    private fun openAutostart(a: Activity) = when (brand()) {
        Brand.XIAOMI -> first(a, details(a))
        Brand.VIVO -> first(a, comp("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"), details(a))
        Brand.OPPO -> first(a, comp("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"), details(a))
        Brand.OTHER -> first(a, details(a))
    }

    private fun openBattery(a: Activity) = when (brand()) {
        Brand.XIAOMI -> first(a,
            comp("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                .putExtra("package_name", a.packageName).putExtra("package_label", "時間軸助手"),
            details(a))
        else -> first(a, details(a))
    }

    fun openNotify(a: Activity) {
        first(a, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName), details(a))
    }

    fun steps(ctx: Context): List<Step> {
        val b = brand()
        val out = mutableListOf<Step>()
        if (TimelineShizuku.isMode()) {
            out += Step("shizuku", "授權 Shizuku", "先在 Shizuku（建議 Shizuku-Next）啟動服務，再允許時間軸助手使用。", Shell.ready(), null)
        } else {
            out += Step("dev", "開啟開發人員選項",
                if (b == Brand.XIAOMI) "設定 → 我的裝置 → 全部參數，連點「OS 版本」7 下。" else "設定 → 關於手機，連點「版本號碼」7 下。",
                Settings.Global.getInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
            ) { first(it, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
            out += Step("a11y", "開啟無障礙服務",
                "在清單裡找到「時間軸助手」並打開。\n\n如果是灰色、不能開：到助手的「應用程式資訊」，點右上角「⋮」→「允許受限制的設定」，再回來開。",
                Perms.a11y(ctx)
            ) { Perms.openA11y(it) }
            if (b != Brand.OTHER) out += Step("popup", "允許後台彈出介面",
                when (b) {
                    Brand.XIAOMI -> "點「其他權限」→「後台彈出介面」→ 選「始終允許」。\n\n沒開的話，助手會卡在「停止 地圖」。"
                    Brand.VIVO -> "點「權限」→「單項權限設定」→「後台彈出界面」→ 允許。"
                    else -> "在權限裡找「後台彈出介面」或「在背景開啟頁面」，有的話改成允許；沒有就直接按「好了」。"
                }, popupAllowed(ctx)
            ) { openPopup(it) }
            val w = Prefs.int(TimelineFlow.K_WIDTH, -1)
            out += Step("width", if (w > 0) "記下原本的畫面寬度（$w dp）" else "記下原本的畫面寬度", "", w > 0, null)
        }
        if (b != Brand.OTHER) {
            out += Step("autostart", "允許自啟動",
                when (b) {
                    Brand.XIAOMI -> "把「自啟動」的開關打開。每日和開機自動執行都需要它。"
                    else -> "在清單裡把「時間軸助手」打開。每日和開機自動執行都需要它。"
                }, if (b == Brand.XIAOMI && miOp(ctx, 10008) == AppOpsManager.MODE_ALLOWED) true else null
            ) { openAutostart(it) }
        }
        out += Step("battery", "耗電設成無限制",
            when (b) {
                Brand.XIAOMI -> "省電策略選「無限制」，助手才不會被系統關掉。"
                Brand.VIVO -> "找「耗電／電池」→ 允許後台高耗電。"
                else -> "找「電池」→ 選「不受限制」。"
            }, if (ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)) true else null
        ) { openBattery(it) }
        out += Step("notify", "允許通知（沒跑完時提醒你）", "打開「允許通知」。沒跑完或畫面沒還原時，助手才能提醒你。",
            Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED
        ) { openNotify(it) }
        return out
    }
}
