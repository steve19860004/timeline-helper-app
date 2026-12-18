package tw.local.timeline.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import tw.local.timeline.App
import tw.local.timeline.core.ExportProvider
import tw.local.timeline.core.GmsTimeline
import tw.local.timeline.core.Prefs
import tw.local.timeline.feature.StreetWalk
import tw.local.timeline.feature.TimelineData
import tw.local.timeline.feature.TrackExport
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 時間軸回顧：匯入 Google 時間軸 → 用 Google 地球、街景重走、匯出 GPX 等 */
class ToolsActivity : Activity() {
    private companion object {
        const val REQ_IMPORT = 11
        const val REQ_SAVE = 12
        const val REQ_NOTIF = 13
        const val K_DAY = "tl_tools_day"
        const val K_IMPORTED = "tl_tools_imported"
        const val GEARTH = "com.google.earth"
    }

    private lateinit var box: LinearLayout
    private val density by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * density).toInt()
    private val dark get() = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    private val accent = Color.parseColor("#3A7BD5")
    private val cardBg get() = if (dark) Color.parseColor("#262626") else Color.WHITE
    private val pageBg get() = if (dark) Color.parseColor("#141414") else Color.parseColor("#F2F4F7")
    private val tMain get() = if (dark) Color.parseColor("#F2F2F2") else Color.parseColor("#1D1D1D")
    private val tSub get() = if (dark) Color.parseColor("#AAAAAA") else Color.parseColor("#666666")
    private val bad = Color.parseColor("#D04545")

    private val cacheFile by lazy { File(filesDir, "timeline.bin") }
    private var busy: String? = null
    private var pendingSave: File? = null
    private var pendingWalk: (() -> Unit)? = null
    private val hm = DateTimeFormatter.ofPattern("HH:mm")
    private val wd = arrayOf("", "一", "二", "三", "四", "五", "六", "日")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pageBg); fitsSystemWindows = true }
        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(14), dp(18), dp(6)) }
        header.addView(TextView(this).apply { text = "時間軸回顧"; textSize = 21f; setTypeface(typeface, Typeface.BOLD); setTextColor(tMain) })
        header.addView(TextView(this).apply { text = "用 Google 地球、街景重走你的時間軸（資料只在手機本機處理）"; textSize = 12.5f; setTextColor(tSub) })
        root.addView(header)
        val scroll = ScrollView(this)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(4), dp(14), dp(40)) }
        scroll.addView(box)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        busy = "讀取已匯入的資料…"; render()
        App.bg { TimelineData.ensureLoaded(cacheFile); App.ui { busy = null; render() } }
    }

    override fun onResume() { super.onResume(); if (busy == null) render() }

    // ---------- UI 小工具 ----------
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun round(c: Int, r: Int = 14) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }
    private fun card(build: LinearLayout.() -> Unit): LinearLayout {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(cardBg); setPadding(dp(16), dp(14), dp(16), dp(14)) }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); lp.bottomMargin = dp(12)
        box.addView(c, lp); c.build(); return c
    }
    private fun LinearLayout.title(s: String) = addView(TextView(context).apply {
        text = s; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setTextColor(accent); setPadding(0, 0, 0, dp(6))
    })
    private fun LinearLayout.txt(s: CharSequence, size: Float = 14f, bold: Boolean = false, color: Int? = null): TextView {
        val t = TextView(context).apply { text = s; textSize = size; setTextColor(color ?: tMain); if (bold) setTypeface(typeface, Typeface.BOLD); setLineSpacing(0f, 1.15f) }
        addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2); bottomMargin = dp(2) }); return t
    }
    private fun LinearLayout.hint(s: CharSequence) = txt(s, 12.5f, color = tSub)
    private fun mkBtn(label: String, primary: Boolean, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 14f; gravity = Gravity.CENTER
        setTextColor(if (primary) Color.WHITE else tMain)
        background = round(if (primary) accent else (if (dark) Color.parseColor("#353535") else Color.parseColor("#E9EDF2")), 10)
        setPadding(dp(10), dp(10), dp(10), dp(10)); minHeight = dp(44); stateListAnimator = null
        setOnClickListener { onClick() }
    }
    private fun LinearLayout.btn(label: String, primary: Boolean = false, onClick: () -> Unit): Button {
        val b = mkBtn(label, primary, onClick)
        addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5); bottomMargin = dp(5) }); return b
    }
    private fun LinearLayout.row(vararg items: Pair<String, () -> Unit>) {
        val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEachIndexed { i, (label, fn) ->
            r.addView(mkBtn(label, false, fn), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(6) })
        }
        addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5); bottomMargin = dp(5) })
    }
    private fun LinearLayout.link(s: String, onClick: () -> Unit) = txt(s, 13.5f).apply {
        setPadding(0, dp(6), 0, dp(6)); setOnClickListener { onClick() }
    }
    private fun fmtDay(d: LocalDate) = "$d（${wd[d.dayOfWeek.value]}）"
    private fun hm(t: Long) = Instant.ofEpochMilli(t).atZone(TimelineData.zone).format(hm)
    private fun km(v: Double) = String.format(Locale.US, "%.1f", v)

    // ---------- 畫面 ----------
    private fun render() {
        box.removeAllViews()
        busy?.let { msg -> card { title("請稍候"); txt(msg) }; return }
        val has = TimelineData.points.isNotEmpty() || TimelineData.visits.isNotEmpty()
        importCard(has)
        if (!has) { earthHelpCard(); return }
        val day = currentDay()
        dayCard(day)
        earthCard(day)
        walkCard(day)
        moreCard(day)
        earthHelpCard()
    }

    private fun currentDay(): LocalDate {
        val days = TimelineData.days()
        val saved = runCatching { LocalDate.parse(Prefs.str(K_DAY)) }.getOrNull()
        return if (saved != null && saved in days) saved else days.last()
    }
    private fun setDay(d: LocalDate) { Prefs.put(K_DAY, d.toString()); render() }

    private fun importCard(has: Boolean) = card {
        title("① 匯入時間軸資料")
        if (has) {
            val s = TimelineData.stats()
            txt("已匯入：${s.first} ～ ${s.last}", bold = true)
            hint("共 ${s.days} 天｜停留 ${s.visits} 筆｜軌跡點 ${s.points} 個｜匯入於 ${Prefs.str(K_IMPORTED, "?")}")
        } else {
            txt("兩個步驟：先匯出、再匯入", 13.5f, bold = true)
            hint("1. 按下面「開啟匯出時間軸頁面」→ 點「匯出時間軸資料」→「繼續」→ 存到「下載」資料夾（檔名 Timeline.json）。\n2. 回到這裡按「選擇 Timeline.json 匯入」，選剛剛存的檔案。")
            btn("開啟匯出時間軸頁面", primary = true) { openExportPage() }
            hint("陸版 vivo／小米的「設定 → 位置」裡沒有時間軸選項，這顆按鈕會直接從 Google Play 服務把那一頁叫出來。\niPhone 匯出的 location-history.json、舊版 Takeout 的 Records.json 也可以匯入。")
        }
        btn(if (has) "重新匯入（換成新的檔案）" else "選擇 Timeline.json 匯入", primary = !has) { pickFile() }
        if (has) btn("開啟匯出時間軸頁面（匯出最新資料）") { openExportPage() }
        if (has) btn("清除已匯入的資料") {
            AlertDialog.Builder(this@ToolsActivity).setMessage("要清除 App 裡的時間軸資料嗎？（不會動到 Google 地圖本身的時間軸）")
                .setNegativeButton("取消", null).setPositiveButton("清除") { _, _ -> TimelineData.clear(cacheFile); StreetWalk.stop(this@ToolsActivity); render() }.show()
        }
        hint("🔒 檔案只在手機本機解析，不會上傳到任何地方。")
    }

    private fun dayCard(day: LocalDate) = card {
        title("② 選一天")
        val days = TimelineData.days()
        val idx = days.indexOf(day)
        btn("📅 ${fmtDay(day)}　（點我換日期）", primary = true) { pickDate(day) }
        row("◀ 前一天" to { if (idx > 0) setDay(days[idx - 1]) else toast("已經是最早一天") },
            "後一天 ▶" to { if (idx >= 0 && idx < days.size - 1) setDay(days[idx + 1]) else toast("已經是最後一天") })
        hint("只會跳到有資料的日子。")
        val tr = TimelineData.track(day, day)
        val vs = TimelineData.visitsIn(day, day)
        txt("這天移動約 ${km(TimelineData.lengthKm(tr))} 公里，停留 ${vs.size} 處", bold = true)
        vs.forEachIndexed { i, v ->
            link("${i + 1}. ${hm(v.start)}–${hm(v.end)}　${TimelineData.typeLabel(v.type)}　›") { openMaps(TrackExport.mapsLink(v.lat, v.lng, v.placeId)) }
        }
        if (vs.isNotEmpty()) hint("點地點可在 Google 地圖看店名、地址。")
    }

    private fun earthCard(day: LocalDate) = card {
        title("③ 用 Google 地球看")
        hint("轉成 KML 檔，用 Google 地球打開就能 3D 看路線與停留點。")
        btn("🌍 這一天 → Google 地球", primary = true) { export(day, day, gpx = false) }
        row("一段期間…" to { pickRange(gpx = false) }, "全部日期" to { exportAll(gpx = false) })
        txt("匯出 GPX（Strava、OsmAnd、Garmin 用）", 13.5f, bold = true)
        row("這一天" to { export(day, day, gpx = true) }, "一段期間…" to { pickRange(gpx = true) })
    }

    private fun walkCard(day: LocalDate) = card {
        title("④ 街景散步")
        hint("把這一天的路線分成一個個點，依序用 Google 地圖街景打開，鏡頭朝著你下一步走的方向。在 Google 地圖裡把通知列拉下來，按「下一點 ▶」就會往前走。")
        txt("每隔多遠取一個點", 13.5f, bold = true)
        val rg = RadioGroup(this@ToolsActivity).apply { orientation = RadioGroup.HORIZONTAL }
        listOf(50, 100, 300, 1000).forEach { m ->
            rg.addView(RadioButton(this@ToolsActivity).apply {
                text = if (m >= 1000) "${m / 1000} 公里" else "$m 公尺"; textSize = 13f; setTextColor(tMain); id = View.generateViewId(); tag = m
                isChecked = m == Prefs.int(StreetWalk.K_SPACING, 100)
            })
        }
        rg.setOnCheckedChangeListener { g, id -> (g.findViewById<RadioButton>(id)?.tag as? Int)?.let { Prefs.put(StreetWalk.K_SPACING, it) } }
        addView(rg)
        hint("走路建議 50～100 公尺；開車、搭車的日子建議 300 公尺以上，點數比較少。")
        btn("🚶 開始街景散步（${fmtDay(day)}）", primary = true) { startWalk(day) }
        if (StreetWalk.active(this@ToolsActivity)) {
            txt("散步進行中", 13.5f, bold = true)
            row("◀ 上一點" to { StreetWalk.step(this@ToolsActivity, -1) }, "目前這點" to { StreetWalk.step(this@ToolsActivity, 0) }, "下一點 ▶" to { StreetWalk.step(this@ToolsActivity, 1) })
            btn("結束散步") { StreetWalk.stop(this@ToolsActivity); render() }
        }
        hint("用的是 Google 地圖 App 本身的街景，不用申請 API、不花錢。有些點附近沒有街景照片時，地圖會顯示找不到，按下一點即可。")
    }

    private fun moreCard(day: LocalDate) = card {
        title("⑤ 更多")
        btn("🗺 用 Google 地圖重現這天路線") { replayInMaps(day) }
        hint("Google 地圖最多只能帶 10 個點，會挑停留地點，路線是地圖重新規劃的，不一定和實際走的一樣。")
        btn("📆 那年今日") { onThisDay() }
        btn("⭐ 我最常去的地方 Top 10") { topPlaces() }
    }

    private fun earthHelpCard() = card {
        title("怎麼在 Google 地球播放？")
        hint("・手機版 Google 地球：匯出後按「用 Google 地球開啟」，或在地球 App 裡 ☰ → 專案 → 開啟 → 匯入 KML 檔案。可以看路線和每個停留點。\n" +
            "・電腦版 Google Earth Pro（免費）效果最好：把 KML 傳到電腦打開，\n　① 左側雙擊「✈ 沿途飛覽」→ 鏡頭沿著路線 3D 飛一遍；\n　② 勾選「▶ 時間動畫軌跡」→ 上方出現時間滑桿，按播放看你一天怎麼移動。\n" +
            "・沒有裝 Google 地球？")
        btn("到 Play 商店安裝 Google 地球") { openMaps("market://details?id=$GEARTH", fallback = "https://play.google.com/store/apps/details?id=$GEARTH") }
    }

    // ---------- 匯出頁 ----------
    private fun openExportPage() {
        val tl = GmsTimeline.entries(this).filter { it.isTimeline }
        if (tl.size == 1 && GmsTimeline.open(this, tl[0])) { toast("點「匯出時間軸資料」，存好後回來按「選擇 Timeline.json 匯入」"); return }
        val list = GmsTimeline.candidates(this)
        if (list.isEmpty()) { exportFallback(); return }
        AlertDialog.Builder(this).setTitle("逐一試試看（陸版找不到時用）")
            .setMessage(null)
            .setItems(list.mapIndexed { i, e -> "${i + 1}. ${e.title}" }.toTypedArray()) { _, w ->
                if (GmsTimeline.open(this, list[w])) toast("有看到「匯出時間軸資料」就是這頁；沒有的話回來試下一個")
                else toast("第 ${w + 1} 個打不開，試下一個")
            }
            .setNeutralButton("都不行") { _, _ -> exportFallback() }
            .setNegativeButton("取消", null).show()
    }

    private fun exportFallback() {
        AlertDialog.Builder(this).setTitle("沒辦法直接打開")
            .setMessage("這支手機的 Google Play 服務沒有提供時間軸頁面，可以試試：\n\n" +
                "・開啟 Google 設定 → 位置資訊 → 時間軸 → 匯出時間軸資料\n" +
                "・或在手機設定裡搜尋「時間軸」\n\n" +
                "都找不到的話，請按主畫面「📋 複製裝置與診斷資訊」回報機型給我們。")
            .setNegativeButton("關閉", null)
            .setPositiveButton("開啟 Google 設定") { _, _ -> if (!GmsTimeline.openGoogleSettings(this)) toast("這支手機沒有 Google 設定入口") }
            .show()
    }

    // ---------- 匯入 ----------
    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
        runCatching { startActivityForResult(i, REQ_IMPORT) }.onFailure { toast("找不到檔案選擇器") }
    }

    private fun doImport(uri: Uri) {
        val total = runCatching { contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        busy = "解析中…"; render()
        val status = (box.getChildAt(0) as? LinearLayout)?.getChildAt(1) as? TextView
        var read = 0L
        val tick = object : Runnable {
            override fun run() {
                if (busy == null) return
                val mb = String.format(Locale.US, "%.1f", read / 1048576.0)
                status?.text = if (total > 0) "解析中… ${read * 100 / total}%（$mb MB）\n檔案很大時要等一下，請不要離開。" else "解析中…（已讀 $mb MB）"
                App.main.postDelayed(this, 400)
            }
        }
        App.main.post(tick)
        App.bg {
            val r = runCatching {
                contentResolver.openInputStream(uri)!!.use { raw ->
                    val counting = object : FilterInputStream(raw) {
                        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) read += it }
                        override fun read(): Int = super.read().also { if (it >= 0) read++ }
                    }
                    TimelineData.importFile(counting as InputStream, cacheFile)
                }
            }
            App.ui {
                busy = null
                r.onSuccess { s ->
                    Prefs.put(K_IMPORTED, LocalDate.now().toString()); Prefs.remove(K_DAY)
                    render()
                    AlertDialog.Builder(this).setTitle("匯入完成").setMessage("${s.first} ～ ${s.last}\n共 ${s.days} 天、停留 ${s.visits} 筆、軌跡點 ${s.points} 個")
                        .setPositiveButton("確定", null).show()
                }.onFailure { e ->
                    render()
                    val msg = when (e) {
                        is OutOfMemoryError -> "檔案太大，手機記憶體不夠。可以先在 Google 地圖刪掉很舊的資料再匯出，或改用較新的手機。"
                        is IllegalArgumentException -> e.message ?: "格式不對"
                        else -> "讀取失敗：${e.message ?: e.javaClass.simpleName}\n請確認選的是時間軸匯出的 JSON 檔。"
                    }
                    AlertDialog.Builder(this).setTitle("匯入失敗").setMessage(msg).setPositiveButton("確定", null).show()
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_IMPORT -> doImport(uri)
            REQ_SAVE -> {
                val f = pendingSave ?: return
                runCatching { contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } } }
                    .onSuccess { toast("已存到手機") }.onFailure { toast("存檔失敗：${it.message}") }
            }
        }
    }

    // ---------- 日期 ----------
    private fun dateDialog(init: LocalDate, title: String?, onPick: (LocalDate) -> Unit) {
        val days = TimelineData.days()
        val dlg = DatePickerDialog(this, { _, y, m, d -> onPick(LocalDate.of(y, m + 1, d)) }, init.year, init.monthValue - 1, init.dayOfMonth)
        runCatching {
            dlg.datePicker.minDate = days.first().atStartOfDay(TimelineData.zone).toInstant().toEpochMilli()
            dlg.datePicker.maxDate = days.last().atStartOfDay(TimelineData.zone).toInstant().toEpochMilli()
        }
        title?.let { dlg.setTitle(it) }
        dlg.show()
    }

    private fun pickDate(cur: LocalDate) = dateDialog(cur, null) { d ->
        val days = TimelineData.days()
        if (d in days) setDay(d) else {
            val near = days.minByOrNull { kotlin.math.abs(it.toEpochDay() - d.toEpochDay()) } ?: return@dateDialog
            toast("$d 沒有資料，改到最接近的 $near"); setDay(near)
        }
    }

    private fun pickRange(gpx: Boolean) {
        val days = TimelineData.days()
        dateDialog(currentDay().minusDays(6).coerceAtLeast(days.first()), "從哪一天") { from ->
            dateDialog(currentDay().coerceAtLeast(from), "到哪一天") { to ->
                if (to.isBefore(from)) toast("結束日不能早於開始日") else export(from, to, gpx)
            }
        }
    }

    private fun exportAll(gpx: Boolean) {
        val d = TimelineData.days()
        AlertDialog.Builder(this).setMessage("全部 ${d.size} 天會做成一個檔案，資料多時檔案會很大、Google 地球開起來比較慢。\n建議一次匯出一個月以內。要繼續嗎？")
            .setNegativeButton("取消", null).setPositiveButton("繼續") { _, _ -> export(d.first(), d.last(), gpx) }.show()
    }

    // ---------- 匯出 ----------
    private fun export(from: LocalDate, to: LocalDate, gpx: Boolean) {
        toast("轉檔中…")
        App.bg {
            val dir = ExportProvider.dir(this)
            dir.listFiles()?.forEach { it.delete() }
            val r = runCatching { if (gpx) TrackExport.gpx(dir, from, to) else TrackExport.kml(dir, from, to) }
            App.ui {
                r.onSuccess { res -> afterExport(res, gpx) }
                    .onFailure { toast(it.message ?: "轉檔失敗") }
            }
        }
    }

    private fun afterExport(res: TrackExport.Result, gpx: Boolean) {
        val f = res.file
        val size = if (f.length() > 1048576) String.format(Locale.US, "%.1f MB", f.length() / 1048576.0) else "${f.length() / 1024 + 1} KB"
        val uri = ExportProvider.uri(this, f)
        val mime = ExportProvider.mime(f.name)
        val share: () -> Unit = {
            runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "分享 ${f.name}"))
            }.onFailure { toast("沒有可分享的 App") }
        }
        val save: () -> Unit = {
            pendingSave = f
            runCatching {
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(if (gpx) "application/gpx+xml" else "application/vnd.google-earth.kml+xml").putExtra(Intent.EXTRA_TITLE, f.name), REQ_SAVE)
            }.onFailure { toast("找不到檔案管理員") }
        }
        val earth: () -> Unit = { openInEarth(uri, mime) }
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (!gpx) items.add(Pair("用 Google 地球開啟", earth))
        items.add(Pair("分享（傳到電腦、LINE、雲端）", share))
        items.add(Pair("存到手機（下載資料夾等）", save))
        AlertDialog.Builder(this).setTitle("已轉好 ${f.name}")
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
            .setNegativeButton("關閉", null).show()
        toast("${res.days} 天、約 ${km(res.km)} 公里、$size")
    }

    private fun openInEarth(uri: Uri, mime: String) {
        val base = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val installed = runCatching { packageManager.getPackageInfo(GEARTH, 0); true }.getOrDefault(false)
        if (!installed) {
            AlertDialog.Builder(this).setMessage("這支手機還沒裝 Google 地球。要去 Play 商店安裝嗎？\n（也可以用「分享」傳到電腦，用 Google Earth Pro 開。）")
                .setNegativeButton("取消", null)
                .setPositiveButton("去安裝") { _, _ -> openMaps("market://details?id=$GEARTH", fallback = "https://play.google.com/store/apps/details?id=$GEARTH") }.show()
            return
        }
        runCatching { startActivity(Intent(base).setPackage(GEARTH)) }
            .recoverCatching { startActivity(Intent.createChooser(base, "用哪個 App 開啟")) }
            .onFailure {
                AlertDialog.Builder(this).setTitle("Google 地球沒有直接打開")
                    .setMessage("請改按「存到手機」，再到 Google 地球 App：☰ → 專案 → 開啟 → 匯入 KML 檔案，選剛剛存的檔案。")
                    .setPositiveButton("確定", null).show()
            }
    }

    private fun openMaps(url: String, fallback: String? = null) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .recoverCatching { if (fallback != null) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallback))) else throw it }
            .onFailure { toast("找不到可以開啟的 App") }
    }

    // ---------- 街景散步 ----------
    private fun startWalk(day: LocalDate) {
        val go = {
            val tr = TimelineData.track(day, day)
            val pts = StreetWalk.build(tr, Prefs.int(StreetWalk.K_SPACING, 100))
            if (pts.size < 2) toast("這一天的點太少，換一天試試")
            else {
                toast("共 ${pts.size} 個點，用通知列的「下一點 ▶」往前走")
                StreetWalk.start(this, day.toString(), pts)
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingWalk = go
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        } else go()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_NOTIF) return
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED)
            toast("沒有通知權限：請回到這個畫面按「下一點 ▶」切換")
        pendingWalk?.invoke(); pendingWalk = null
    }

    // ---------- 更多 ----------
    private fun replayInMaps(day: LocalDate) {
        val tr = TimelineData.track(day, day)
        if (tr.size < 2) { toast("這一天的點太少"); return }
        val stops = tr.filter { it.visit }.distinctBy { "${(it.lat * 2000).toInt()},${(it.lng * 2000).toInt()}" }
        val picks = (if (stops.size >= 2) TrackExport.sample(stops, 10) else TrackExport.sample(tr, 10)).let {
            if (it.size > 10) it.take(9) + it.last() else it
        }
        fun c(p: TimelineData.Pt) = String.format(Locale.US, "%.6f,%.6f", p.lat, p.lng)
        val mid = picks.drop(1).dropLast(1).joinToString("|") { c(it) }
        val url = "https://www.google.com/maps/dir/?api=1&origin=${c(picks.first())}&destination=${c(picks.last())}" +
            (if (mid.isNotEmpty()) "&waypoints=" + Uri.encode(mid) else "")
        openMaps(url)
    }

    private fun onThisDay() {
        val list = TimelineData.onThisDay()
        val today = LocalDate.now()
        if (list.isEmpty()) {
            AlertDialog.Builder(this).setTitle("那年今日").setMessage("往年的 ${today.monthValue} 月 ${today.dayOfMonth} 日沒有時間軸資料。").setPositiveButton("確定", null).show()
            return
        }
        val labels = list.map { d ->
            val vs = TimelineData.visitsIn(d, d)
            "${d.year} 年（${today.year - d.year} 年前）・停留 ${vs.size} 處、${km(TimelineData.lengthKm(TimelineData.track(d, d)))} 公里"
        }
        AlertDialog.Builder(this).setTitle("那年今日：${today.monthValue} 月 ${today.dayOfMonth} 日")
            .setItems(labels.toTypedArray()) { _, w -> setDay(list[w]); toast("已切到 ${list[w]}") }
            .setNegativeButton("關閉", null).show()
    }

    private fun topPlaces() {
        val ps = TimelineData.topPlaces(10)
        if (ps.isEmpty()) { toast("沒有停留地點資料"); return }
        val labels = ps.mapIndexed { i, p ->
            val h = p.minutes / 60
            "${i + 1}. ${TimelineData.typeLabel(p.type)}　去過 ${p.count} 次・共 ${if (h > 0) "$h 小時" else "${p.minutes} 分"}\n　最近一次 ${TimelineData.date(p.last)}"
        }
        AlertDialog.Builder(this).setTitle("最常去的地方（點了看是哪裡）")
            .setItems(labels.toTypedArray()) { _, w -> val p = ps[w]; openMaps(TrackExport.mapsLink(p.lat, p.lng, p.placeId)) }
            .setNegativeButton("關閉", null).show()
    }
}
