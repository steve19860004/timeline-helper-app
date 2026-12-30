package tw.local.timeline.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import tw.local.timeline.R
import tw.local.timeline.ui.MainActivity

/** 需要使用者處理的狀況：App 首頁顯示卡片，有通知權限時再跳通知。 */
object Notice {
    const val K_HINT = "rt_tl_hint"
    const val POPUP = "popup"       // 系統擋住助手開頁面
    const val RESTORE = "restore"   // 寬度還沒還原
    const val SHIZUKU = "shizuku"   // 到點時 Shizuku 沒啟動
    const val FAIL = "fail"
    const val OK = "ok"
    private const val CH = "hint"
    private const val ID = 71

    fun title(kind: String) = when (kind) {
        POPUP -> "手機擋住了助手開啟頁面"
        RESTORE -> "畫面大小還沒還原"
        SHIZUKU -> "Shizuku 沒有啟動，這次沒有執行"
        FAIL -> "這次沒有跑完"
        OK -> "完成，可以打開時間軸了"
        else -> ""
    }

    fun body(kind: String) = when (kind) {
        POPUP -> "請把「後台彈出介面」改成允許，再執行一次。小米：應用程式資訊 → 權限管理 → 其他權限。"
        RESTORE -> "字和圖示會偏小。請按「還原畫面大小」；還是不行的話，到開發人員選項把「最小寬度」改回 ${orig()} dp。"
        SHIZUKU -> "請打開 Shizuku 並啟動服務，再回來執行一次。"
        FAIL -> "原因寫在下面「自動執行」卡片的狀態列。"
        OK -> "如果還是顯示無法開啟，再執行一次即可。" +
            if (Guide.brand() == Guide.Brand.XIAOMI && android.os.Build.VERSION.SDK_INT >= 37)
                "\n\nHyperOS 4 改過畫面寬度後會重啟桌面，剛跑完的一兩分鐘內回桌面可能會卡住或跳「沒有回應」，等一下就會恢復。" else ""
        else -> ""
    }

    private fun orig() = Prefs.int("rt_tl_pending", Prefs.int("tl_user_width", 0)).let { if (it > 0) "$it" else "原本的數字" }

    fun set(ctx: Context, kind: String) {
        Prefs.put(K_HINT, kind)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (kind.isEmpty() || kind == OK) { nm.cancel(ID); return }
        runCatching {
            nm.createNotificationChannel(NotificationChannel(CH, "需要處理的提醒", NotificationManager.IMPORTANCE_HIGH))
            val pi = PendingIntent.getActivity(
                ctx, ID, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            nm.notify(ID, android.app.Notification.Builder(ctx, CH)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title(kind)).setContentText(body(kind))
                .setStyle(android.app.Notification.BigTextStyle().bigText(body(kind)))
                .setContentIntent(pi).setAutoCancel(true).build())
        }
    }
}
