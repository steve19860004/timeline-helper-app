# 時間軸助手（免 root）

一鍵開啟陸版／各家 Android 手機被藏起來的 **Google 地圖時間軸**。免 root，整合三種情境與雙執行模式於一支 App：

- **Shizuku 模式（推薦）**：用 adb shell 權限直接 `wm density` 改最小寬度、`am force-stop` 停止 Google 地圖與 Play 服務。**免無障礙，手機鎖著、熄屏也能執行。**
- **無障礙模式**：不需 Shizuku，App 自動操作設定頁完成同樣流程。**需螢幕解鎖、亮著才能跑。**
- **小米 HyperOS**：自動處理最小寬度輸入框（無障礙模式）。
- **自動恢復**：開機後和大約每 15 分鐘檢查一次，無障礙被系統關掉就自動打開（需「寫入安全設定」）；被強制停止時，由其他也打開自動恢復的 App 叫醒。
- **黑盒子**：記下 App 什麼時候、為什麼被系統關掉，可一鍵複製回報。只存在手機裡。
- **自動執行**：每次開機後、或每日定時自動跑一次。
- **時間軸回顧（v1.3.0 新增）**：匯入手機「設定 → 位置 → 定位服務 → 時間軸 → 匯出時間軸資料」產生的 Timeline.json（也支援 iPhone 的 location-history.json、舊版 Records.json），全部在手機本機處理：
  - 轉成 **KML 用 Google 地球看**：每天的路線、停留點；Google Earth Pro 還能用「沿途飛覽」導覽 3D 飛一遍、用時間滑桿播放一天的移動。
  - **街景散步**：把某一天的路線取點，依序用 Google 地圖街景打開（鏡頭朝下一步方向），用通知列「上一點／下一點」切換。不用 API Key、不花錢。
  - 匯出 **GPX**（Strava、OsmAnd、Garmin）、用 Google 地圖重現當天路線、**那年今日**、**最常去的地方 Top 10**。

## 原理

把顯示最小寬度暫時改成約 640 dp（平板版面）→ 強制停止 Google 地圖與 Google Play 服務 → 還原原本寬度。Play 服務以平板身分重啟後，地圖就會出現時間軸入口。

## 權限

- **Shizuku**（Shizuku 模式）：安裝 Shizuku App 並啟動服務，App 內授權一次。
- **寫入安全設定 WRITE_SECURE_SETTINGS**（無障礙模式的保活、免每次授權）：用 Shizuku 一鍵授予，或用電腦 `adb shell pm grant tw.local.timeline android.permission.WRITE_SECURE_SETTINGS`。
- **無障礙服務**（無障礙模式）。

## 編譯

推到 `main` 後 GitHub Actions 自動編譯，APK 在 **Releases**。簽章固定，可直接覆蓋更新。

## 授權

GPLv3（見 `LICENSE`）。© 2026 steve19860004。本程式不提供任何擔保，使用風險自負，請僅用於自己的裝置。

## ☕ 支持開發・回報問題

本工具永久免費、不鎖功能，大部分改進來自網友回報。

- 覺得好用：[請開發者喝杯咖啡](https://steve19860004.github.io/timeline-macrodroid-guide/support.html?app=timeline)
- 遇到問題或想要新功能：[回報 bug／提建議](https://github.com/steve19860004/timeline-helper-app/issues/new/choose)（請附上機型、系統版本與操作步驟）
