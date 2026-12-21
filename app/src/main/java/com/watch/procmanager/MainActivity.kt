package com.watch.procmanager

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.ScalingLazyColumn
import androidx.wear.compose.material.ScalingLazyListState
import androidx.wear.compose.material.SwipeToDismissBox
import androidx.wear.compose.material.SwipeToDismissValue
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.rememberScalingLazyListState
import androidx.wear.compose.material.rememberSwipeToDismissBoxState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // ---------- UI 状态 ----------
    private var screen by mutableStateOf("home") // home | list | confirm
    private var binderAlive by mutableStateOf(false)
    private var granted by mutableStateOf(false)
    private var loading by mutableStateOf(false)
    private var processes by mutableStateOf<List<RunningProcess>>(emptyList())
    private var mem by mutableStateOf<MemoryInfo?>(null)
    private var selected by mutableStateOf<RunningProcess?>(null)
    // 详情页运行明细 / 来源页（list 或 battery，返回时回到对应页）
    private var appDetail by mutableStateOf<ProcessManager.AppDetail?>(null)
    private var loadingDetail by mutableStateOf(false)
    private var detailFrom by mutableStateOf("list")
    private var icons by mutableStateOf<Map<String, Bitmap>>(emptyMap())
    private var procScope by mutableStateOf(ProcessManager.SCOPE_THIRD)
    private var battery by mutableStateOf<ProcessManager.BatteryStatsInfo?>(null)
    private var loadingBattery by mutableStateOf(false)
    // 耗电页是否按应用区分显示（关=只显示总体合计）
    private var batteryPerApp by mutableStateOf(true)
    // 是否显示"无图标的系统服务进程"（默认关）：这类是手表运行必需的原生服务/HAL，不建议结束
    private var showSysServices by mutableStateOf(false)
    // 被锁定的应用（一键清理时跳过），持久化在 SharedPreferences
    private var lockedApps by mutableStateOf<Set<String>>(emptySet())

    // ---------- 表冠设置 ----------
    private lateinit var prefs: android.content.SharedPreferences
    private var rotaryReversed by mutableStateOf(false)
    private var rotaryStep by mutableStateOf(1) // 0=小 1=中 2=大 3=极大
    // 滚动模式：true=平滑惯性（逐帧缓动，丝滑）；false=跟手（每次转动立即移动固定距离）
    private var smoothScroll by mutableStateOf(true)
    // 表冠转动触觉反馈开关 + 振动间隔（毫秒，档位见 VIB_INTERVALS）
    private var rotaryVibrate by mutableStateOf(true)
    private var vibInterval by mutableStateOf(120)
    private val vibIntervals = intArrayOf(60, 120, 250, 500)
    // 振动强度（幅度 1~255）：小70 / 中120 / 大185 / 极大255。三星线性马达偏弱可选更大档
    private var vibStrength by mutableStateOf(120)
    private val vibStrengths = intArrayOf(70, 120, 185, 255)
    private fun strengthLabel(v: Int): String = when (v) { 70 -> "小"; 120 -> "中"; 185 -> "大"; 255 -> "极大"; else -> "中" }

    /** 当前可见页面的滚动状态，供表冠（rotary）事件驱动 */
    private var currentScrollState: ScalingLazyListState? = null

    // ---------- 平滑滚动状态机 ----------
    // 表圈事件比屏幕刷新率高：先把像素累积到 pendingPx，再由一个常驻协程
    // 每帧按比例消费，形成"先快后慢"的惯性减速，消除一格一格的顿挫感
    private var pendingPx = 0f
    private var smoothJob: Job? = null
    /** AndroidUiDispatcher 自带 MonotonicFrameClock（挂接 Choreographer），供 withFrameNanos 逐帧调度 */
    private val smoothScope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.CurrentThread)

    // ---------- 表冠输入归一化 ----------
    // 各厂商 AXIS_SCROLL 量纲不一致（OPPO Watch X2 高密度圆屏尤其明显）：
    // 用短时间窗把连发事件合并成「一格」，累计量限幅 ±1，避免一次转动跨过大半个列表。
    private var lastRotaryTime = 0L
    private var rotaryWindowDelta = 0f
    private val rotaryWindowMs = 50L

    /** 每格位移按屏幕短边自适应，不再随 density 放大（466 屏约 60px） */
    private fun rotaryPxPerNotch(): Float =
        minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) * 0.13f

    /** 把一次表冠转动换算成像素并滚动当前列表 */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL) {
            val delta = event.getAxisValue(MotionEvent.AXIS_SCROLL)
            val st = currentScrollState
            if (delta != 0f && st != null) {
                // 50ms 时间窗内合并连发事件：只取「本窗累计量的增量」，且累计量限幅 ±1
                val now = SystemClock.uptimeMillis()
                if (now - lastRotaryTime > rotaryWindowMs) rotaryWindowDelta = 0f
                lastRotaryTime = now
                val before = rotaryWindowDelta
                rotaryWindowDelta = (rotaryWindowDelta + delta).coerceIn(-1f, 1f)
                val eff = rotaryWindowDelta - before
                if (eff == 0f) return true // 本窗已到一格上限，吞掉连发，避免跳太快
                val stepMul = when (rotaryStep) {
                    0 -> 0.5f
                    2 -> 2f
                    3 -> 3f
                    else -> 1f
                }
                val sign = if (rotaryReversed) -1f else 1f
                val px = eff * rotaryPxPerNotch() * stepMul * sign
                vibrateTick()
                if (smoothScroll) {
                    enqueueSmoothScroll(st, px)
                } else {
                    scope.launch { st.scrollBy(px) }
                }
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    /** 表冠转动的触觉反馈：8ms 短脉冲波形（任何线性马达都响应），间隔可调防快转连震 */
    private var lastVib = 0L
    private fun vibrateTick() {
        if (!rotaryVibrate) return
        val now = SystemClock.uptimeMillis()
        if (now - lastVib < vibInterval) return
        lastVib = now
        try {
            // API 31+ 必须走 VibratorManager（老渠道在部分新 ROM 上拿到的振动器不生效）
            val v: Vibrator = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            // 不用 EFFECT_TICK：三星等设备对预设效果可能静默忽略（不抛异常也无输出）。
            // 改用显式波形：8ms、幅度按硬件能力控制，物理上必然产生触感
            val effect = if (v.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(longArrayOf(0, 8), intArrayOf(0, vibStrength), -1)
            } else {
                VibrationEffect.createWaveform(longArrayOf(0, 8), -1)
            }
            v.vibrate(effect)
        } catch (_: Exception) {
            // 个别设备振动器异常，静默忽略
        }
    }

    /** 平滑模式：累积转动量，逐帧按比例消费（指数减速，连续转动时自然加速） */
    private fun enqueueSmoothScroll(st: ScalingLazyListState, px: Float) {
        pendingPx += px
        if (smoothJob?.isActive == true) return
        smoothJob = smoothScope.launch {
            try {
                while (kotlin.math.abs(pendingPx) > 0.5f) {
                    withFrameNanos { } // 等待下一帧，保证与屏幕刷新同节奏
                    if (kotlin.math.abs(pendingPx) <= 0.5f) break
                    // 每帧消费剩余量的 16%：一次滚动约 260~310ms 完成，慢转有连续过渡；
                    // 连续快转时累积量增大、速度随之提高，仍然跟手
                    var c = pendingPx * 0.16f
                    // 单帧上限收紧到约 1.8 格，防止快速转动时跳变
                    val maxPerFrame = rotaryPxPerNotch() * 1.8f
                    c = c.coerceIn(-maxPerFrame, maxPerFrame)
                    // 剩余不足 2px 时一次吃完，避免无限小步拖尾
                    if (kotlin.math.abs(pendingPx) < 2f) c = pendingPx
                    val consumed = st.scrollBy(c)
                    pendingPx -= consumed
                    // 已滚到列表边界、无法再消耗时，清空避免死循环
                    if (kotlin.math.abs(consumed) < 0.01f) pendingPx = 0f
                }
            } finally {
                pendingPx = 0f
                smoothJob = null
            }
        }
    }

    // ---------- 自动检查更新 ----------
    // 累计构建序号：从 v1.0 起按顺序累加的「第几个版本」（v3.5.0 = 第 40 个构建）。
    // 与 versionCode 解耦：versionCode 为配合内测包测试更新曾人为跳号到 296/320，不代表真实迭代次数。
    // 以后正式发版时此值 +1。
    private val buildSeq = 40
    private var autoCheckUpdate by mutableStateOf(true)
    private var updateInfo by mutableStateOf<UpdateInfo?>(null)
    private var skipVersionCode by mutableStateOf(0)
    private var updatePromptedThisSession by mutableStateOf(false)

    // 更新流程阶段：IDLE(不显示) → PROMPT(发现新版本) → DOWNLOADING(下载中) → DOWNLOADED(已下载待安装)
    private enum class UpdateStage { IDLE, PROMPT, DOWNLOADING, DOWNLOADED }
    private var updateStage by mutableStateOf(UpdateStage.IDLE)
    // 进入更新页前的来源页，关闭更新页时返回这里
    private var updateFromScreen = "home"
    // 下载进度：百分比 0..100、已下/总字节、速度(bytes/s)、预计剩余(秒)、线路名
    private var dlProgress by mutableStateOf(0f)
    private var dlBytes by mutableStateOf(0L)
    private var dlTotal by mutableStateOf(0L)
    private var dlSpeed by mutableStateOf(0L)
    private var dlRemain by mutableStateOf(0L)
    private var dlLine by mutableStateOf("分享页")
    private var downloadJob: Job? = null

    // APK 缓存：固定文件名，记录版本号；关闭对话框不删，只在发现更高版本时覆盖
    private fun cachedApkFile(): java.io.File = java.io.File(filesDir, "update/watch-procmanager.apk")
    private fun mb(b: Long): String = String.format("%.1f", b / 1048576.0)

    private data class UpdateInfo(
        val versionName: String, val versionCode: Int,
        val changelog: String, val pageUrl: String, val apkUrl: String,
        val downloadLine: String
    )

    // 更新源：发布页 version.json（主）+ GitHub raw version.json（备）
    private val updateSources = listOf(
        "https://a56551f245e5c23bc.app.workbuddy.host/version.json?sharecode=7EMBNV25LF",
        "https://raw.githubusercontent.com/chxmm/watch-proc-manager/main/version.json"
    )
    private val updatePageUrl = "https://a56551f245e5c23bc.app.workbuddy.host/?sharecode=7EMBNV25LF"
    // 发布页所有资源都必须带 sharecode，否则返回 403 HTML（这就是之前每次下载失败的根因）
    private val shareCode = "?sharecode=7EMBNV25LF"
    private val shareHost = "https://a56551f245e5c23bc.app.workbuddy.host/"
    private val githubApkBase = "https://raw.githubusercontent.com/chxmm/watch-proc-manager/main/apk/"

    // 双源测速：更新弹窗出现后立刻并发测两个安装包地址的首字节延时，取最低的一条下载
    private var probeJob: Job? = null
    @Volatile private var probeResult: Pair<String, String>? = null // (apkUrl, 线路名)

    private fun fetchUpdateText(url: String): String {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 2500
        c.readTimeout = 2500
        c.requestMethod = "GET"
        try {
            if (c.responseCode != 200) return ""
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** 解析单个 version.json；发布页拼出的 APK 地址补上 sharecode */
    private fun parseUpdateInfo(u: String): UpdateInfo? {
        val text = fetchUpdateText(u)
        if (text.isBlank()) return null
        val j = org.json.JSONObject(text)
        val code = j.optInt("versionCode", 0)
        if (code <= 0) return null
        val base = u.substringBeforeLast("/") + "/"
        val apk = j.optString("apkUrl", "")
        val isShare = u.contains("app.workbuddy.host")
        var apkUrl = if (apk.startsWith("http")) apk else base + apk
        if (isShare && !apkUrl.contains("sharecode=")) {
            apkUrl += if (apkUrl.contains("?")) "&$shareCode" else shareCode
        }
        return UpdateInfo(
            j.optString("versionName", ""), code,
            j.optString("changelog", ""),
            if (isShare) updatePageUrl else "https://github.com/chxmm/watch-proc-manager",
            apkUrl,
            if (isShare) "分享页" else "GitHub"
        )
    }

    /** 两个候选安装包地址：发布页（分享页）/ GitHub raw，线路名用于进度页显示 */
    private fun apkCandidates(info: UpdateInfo): List<Pair<String, String>> {
        val f = "watch-procmanager-v${info.versionName}.apk"
        return listOf(shareHost + f + shareCode to "分享页", githubApkBase + f to "GitHub")
    }

    /** 并发测速：只连到首字节（Range 1 字节），比的是建立连接+首响应的延时 */
    private suspend fun probeFastest(cands: List<Pair<String, String>>): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            cands.map { (url, line) ->
                async {
                    val t0 = SystemClock.elapsedRealtime()
                    try {
                        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        c.connectTimeout = 2500
                        c.readTimeout = 2500
                        c.requestMethod = "GET"
                        c.setRequestProperty("Range", "bytes=0-0")
                        c.instanceFollowRedirects = true
                        val code = c.responseCode
                        val dt = SystemClock.elapsedRealtime() - t0
                        c.disconnect()
                        if (code == 200 || code == 206) Triple(url, line, dt) else null
                    } catch (_: Throwable) {
                        null
                    }
                }
            }.awaitAll().filterNotNull().minByOrNull { it.third }?.let { it.first to it.second }
        }

    /** 弹窗一出现就开始测速，用户点「下载」时通常结果已就绪 */
    private fun startProbe(info: UpdateInfo) {
        probeJob?.cancel()
        probeResult = null
        probeJob = scope.launch {
            probeFastest(apkCandidates(info))?.let { probeResult = it }
        }
    }

    /** manual=true 为用户点「检查更新」，无论有无更新都给反馈 */
    private fun checkUpdate(manual: Boolean) {
        scope.launch {
            // 两个 version.json 并发请求，谁先拿到有效结果就立刻用、并取消其余；
            // 不再 awaitAll 等最慢的那个源（原来打开应用要等 5~6 秒才弹）。
            val ch = Channel<UpdateInfo>(1)
            val jobs = updateSources.map { u ->
                launch(Dispatchers.IO) {
                    try { parseUpdateInfo(u)?.let { ch.trySend(it) } } catch (_: Throwable) {}
                }
            }
            val found = withTimeoutOrNull(2500) { ch.receive() }
            jobs.forEach { it.cancel() }
            ch.close()
            if (found == null) {
                if (manual) toast("检查更新失败，请稍后再试")
                return@launch
            }
            if (found.versionCode > BuildConfig.VERSION_CODE &&
                found.versionCode != skipVersionCode && (manual || !updatePromptedThisSession)
            ) {
                updatePromptedThisSession = true
                updateInfo = found
                // 若本地已有该版本完整缓存（之前下过但没装），直接进入安装页，无需重新下载
                val cachedCode = prefs.getInt("cached_apk_code", 0)
                val cf = cachedApkFile()
                if (cachedCode == found.versionCode && cf.exists() && cf.length() > 100_000L) {
                    dlLine = prefs.getString("cached_apk_line", found.downloadLine) ?: found.downloadLine
                    dlTotal = cf.length()
                    dlBytes = cf.length()
                    enterUpdatePage(UpdateStage.DOWNLOADED)
                } else {
                    enterUpdatePage(UpdateStage.PROMPT)
                }
            } else if (manual) {
                toast("已是最新版本")
            }
        }
    }

    /** 应用内下载 APK：用测速选出的最快线路，失败自动切另一条；边下边写缓存并回调进度 */
    private fun startDownload(info: UpdateInfo) {
        downloadJob?.cancel()
        downloadJob = scope.launch {
            updateStage = UpdateStage.DOWNLOADING
            dlProgress = 0f; dlBytes = 0L; dlTotal = 0L; dlSpeed = 0L; dlRemain = 0L
            // 弹窗阶段已开始测速，这里等结果（最多 3s）；超时/失败则按默认顺序（分享页优先）
            val picked = withTimeoutOrNull(3000) { probeJob?.join(); probeResult }
            val cands = apkCandidates(info)
            val ordered = if (picked != null) listOf(picked) + cands.filter { it.first != picked.first } else cands
            dlLine = ordered.first().second
            var ok = false
            withContext(Dispatchers.IO) {
                for ((apkUrl, lineName) in ordered) {
                    withContext(Dispatchers.Main) {
                        dlLine = lineName
                        dlProgress = 0f; dlBytes = 0L; dlTotal = 0L; dlSpeed = 0L; dlRemain = 0L
                    }
                    var conn: java.net.HttpURLConnection? = null
                    try {
                        conn = java.net.URL(apkUrl).openConnection() as java.net.HttpURLConnection
                        conn.connectTimeout = 6000
                        conn.readTimeout = 10_000
                        conn.instanceFollowRedirects = true
                        if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
                        val total = conn.contentLength.toLong()
                        val cf = cachedApkFile()
                        cf.parentFile?.mkdirs()
                        if (cf.exists()) cf.delete()
                        val buf = ByteArray(16 * 1024)
                        var written = 0L
                        var lastT = SystemClock.elapsedRealtime()
                        var lastB = 0L
                        conn.inputStream.use { input ->
                            java.io.BufferedOutputStream(java.io.FileOutputStream(cf)).use { out ->
                                while (true) {
                                    if (!isActive) throw kotlinx.coroutines.CancellationException()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    written += n
                                    val now = SystemClock.elapsedRealtime()
                                    if (now - lastT >= 200L) {
                                        val speed = (written - lastB) * 1000L / (now - lastT).coerceAtLeast(1L)
                                        val pct = if (total > 0) (written * 100f / total) else 0f
                                        val remain = if (speed > 0 && total > written) (total - written) / speed else 0L
                                        withContext(Dispatchers.Main) {
                                            dlBytes = written; dlTotal = total
                                            dlSpeed = speed; dlRemain = remain
                                            dlProgress = pct.coerceIn(0f, 100f)
                                        }
                                        lastT = now; lastB = written
                                    }
                                }
                            }
                        }
                        ok = written > 100_000L && (total <= 0L || written >= total * 0.98)
                        withContext(Dispatchers.Main) {
                            dlBytes = written; if (total > 0) dlTotal = total
                            dlProgress = 100f; dlSpeed = 0L; dlRemain = 0L
                        }
                        if (ok) {
                            prefs.edit()
                                .putInt("cached_apk_code", info.versionCode)
                                .putString("cached_apk_line", lineName)
                                .putLong("cached_apk_size", written)
                                .apply()
                            break
                        } else if (cf.exists()) {
                            cf.delete()
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        try { cachedApkFile().delete() } catch (_: Throwable) {}
                        ok = false
                    } finally {
                        try { conn?.disconnect() } catch (_: Throwable) {}
                    }
                }
            }
            if (!isActive) return@launch
            if (ok) updateStage = UpdateStage.DOWNLOADED
            else { toast("下载失败，请稍后重试"); updateStage = UpdateStage.PROMPT }
        }
    }

    /** 调起系统安装器安装已缓存的 APK */
    private fun installCachedApk() {
        val cf = cachedApkFile()
        if (!cf.exists() || cf.length() < 100_000L) { toast("安装包不存在，请重新下载"); return }
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this, "$packageName.fileprovider", cf
            )
            val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = uri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            try {
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    this, "$packageName.fileprovider", cf
                )
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
            } catch (_: Throwable) {
                toast("无法调起安装，请用系统文件管理器安装")
            }
        }
    }

    /** 进入更新页：记录来源页面，设为正式路由页（可侧滑返回） */
    private fun enterUpdatePage(stage: UpdateStage) {
        if (screen != "update") updateFromScreen = screen
        updateStage = stage
        screen = "update"
        // 发现新版本的弹窗一出现，立刻并发测两个安装包地址的延时
        if (stage == UpdateStage.PROMPT) updateInfo?.let { startProbe(it) }
    }

    private fun closeUpdateDialog() {
        updateStage = UpdateStage.IDLE
        updateInfo = null
        screen = updateFromScreen
    }

    /** 更新流程总入口：发现新版本页可表冠滚动；下载中/下载完成两页单屏静态显示 */
    @Composable
    private fun UpdateScreen() {
        when (updateStage) {
            UpdateStage.IDLE -> return
            UpdateStage.PROMPT -> UpdatePromptUi()
            UpdateStage.DOWNLOADING -> UpdateDownloadingUi()
            UpdateStage.DOWNLOADED -> UpdateDownloadedUi()
        }
    }

    /** 阶段1：发现新版本——完整页面，表冠可上下滚，顶部返回 + 4 个按钮都能滑到 */
    @Composable
    private fun UpdatePromptUi() {
        val info = updateInfo ?: return
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        ScalingLazyColumn(
            state = st,
            modifier = Modifier.fillMaxSize().background(Color(0xFF0B0F12)),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item { BackArrow(onBack = { closeUpdateDialog() }) }
            item {
                Text("发现新版本", fontSize = 14.sp, textAlign = TextAlign.Center)
            }
            item {
                Text("v${info.versionName}（Build $buildSeq）", fontSize = 11.sp, color = Color(0xFF9FB0BD), textAlign = TextAlign.Center)
            }
            item { Spacer(Modifier.size(4.dp)) }
            if (info.changelog.isNotBlank()) {
                item {
                    Text(info.changelog, fontSize = 10.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp))
                }
            }
            item { Spacer(Modifier.size(6.dp)) }
            item {
                Button(onClick = { startDownload(info) }, modifier = Modifier.fillMaxWidth(0.86f)) {
                    Text("下载并安装")
                }
            }
            item { UpdateDlgBtn("稍后") { closeUpdateDialog() } }
            item { UpdateDlgBtn("本次不更新") { skipVersionCode = info.versionCode; closeUpdateDialog() } }
            item {
                UpdateDlgBtn("关闭自动更新") {
                    autoCheckUpdate = false
                    prefs.edit().putBoolean("auto_check_update", false).apply()
                    closeUpdateDialog()
                }
            }
        }
    }

    /** 阶段2：下载中——单屏静态页（不滚动、无顶部返回）：标题 → 速度·剩余 → 蓝色大字已下/总量 → 左百分比 → 横进度条 → 线路 */
    @Composable
    private fun UpdateDownloadingUi() {
        val info = updateInfo
        val speedTxt = if (dlSpeed >= 1024L * 1024)
            String.format("%.1f MB/s", dlSpeed / 1048576.0)
        else String.format("%d KB/s", dlSpeed / 1024)
        val remainTxt = if (dlRemain >= 60) "${dlRemain / 60}分${dlRemain % 60}秒" else "${dlRemain}秒"
        val pct = (dlProgress / 100f).coerceIn(0f, 1f)
        // 单页显示完，不接表冠滚动
        SideEffect { currentScrollState = null }
        Column(
            modifier = Modifier.fillMaxSize().background(Color(0xFF0B0F12)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("下载中 v${info?.versionName ?: ""}", fontSize = 15.sp, color = Color.White, textAlign = TextAlign.Center)
            Text("$speedTxt · 预计剩余 $remainTxt", fontSize = 11.sp, color = Color(0xFFC8D2DA), textAlign = TextAlign.Center)
            Spacer(Modifier.size(8.dp))
            // 蓝色大字：下载的量 / 总安装包大小
            Text(
                "${mb(dlBytes)} / ${mb(dlTotal)} MB",
                fontSize = 22.sp, color = Color(0xFF4DA3FF), textAlign = TextAlign.Center
            )
            Spacer(Modifier.size(8.dp))
            // 左侧百分比（0~100%）
            Text(
                "${dlProgress.toInt()}%", fontSize = 13.sp, color = Color(0xFF4DA3FF),
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth(0.78f)
            )
            // 横向进度条：深色轨道 + 蓝色已完成 + 白色圆点滑块
            Box(
                Modifier.fillMaxWidth(0.78f).height(10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0xFF263845)))
                Box(
                    Modifier.fillMaxWidth(pct.coerceAtLeast(0.001f)).height(4.dp)
                        .clip(CircleShape).background(Color(0xFF4DA3FF))
                )
                Box(
                    Modifier.fillMaxWidth(pct.coerceAtLeast(0.001f)).height(10.dp),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(Color.White))
                }
            }
            Spacer(Modifier.size(8.dp))
            Text("下载线路：$dlLine", fontSize = 11.sp, color = Color(0xFFC8D2DA), textAlign = TextAlign.Center)
            Spacer(Modifier.size(6.dp))
            UpdateDlgBtn("取消下载") { closeUpdateDialog() }
        }
    }

    /** 阶段3：下载完成——单屏静态页（不滚动、无顶部返回），点自绘图标调起系统安装器 */
    @Composable
    private fun UpdateDownloadedUi() {
        val info = updateInfo ?: return
        // 单页显示完，不接表冠滚动
        SideEffect { currentScrollState = null }
        Column(
            modifier = Modifier.fillMaxSize().background(Color(0xFF000000)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("v${info.versionName} 已下载完成", fontSize = 12.sp, textAlign = TextAlign.Center)
            Text("点圆圈调起安装", fontSize = 9.sp, color = Color(0xFFAAAAAA), textAlign = TextAlign.Center)
            Spacer(Modifier.size(8.dp))
            Image(
                painter = painterResource(R.drawable.ic_install_apk),
                contentDescription = "安装",
                modifier = Modifier.size(88.dp).clickable { installCachedApk() }
            )
            Spacer(Modifier.size(8.dp))
            Text("在系统界面点「安装」确认", fontSize = 9.sp, color = Color(0xFFAAAAAA), textAlign = TextAlign.Center)
            Spacer(Modifier.size(6.dp))
            UpdateDlgBtn("稍后") { closeUpdateDialog() }
        }
    }

    @Composable
    private fun UpdateDlgBtn(text: String, onClick: () -> Unit) {
        Text(
            text, fontSize = 11.sp, color = Color(0xFF7FC4FF),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF12293B))
                .border(1.dp, Color(0xFF3D82C4), RoundedCornerShape(16.dp))
                .clickable { onClick() }
                .padding(vertical = 8.dp)
        )
    }

    /** 参考图样式的小开关：蓝色 track + 白色圆点，默认开 */
    @Composable
    private fun MiniSwitch(checked: Boolean, onToggle: () -> Unit) {
        Box(
            modifier = Modifier
                .size(width = 26.dp, height = 14.dp)
                .clip(CircleShape)
                .background(if (checked) Color(0xFF2196F3) else Color(0xFF555555))
                .clickable { onToggle() },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .offset(x = if (checked) 14.dp else 2.dp)
                    .clip(CircleShape)
                    .background(Color.White)
            )
        }
    }

    // ---------- Shizuku 监听 ----------
    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        binderAlive = true
        refreshPermission()
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        binderAlive = false
        granted = false
    }
    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { _ /* requestCode */, grantResult ->
            refreshPermission()
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                loadProcesses(goList = true)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 读取表冠设置
        prefs = getSharedPreferences("proc_settings", MODE_PRIVATE)
        rotaryReversed = prefs.getBoolean("rotary_reversed", false)
        rotaryStep = prefs.getInt("rotary_step", 1)
        smoothScroll = prefs.getBoolean("smooth_scroll", true)
        rotaryVibrate = prefs.getBoolean("rotary_vibrate", true)
        vibInterval = prefs.getInt("vib_interval", 120)
        vibStrength = prefs.getInt("vib_strength", 120)
        autoCheckUpdate = prefs.getBoolean("auto_check_update", true)
        batteryPerApp = prefs.getBoolean("battery_per_app", true)
        showSysServices = prefs.getBoolean("show_sys_services", false)
        lockedApps = prefs.getString("locked_apps", "")!!
            .split(",").filter { it.isNotBlank() }.toSet()

        // 首次打开显示引导，完成后写入 guide_done 不再重复显示
        if (!prefs.getBoolean("guide_done", false)) screen = "guide"

        // 注册监听（sticky：立即回调一次当前状态）
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)

        refreshPermission()

        // 打开应用时自动检查更新（开关默认开，可在关于页关掉）
        if (autoCheckUpdate) {
            scope.launch {
                kotlinx.coroutines.delay(100)
                checkUpdate(false)
            }
        }

        setContent {
            MaterialTheme {
                App()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        smoothScope.cancel()
        scope.cancel()
    }

    // ---------- 逻辑 ----------

    private fun refreshPermission() {
        // 后台线程做 binder 调用，避免拖慢冷启动首帧
        scope.launch(Dispatchers.IO) {
            val g = ShizukuHelper.isGranted()
            // 已授权时顺手把内存概况也取回来，主页打开即显示（后台线程，不影响流畅度）
            val m = if (g) {
                try {
                    ProcessManager.readMemoryInfo()
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }
            withContext(Dispatchers.Main) {
                granted = g
                if (m != null) mem = m
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /**
     * 打开某应用的详情页。from 指明来源页（list / battery），返回时回到原处。
     * 若来自动画耗电页，可能没有对应 RunningProcess，则临时构造一个。
     * 同时按包名异步采集内存/CPU/前后台时间明细。
     */
    private fun openAppDetail(pkg: String, label: String, from: String) {
        detailFrom = from
        appDetail = null
        // 进程列表里已经在跑的应用，带上真实 pid/rss；否则构造占位
        selected = processes.firstOrNull { it.packageName == pkg }
            ?: RunningProcess(pkg, label, emptyList(), 0L)
        screen = "confirm"
        loadingDetail = true
        scope.launch(Dispatchers.IO) {
            val detail = try {
                ProcessManager.collectAppDetail(pkg)
            } catch (e: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                loadingDetail = false
                appDetail = detail
            }
        }
    }

    /** 切换应用的"一键清理保护锁"，状态持久化 */
    private fun toggleLock(pkg: String) {
        val nowLocked = pkg !in lockedApps
        lockedApps = if (nowLocked) lockedApps + pkg else lockedApps - pkg
        prefs.edit().putString("locked_apps", lockedApps.joinToString(",")).apply()
        toast(if (nowLocked) "已锁定，一键清理将跳过此应用" else "已解锁，一键清理会清理此应用")
    }

    private fun loadProcesses(goList: Boolean) {
        if (loading) return
        loading = true
        scope.launch(Dispatchers.IO) {
            try {
                if (!ShizukuHelper.isGranted()) {
                    withContext(Dispatchers.Main) { loading = false }
                    return@launch
                }
                // 单次 shell 命令取回内存 + 进程数据（v1.3 性能优化）
                val snap = ProcessManager.collectSnapshot(applicationContext, procScope, showSysServices)
                // 解析每个应用的真实图标（等比缩放 + 圆形裁剪，与启动器显示一致）
                val iconMap = HashMap<String, Bitmap>()
                for (p in snap.processes) {
                    try {
                        iconMap[p.packageName] =
                            renderIcon(packageManager.getApplicationIcon(p.packageName))
                    } catch (e: Exception) {
                        // 找不到图标就跳过，列表显示时回退为首字母
                    }
                }
                withContext(Dispatchers.Main) {
                    mem = snap.mem
                    processes = snap.processes
                    // 合并而非覆盖：避免把耗电页已加载的图标冲掉
                    icons = icons + iconMap
                    loading = false
                    if (goList) screen = "list"
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loading = false
                    toast("读取失败：${e.javaClass.simpleName}${e.message?.let { ": $it" } ?: ""}")
                }
            }
        }
    }

    /**
     * 把任意 Drawable 渲染成 48x48 位图：
     * - 普通图标：等比缩放居中（修复旧版只设宽度导致的椭圆变形）
     * - 自适应图标（AdaptiveIconDrawable）：铺满后按圆形裁剪，与启动器显示一致
     */
    private fun renderIcon(drawable: Drawable, size: Int = 48): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        if (Build.VERSION.SDK_INT >= 26 && drawable is AdaptiveIconDrawable) {
            val circle = Path().apply {
                addCircle(size / 2f, size / 2f, size / 2f, Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(circle)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            canvas.restore()
        } else {
            val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: size
            val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: size
            val scale = minOf(size.toFloat() / w, size.toFloat() / h)
            val dw = (w * scale).toInt().coerceAtLeast(1)
            val dh = (h * scale).toInt().coerceAtLeast(1)
            drawable.setBounds((size - dw) / 2, (size - dh) / 2, (size + dw) / 2, (size + dh) / 2)
            drawable.draw(canvas)
        }
        return bmp
    }

    private fun runAction(pkg: String, buildCmd: (String) -> String, successMsg: String) {
        loading = true
        scope.launch(Dispatchers.IO) {
            val out = try {
                ProcessManager.runShell(buildCmd(pkg))
            } catch (e: Exception) {
                "error: ${e.javaClass.simpleName}: ${e.message}"
            }
            val ok = ProcessManager.isOk(out)
            withContext(Dispatchers.Main) {
                loading = false
                toast(if (ok) successMsg else "执行失败，请确认 Shizuku/Whizuku 正在运行且已授权")
                screen = "list"
                loadProcesses(goList = false)
            }
        }
    }

    // ---------- UI ----------

    @Composable
    private fun App() {
        when (screen) {
            "guide" -> GuideScreen()
            "update" -> SwipeBack({ closeUpdateDialog() }) { UpdateScreen() }
            "locked" -> SwipeBack({ screen = "about" }) { LockedAppsScreen() }
            "list" -> SwipeBack({ screen = "home" }) { ListScreen() }
            "confirm" -> SwipeBack({ screen = detailFrom }) { ConfirmScreen() }
            "battery" -> SwipeBack({ screen = "home" }) { BatteryScreen() }
            "breset" -> SwipeBack({ screen = "battery" }) { BatteryResetScreen() }
            "about" -> SwipeBack({ screen = "home" }) { AboutScreen() }
            "reward" -> SwipeBack({ screen = "about" }) { RewardScreen() }
            else -> HomeScreen()
        }
    }

    /**
     * 侧滑返回：页面本体跟手向右滑动，背后不渲染任何内容（透明背景），
     * 松手时超过阈值则动画滑出屏外再返回，否则弹性回弹。
     * 不用系统 SwipeToDismissBox：其边缘触点在小米 Watch 5 上被固件吞掉，
     * 自绘手势监听整个页面，任何位置右滑都能触发。
     */
    @Composable
    private fun SwipeBack(onBack: () -> Unit, content: @Composable () -> Unit) {
        val slideX = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()
        val widthPx = with(LocalDensity.current) {
            LocalConfiguration.current.screenWidthDp.dp.toPx()
        }
        val threshold = widthPx * 0.35f
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { scope.launch { slideX.snapTo(0f) } },
                        onHorizontalDrag = { change, amount ->
                            change.consume()
                            // 跟手：页面实时跟随手指向右移动（只允许右滑）
                            val next = (slideX.value + amount).coerceIn(0f, widthPx)
                            scope.launch { slideX.snapTo(next) }
                        },
                        onDragEnd = {
                            scope.launch {
                                if (slideX.value >= threshold) {
                                    // 滑出屏外（快速平滑动画），动画结束后切页
                                    slideX.animateTo(widthPx, tween(180, easing = FastOutSlowInEasing))
                                    onBack()
                                } else {
                                    // 未达阈值：弹性回弹
                                    slideX.animateTo(0f, spring())
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch { slideX.animateTo(0f, spring()) }
                        }
                    )
                }
                .absoluteOffset { IntOffset(slideX.value.toInt(), 0) }
        ) { content() }
    }

    private fun scopeLabel(s: Int): String = when (s) {
        ProcessManager.SCOPE_ALL -> "全部应用"
        ProcessManager.SCOPE_SYSTEM -> "仅系统应用"
        else -> "第三方应用"
    }

    private fun formatUptime(sec: Long): String {
        val d = sec / 86400
        val h = (sec % 86400) / 3600
        val m = (sec % 3600) / 60
        return when {
            d > 0 -> "${d}天${h}小时${m}分"
            h > 0 -> "${h}小时${m}分"
            else -> "${m}分钟"
        }
    }

    /** 明细时长：CPU 等较短时间显示到秒，较长显示到分 */
    private fun detailDuration(sec: Long): String = when {
        sec < 0 -> "不支持"
        sec < 60 -> "${sec}秒"
        sec < 3600 -> "${sec / 60}分${sec % 60}秒"
        sec < 86400 -> "${sec / 3600}小时${(sec % 3600) / 60}分"
        else -> formatUptime(sec)
    }

    private fun loadBattery() {
        if (loadingBattery) return
        loadingBattery = true
        scope.launch(Dispatchers.IO) {
            val b = try {
                // 与首页进程范围联动：第三方 / 全部 / 系统
                ProcessManager.collectBattery(applicationContext, procScope, showSysServices)
            } catch (e: Exception) {
                null
            }
            // 耗电页也需要图标：为统计到的应用补加载真实图标。
            // 此前 icons 缓存只在 loadProcesses() 里填充，导致没进过"查看进程"时
            // 耗电页只有首字文字没有图标，这里独立补齐，两处互不依赖。
            val extraIcons = HashMap<String, Bitmap>()
            b?.drains?.forEach { d ->
                if (d.packageName !in icons) {
                    try {
                        extraIcons[d.packageName] =
                            renderIcon(packageManager.getApplicationIcon(d.packageName))
                    } catch (_: Exception) {
                        // 取不到图标则让 AppIcon 回退显示首字
                    }
                }
            }
            withContext(Dispatchers.Main) {
                loadingBattery = false
                if (b != null) {
                    if (extraIcons.isNotEmpty()) icons = icons + extraIcons
                    battery = b
                } else {
                    toast("读取耗电数据失败，请确认 Shizuku/Whizuku 正在运行且已授权")
                }
            }
        }
    }

    private fun runBatteryReset() {
        loadingBattery = true
        scope.launch(Dispatchers.IO) {
            // CPU 估算模式在应用内累计，走应用内重置；系统模式走 batterystats --reset
            val isCpu = battery?.source == ProcessManager.BATTERY_SOURCE_CPU
            val ok = try {
                if (isCpu) {
                    ProcessManager.resetCpuAccumulation(applicationContext)
                    true
                } else {
                    ProcessManager.resetBatteryStats()
                }
            } catch (e: Exception) {
                false
            }
            withContext(Dispatchers.Main) {
                loadingBattery = false
                screen = "battery"
                if (ok) {
                    battery = null
                    toast("已重置，之后从现在开始计量")
                    loadBattery()
                } else {
                    toast("重置失败，请确认已授权")
                }
            }
        }
    }

    @Composable
    private fun HomeScreen() {
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        ScalingLazyColumn(state = st, modifier = Modifier.fillMaxSize()) {
            item {
                Text(
                    "手表进程管家",
                    fontSize = 18.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                val status = when {
                    !binderAlive -> "未检测到 Shizuku / Whizuku 服务"
                    granted -> "已授权，可管理进程"
                    else -> "服务运行中，尚未授权"
                }
                Text(status, fontSize = 12.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            }
            if (!binderAlive) {
                item {
                    Text(
                        "请先启动手表上的 Shizuku 或 Whizuku\n（用哪种方式激活均可，启动后回到本应用自动识别）",
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            if (binderAlive && !granted) {
                if (ShizukuHelper.shouldShowRationale()) {
                    item {
                        Text(
                            "权限曾被拒绝\n请在 Shizuku/Whizuku 应用设置中允许本应用，或点下方按钮再次申请",
                            fontSize = 10.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                item {
                    Chip(
                        onClick = { ShizukuHelper.requestPermission() },
                        label = { Text("申请 Shizuku / Whizuku 权限") },
                        colors = ChipDefaults.primaryChipColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            item {
                Chip(
                    onClick = { loadProcesses(goList = true) },
                    enabled = granted && !loading,
                    label = { Text(if (loading) "读取中…" else "查看后台进程") },
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = {
                        runAction("", { ProcessManager.killThirdParty(lockedApps) }, "已清理第三方后台")
                    },
                    enabled = granted && !loading,
                    label = { Text("一键清理后台") },
                    secondaryLabel = {
                        Text(
                            if (lockedApps.isEmpty()) "仅第三方应用，不碰系统应用"
                            else "仅第三方 · 跳过 ${lockedApps.size} 个锁定应用",
                            maxLines = 1
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = {
                        procScope = (procScope + 1) % 3
                        // 范围变了，耗电统计同步失效，进耗电页时按新范围重新加载
                        battery = null
                        // 已经加载过列表就按新范围静默刷新
                        if (processes.isNotEmpty() && !loading) loadProcesses(goList = false)
                    },
                    enabled = granted,
                    label = { Text("进程范围：${scopeLabel(procScope)}") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = {
                        screen = "battery"
                        if (battery == null && !loadingBattery) loadBattery()
                    },
                    enabled = granted,
                    label = { Text("耗电统计 / 运行时间") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = { screen = "about" },
                    label = { Text("关于 / 设置") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            mem?.let { m ->
                item {
                    Text(
                        "内存：${m.usedPercent}% 已用（剩余 ${m.availableKb / 1024} MB）",
                        fontSize = 10.sp,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                }
            }
            item {
                Text(
                    if (ShizukuHelper.uid() == 0) "当前为 ROOT 身份" else "当前为 ADB 身份",
                    fontSize = 9.sp,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    /** 顶部居中的小圆返回箭头（圆屏友好：显示在屏幕正中轴线上）；raise 可上移留顶部空间 */
    @Composable
    private fun BackArrow(onBack: () -> Unit, raise: Dp = 0.dp) {
        Box(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).offset(y = -raise),
            contentAlignment = Alignment.Center
        ) {
            Button(
                onClick = onBack,
                modifier = Modifier.size(34.dp),
                colors = ButtonDefaults.iconButtonColors()
            ) {
                Text("←", fontSize = 15.sp, textAlign = TextAlign.Center)
            }
        }
    }

    @Composable
    private fun ListScreen() {
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        ScalingLazyColumn(state = st, modifier = Modifier.fillMaxSize()) {
            item { BackArrow(onBack = { screen = "home" }) }
            item {
                Text(
                    "进程 ${processes.size} 个（${scopeLabel(procScope)}）",
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (loading) {
                item {
                    CircularProgressIndicator(modifier = Modifier.fillMaxWidth().padding(8.dp))
                }
            }
            items(processes.size) { i ->
                val p = processes[i]
                Chip(
                    onClick = { openAppDetail(p.packageName, p.label, "list") },
                    icon = { AppIcon(p.packageName, p.label) },
                    // 名字占满剩余宽度，锁标志顶到整行最右（紧跟名字后面）
                    label = {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(p.label, maxLines = 1, modifier = Modifier.weight(1f))
                            if (p.packageName in lockedApps) {
                                Spacer(Modifier.size(4.dp))
                                LockIcon(locked = true, size = 12.dp)
                            }
                        }
                    },
                    secondaryLabel = {
                        Text("PID ${p.pids.joinToString("/")} · ${p.rssKb / 1024} MB", maxLines = 1)
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (processes.isEmpty() && !loading) {
                item { Text("暂无后台进程", fontSize = 12.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
            }
            item {
                Chip(
                    onClick = { screen = "home" },
                    label = { Text("返回") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    /** 应用图标：优先显示真实图标，找不到时回退为应用名首字；size 可放大 */
    @Composable
    private fun AppIcon(pkg: String, label: String, size: Dp = 24.dp) {
        val bmp = icons[pkg]
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.size(size)
            )
        } else {
            Text(label.take(1), fontSize = (size.value * 0.66f).sp)
        }
    }

    /**
     * 矢量锁图标（自绘，不依赖 emoji 字体）：
     * 两种状态共用同一个挂锁轮廓，区别只在锁体是否填充。
     * - locked = true：锁体实心填充
     * - locked = false：只描边，中间留空（空心锁）
     */
    @Composable
    private fun LockIcon(locked: Boolean, size: androidx.compose.ui.unit.Dp = 18.dp) {
        val tint = MaterialTheme.colors.onSurface
        androidx.compose.foundation.Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val strokeW = w * 0.095f
            // 锁体：位于下半部，圆角矩形
            val bodyW = w * 0.76f
            val bodyH = h * 0.46f
            val bodyLeft = (w - bodyW) / 2f
            val bodyTop = h * 0.48f
            val corner = w * 0.135f
            // 锁梁：上半圆，圆心落在锁体顶部中线上
            val sr = bodyW * 0.31f
            drawArc(
                color = tint,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(w / 2f - sr, bodyTop - sr),
                size = Size(sr * 2f, sr * 2f),
                style = Stroke(width = strokeW, cap = StrokeCap.Round)
            )
            if (locked) {
                // 已锁：实心锁体
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(bodyLeft, bodyTop),
                    size = Size(bodyW, bodyH),
                    cornerRadius = CornerRadius(corner, corner)
                )
            } else {
                // 未锁：只画边框，中间留空
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(bodyLeft, bodyTop),
                    size = Size(bodyW, bodyH),
                    cornerRadius = CornerRadius(corner, corner),
                    style = Stroke(width = strokeW)
                )
            }
        }
    }

    private fun stepLabel(s: Int): String = when (s) {
        0 -> "小（慢）"
        2 -> "大（快）"
        3 -> "极大（最快）"
        else -> "中"
    }

    /** 已上锁的应用：进入时拍快照，解锁后条目保留原位，退出页面后才刷新（防误触导致条目消失） */
    @Composable
    private fun LockedAppsScreen() {
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        val snapshot = remember { lockedApps.toList() }
        // 独立补齐图标：icons 缓存原本只在 loadProcesses()/耗电页填充，直接进本页时为空、
        // AppIcon 只能回退显示首字母，看起来就是「没有图标」。这里按快照补加载真实图标，
        // 合并而非覆盖，与其他页面互不干扰。
        LaunchedEffect(Unit) {
            val missing = snapshot.filter { it !in icons }
            if (missing.isNotEmpty()) {
                val extra = withContext(Dispatchers.IO) {
                    val m = HashMap<String, Bitmap>()
                    missing.forEach { pkg ->
                        try {
                            m[pkg] = renderIcon(packageManager.getApplicationIcon(pkg))
                        } catch (_: Exception) {
                            // 取不到图标则让 AppIcon 回退显示首字
                        }
                    }
                    m
                }
                if (extra.isNotEmpty()) icons = icons + extra
            }
        }
        ScalingLazyColumn(state = st, modifier = Modifier.fillMaxSize()) {
            item { BackArrow(onBack = { screen = "about" }) }
            item {
                Text("已上锁的应用", fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            if (snapshot.isEmpty()) {
                item {
                    Text("暂无已上锁的应用", fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
            } else {
                snapshot.forEach { pkg ->
                    item {
                        val label = try {
                            packageManager.getApplicationLabel(
                                packageManager.getApplicationInfo(pkg, 0)
                            ).toString()
                        } catch (_: Throwable) {
                            pkg
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AppIcon(pkg, label, size = 28.dp)
                            Spacer(Modifier.size(8.dp))
                            Text(label, fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f))
                            // 右侧解锁图标：点按即解锁；条目不重排、锁图标变为已解锁状态
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF1B2833))
                                    .clickable { toggleLock(pkg) },
                                contentAlignment = Alignment.Center
                            ) {
                                LockIcon(locked = pkg in lockedApps, size = 18.dp)
                            }
                        }
                    }
                }
            }
            item {
                Chip(
                    onClick = { screen = "about" },
                    label = { Text("返回") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    /**
     * 首次打开引导：顶上标注「引导模式」，把表冠设置项搬进来供逐项调试。
     * 用 ScalingLazyColumn + SideEffect 挂 currentScrollState，表冠滚动可在此页直接测手感。
     * 完成后写入 guide_done，之后不再显示；不套 SwipeBack，避免侧滑误退出。
     */
    @Composable
    private fun GuideScreen() {
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        ScalingLazyColumn(state = st, modifier = Modifier.fillMaxSize()) {
            item {
                Text(
                    "引导模式", fontSize = 15.sp, color = Color(0xFF4DA3FF),
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Text(
                    "点按切换各项，转动表冠测试手感",
                    fontSize = 9.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 表冠振动
            item {
                Chip(
                    onClick = {
                        rotaryVibrate = !rotaryVibrate
                        prefs.edit().putBoolean("rotary_vibrate", rotaryVibrate).apply()
                    },
                    label = { Text(if (rotaryVibrate) "表冠振动：开" else "表冠振动：关") },
                    secondaryLabel = { Text("转动表圈/表冠时轻触反馈", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 振动间隔
            item {
                Chip(
                    onClick = {
                        vibInterval = vibIntervals[(vibIntervals.indexOf(vibInterval) + 1) % vibIntervals.size]
                        prefs.edit().putInt("vib_interval", vibInterval).apply()
                    },
                    enabled = rotaryVibrate,
                    label = { Text("振动间隔：${vibInterval}ms") },
                    secondaryLabel = { Text("转快时的震动频率，点按切换\n60=密集 / 120=适中 / 250=稀疏 / 500=很低", maxLines = 2) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = {
                        vibStrength = vibStrengths[(vibStrengths.indexOf(vibStrength) + 1) % vibStrengths.size]
                        prefs.edit().putInt("vib_strength", vibStrength).apply()
                    },
                    enabled = rotaryVibrate,
                    label = { Text("振动强度：${strengthLabel(vibStrength)}") },
                    secondaryLabel = { Text("点按切换：小/中/大/极大\n三星等马达偏弱可选更大档", maxLines = 2) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 旋转方向
            item {
                Chip(
                    onClick = {
                        rotaryReversed = !rotaryReversed
                        prefs.edit().putBoolean("rotary_reversed", rotaryReversed).apply()
                    },
                    label = { Text(if (rotaryReversed) "旋转方向：反转" else "旋转方向：正向") },
                    secondaryLabel = { Text("点按切换（正转下滚 / 反转上滚）", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 转动步进
            item {
                Chip(
                    onClick = {
                        rotaryStep = (rotaryStep + 1) % 4
                        prefs.edit().putInt("rotary_step", rotaryStep).apply()
                    },
                    label = { Text("转动步进：${stepLabel(rotaryStep)}") },
                    secondaryLabel = { Text("每格滚动的距离，点按循环切换", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 滚动模式
            item {
                Chip(
                    onClick = {
                        smoothScroll = !smoothScroll
                        prefs.edit().putBoolean("smooth_scroll", smoothScroll).apply()
                    },
                    label = { Text(if (smoothScroll) "滚动模式：平滑惯性" else "滚动模式：跟手") },
                    secondaryLabel = {
                        Text(
                            if (smoothScroll) "逐帧缓动，转动更丝滑\n点按切回跟手模式"
                            else "每次转动立即移动固定距离\n点按切换到平滑惯性",
                            maxLines = 2
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 开始使用：写入 guide_done，之后不再弹引导
            item {
                Chip(
                    onClick = {
                        prefs.edit().putBoolean("guide_done", true).apply()
                        screen = "home"
                    },
                    label = { Text("开始使用") },
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 稍后再看：不写 guide_done，下次打开仍会弹引导
            item {
                Chip(
                    onClick = { screen = "home" },
                    label = { Text("稍后再看") },
                    secondaryLabel = { Text("下次打开还会再问一次", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    @Composable
    private fun AboutScreen() {
        var showQqGroupQr by remember { mutableStateOf(false) }
        // 弹出群二维码时把本窗口亮度拉满方便扫码，收起/离开页面时恢复（不改系统全局亮度、无需权限）
        DisposableEffect(showQqGroupQr) {
            val lp = window.attributes
            lp.screenBrightness = if (showQqGroupQr)
                android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            else
                android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
            onDispose {
                val p = window.attributes
                p.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = p
            }
        }
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        ScalingLazyColumn(state = st, modifier = Modifier.fillMaxSize()) {
            item { BackArrow(onBack = { screen = "home" }) }
            item {
                Text("关于", fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            item {
                Text("手表进程管家", fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            // ---- 表冠 / 表圈设置 ----
            item {
                Text("表冠 / 表圈", fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            // 重置引导：表冠设置区最上面一项，模仿「使用引导(第一次用？看一遍就会)」样式
            // 点按清空 guide_done 并立即进入引导页，下次未完成前仍会弹出
            item {
                Chip(
                    onClick = {
                        prefs.edit().putBoolean("guide_done", false).apply()
                        screen = "guide"
                    },
                    label = {
                        Text(
                            buildAnnotatedString {
                                withStyle(SpanStyle(color = Color(0xFF4DA3FF))) { append("重置引导") }
                                withStyle(SpanStyle(color = Color(0xFFAAAAAA), fontSize = 10.sp)) { append("(重看一遍)") }
                            },
                            maxLines = 1, softWrap = false
                        )
                    },
                    secondaryLabel = { Text("点按重新观看新手引导", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 查看已上锁的应用：表冠设置区（重置引导下方）
            item {
                Chip(
                    onClick = { screen = "locked" },
                    label = { Text("查看已上锁的应用") },
                    secondaryLabel = { Text("查看并解锁已保护的应用", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = {
                        rotaryVibrate = !rotaryVibrate
                        prefs.edit().putBoolean("rotary_vibrate", rotaryVibrate).apply()
                    },
                    label = { Text(if (rotaryVibrate) "表冠振动：开" else "表冠振动：关") },
                    secondaryLabel = { Text("转动表圈/表冠时轻触反馈", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = {
                        vibInterval = vibIntervals[(vibIntervals.indexOf(vibInterval) + 1) % vibIntervals.size]
                        prefs.edit().putInt("vib_interval", vibInterval).apply()
                    },
                    enabled = rotaryVibrate,
                    label = { Text("振动间隔：${vibInterval}ms") },
                    secondaryLabel = { Text("转快时的震动频率，点按切换\n60=密集 / 120=适中 / 250=稀疏 / 500=很低", maxLines = 2) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = {
                        vibStrength = vibStrengths[(vibStrengths.indexOf(vibStrength) + 1) % vibStrengths.size]
                        prefs.edit().putInt("vib_strength", vibStrength).apply()
                    },
                    enabled = rotaryVibrate,
                    label = { Text("振动强度：${strengthLabel(vibStrength)}") },
                    secondaryLabel = { Text("点按切换：小/中/大/极大\n三星等马达偏弱可选更大档", maxLines = 2) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = {
                        rotaryReversed = !rotaryReversed
                        prefs.edit().putBoolean("rotary_reversed", rotaryReversed).apply()
                    },
                    label = { Text(if (rotaryReversed) "旋转方向：反转" else "旋转方向：正向") },
                    secondaryLabel = { Text("点按切换（正转下滚 / 反转上滚）", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = {
                        rotaryStep = (rotaryStep + 1) % 4
                        prefs.edit().putInt("rotary_step", rotaryStep).apply()
                    },
                    label = { Text("转动步进：${stepLabel(rotaryStep)}") },
                    secondaryLabel = { Text("每格滚动的距离，点按循环切换", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 滚动模式：表冠设置最后一项，紧挨下面的平滑滚动介绍
            item {
                Chip(
                    onClick = {
                        smoothScroll = !smoothScroll
                        prefs.edit().putBoolean("smooth_scroll", smoothScroll).apply()
                    },
                    label = { Text(if (smoothScroll) "滚动模式：平滑惯性" else "滚动模式：跟手") },
                    secondaryLabel = {
                        Text(
                            if (smoothScroll) "逐帧缓动，转动更丝滑\n点按切回跟手模式"
                            else "每次转动立即移动固定距离\n点按切换到平滑惯性",
                            maxLines = 2
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Text(
                    "\"平滑惯性\"为逐帧缓动滚动，更丝滑；\n若觉得拖尾过长可切回\"跟手\"模式。",
                    fontSize = 9.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // ---- 显示系统服务开关（默认关）：无图标的原生服务进程 ----
            item {
                Chip(
                    onClick = {
                        showSysServices = !showSysServices
                        prefs.edit().putBoolean("show_sys_services", showSysServices).apply()
                        // 开关变了，两处列表都按新设置重新加载
                        battery = null
                        if (processes.isNotEmpty() && !loading) loadProcesses(goList = false)
                        toast(if (showSysServices) "已显示系统服务进程" else "已隐藏系统服务进程")
                    },
                    label = {
                        // "(默认隐藏)" 用小字号 + 半角括号，主标题保持原样；整行强制不换行
                        Text(
                            buildAnnotatedString {
                                append(if (showSysServices) "系统服务：显示" else "系统服务：隐藏")
                                if (!showSysServices) {
                                    withStyle(SpanStyle(fontSize = 10.sp)) { append("(默认隐藏)") }
                                }
                            },
                            maxLines = 1, softWrap = false
                        )
                    },
                    secondaryLabel = {
                        Text("显示后仅在全部/仅系统可见", maxLines = 1)
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Text(
                    "只有名字、没有图标的是系统原生服务（如音频、显示、传感器等硬件抽象层），\n是手表运行必需的框架，不建议结束；仅在\"全部/仅系统\"范围内可显示。",
                    fontSize = 9.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // ---- 反馈框：更新行在最上面，下面依次为反馈邮箱、QQ 反馈群 ----
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF1B2833))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    // 更新行：小开关（默认开）→ 检查更新 → 版本号 + build
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        MiniSwitch(checked = autoCheckUpdate) {
                            autoCheckUpdate = !autoCheckUpdate
                            prefs.edit().putBoolean("auto_check_update", autoCheckUpdate).apply()
                            toast(if (autoCheckUpdate) "已开启自动检查更新" else "已关闭自动检查更新")
                        }
                        Spacer(Modifier.size(6.dp))
                        Text(
                            "检查更新", fontSize = 12.sp, color = Color(0xFF4DA3FF),
                            modifier = Modifier.clickable { checkUpdate(true) }
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            "v${BuildConfig.VERSION_NAME}（Build $buildSeq）",
                            fontSize = 9.sp, color = Color(0xFF9FB0BD),
                            maxLines = 1, softWrap = false
                        )
                    }
                    Spacer(Modifier.size(3.dp))
                    Text(
                        "反馈邮箱  xmm@chxmm.qzz.io", fontSize = 11.sp,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
                            .clickable { openFeedbackMail() }
                    )
                    Text(
                        "QQ 反馈群  253638004", fontSize = 11.sp,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
                            .clickable { showQqGroupQr = true }
                    )
                    Text(
                        "（点击查看二维码）", fontSize = 9.sp, color = Color(0xFF9FB0BD),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
                            .clickable { showQqGroupQr = true }
                    )
                }
            }
            // ---- 开发者信息（左：文字；右：QQ 头像） ----
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Start
                ) {
                    Column(horizontalAlignment = Alignment.Start) {
                        Text("开发者", fontSize = 10.sp, textAlign = TextAlign.Start)
                        Text("@小喵咪", fontSize = 12.sp, textAlign = TextAlign.Start)
                    }
                    Spacer(Modifier.size(8.dp))
                    Image(
                        painter = painterResource(R.drawable.qq_avatar),
                        contentDescription = "开发者 QQ 头像",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text("& AI", fontSize = 11.sp, textAlign = TextAlign.Start)
                }
            }
            // ---- 赞赏入口 ----
            item {
                Chip(
                    onClick = { screen = "reward" },
                    label = { Text("❤ 赞赏作者") },
                    secondaryLabel = { Text("觉得好用？请作者喝杯咖啡", maxLines = 1) },
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = { screen = "home" },
                    label = { Text("返回") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        // 点按「QQ 反馈群」后全屏放大群二维码，再点任意处收起
        if (showQqGroupQr) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.White)
                    .clickable { showQqGroupQr = false },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(R.drawable.qq_group_qr),
                    contentDescription = "QQ 反馈群二维码，点击收起",
                    contentScale = ContentScale.Fit,
                    // 圆屏内切正方形约为直径的 0.707 倍：缩到 0.7 才能让三个定位角标完整可见
                    modifier = Modifier.fillMaxSize(0.7f)
                )
            }
        }
    }

    /** 赞赏页：展示微信 / 支付宝赞赏码，点击可放大 */
    @Composable
    private fun RewardScreen() {
        var zoomPkg by remember { mutableStateOf<String?>(null) } // null | wechat | alipay
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        ScalingLazyColumn(state = st, modifier = Modifier.fillMaxSize()) {
            item { BackArrow(onBack = { screen = "about" }) }
            item {
                Text(
                    "赞赏码",
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Text(
                    "做这个软件花费了作者很多心血，跟 AI 也大战过很多回，手表都差点被老师收了。如果你觉得这个软件好用的话，感谢你赞助我；如果你有什么要求或者需求，也可以跟我一并提出来。",
                    fontSize = 9.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
            item {
                Text(
                    "点击码即可放大",
                    fontSize = 9.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("微信赞赏码", fontSize = 10.sp)
                    Image(
                        painter = painterResource(R.drawable.reward_wechat),
                        contentDescription = "微信赞赏码，点击放大",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(112.dp)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                            .clickable { zoomPkg = "wechat" }
                    )
                }
            }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("支付宝收款码", fontSize = 10.sp)
                    Image(
                        painter = painterResource(R.drawable.reward_alipay),
                        contentDescription = "支付宝收款码，点击放大",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(112.dp)
                            .clickable { zoomPkg = "alipay" }
                    )
                }
            }
            item {
                Chip(
                    onClick = { screen = "about" },
                    label = { Text("返回") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        // 点击码后全屏放大，再点任意处收起
        if (zoomPkg != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.Black)
                    .clickable { zoomPkg = null },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(
                        if (zoomPkg == "wechat") R.drawable.reward_wechat else R.drawable.reward_alipay
                    ),
                    contentDescription = "赞赏码大图，点击收起",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    /** 打开系统邮件应用，收件人已填好；手表上没有邮件应用时给出提示 */
    private fun openFeedbackMail() {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:xmm@chxmm.qzz.io")
            putExtra(Intent.EXTRA_EMAIL, arrayOf("xmm@chxmm.qzz.io"))
            putExtra(Intent.EXTRA_SUBJECT, "手表进程管家反馈 (v${BuildConfig.VERSION_NAME})")
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast("手表上未找到邮件应用\n也可在手机邮件中发送至 xmm@chxmm.qzz.io")
        }
    }

    @Composable
    private fun BatteryScreen() {
        val b = battery
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        ScalingLazyColumn(state = st, modifier = Modifier.fillMaxSize()) {
            item { BackArrow(onBack = { screen = "home" }) }
            item {
                Text(
                    if (battery?.source == ProcessManager.BATTERY_SOURCE_CPU)
                        "耗电估算（基于 CPU 时间）"
                    else "耗电统计（系统计量）",
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (loadingBattery) {
                item {
                    CircularProgressIndicator(modifier = Modifier.fillMaxWidth().padding(8.dp))
                }
            }
            // 区分应用开关（放在页面上方，紧随标题）
            item {
                Chip(
                    onClick = {
                        batteryPerApp = !batteryPerApp
                        prefs.edit().putBoolean("battery_per_app", batteryPerApp).apply()
                    },
                    label = { Text(if (batteryPerApp) "区分应用：开" else "区分应用：关") },
                    secondaryLabel = {
                        Text(
                            if (batteryPerApp) "逐应用显示耗电排行" else "只显示总体耗电合计",
                            maxLines = 1
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            b?.let {
                item {
                    Text(
                        if (it.level >= 0) "当前电量 ${it.level}%" else "当前电量未知",
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    Text(
                        "开机已运行 ${formatUptime(it.uptimeSeconds)}",
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (it.drains.isEmpty()) {
                    item {
                        Text(
                            if (it.source == ProcessManager.BATTERY_SOURCE_CPU)
                                "首次打开正在记录基准\n正常使用一段时间后再回来查看\n（按各应用 CPU 时间换算，为估算值）"
                            else
                                "暂无分应用耗电数据\n系统尚未生成统计，可点下方\"重置起点\"\n后正常使用一段时间再回来看",
                            fontSize = 10.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else if (!batteryPerApp) {
                    item {
                        Text(
                            (if (it.source == ProcessManager.BATTERY_SOURCE_CPU) "合计估算耗电" else "合计耗电") +
                                String.format(java.util.Locale.US, "%.1f mAh", it.drains.sumOf { d -> d.mah }),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else {
                    if (it.source == ProcessManager.BATTERY_SOURCE_CPU) {
                        item {
                            Text(
                                "该手表不支持系统分应用计量\n以下为按 CPU 时间换算的估算值",
                                fontSize = 9.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    items(it.drains.size) { i ->
                        val d = it.drains[i]
                        Chip(
                            onClick = { openAppDetail(d.packageName, d.label, "battery") },
                            icon = { AppIcon(d.packageName, d.label) },
                            label = { Text(d.label, maxLines = 1) },
                            secondaryLabel = {
                                Text(
                                    String.format(java.util.Locale.US, "%.1f mAh", d.mah),
                                    maxLines = 1
                                )
                            },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            item {
                Chip(
                    onClick = { screen = "breset" },
                    label = { Text("重置统计起点") },
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = { screen = "home" },
                    label = { Text("返回") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    @Composable
    private fun BatteryResetScreen() {
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        ScalingLazyColumn(state = st, modifier = Modifier.fillMaxSize()) {
            item { BackArrow(onBack = { screen = "battery" }) }
            item {
                Text(
                    "重置耗电统计起点？",
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Text(
                    "重置后，耗电数据将从现在开始重新计量",
                    fontSize = 10.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = { runBatteryReset() },
                    label = { Text("重置") },
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = { screen = "battery" },
                    label = { Text("取消") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    @Composable
    private fun ConfirmScreen() {
        val p = selected ?: return
        val st = rememberScalingLazyListState()
        SideEffect { currentScrollState = st }
        ScalingLazyColumn(state = st, modifier = Modifier.fillMaxSize()) {
            // 返回箭头上移，给顶部留出空间；返回来源页（列表或耗电）
            item { BackArrow({ screen = detailFrom }, raise = 10.dp) }
            item {
                // 用 Box 叠层：图标绝对居中并可放大，锁独立固定在最右，互不牵连
                Box(Modifier.fillMaxWidth().height(56.dp)) {
                    Box(Modifier.align(Alignment.Center)) {
                        AppIcon(p.packageName, p.label, size = 42.dp)
                    }
                    // 锁图标：点按锁定/解锁，锁定后一键清理不碰这个应用
                    // 同一把锁的两种状态：锁定=实心，未锁=空心描边
                    Button(
                        onClick = { toggleLock(p.packageName) },
                        modifier = Modifier.align(Alignment.CenterEnd).size(34.dp),
                        colors = ButtonDefaults.iconButtonColors()
                    ) {
                        LockIcon(locked = p.packageName in lockedApps, size = 18.dp)
                    }
                }
            }
            item {
                Text(
                    if (p.packageName in lockedApps) "已锁定 · 一键清理会跳过" else "未锁定 · 点锁图标可保护此应用",
                    fontSize = 9.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Text(
                    p.label,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Text(
                    p.packageName,
                    fontSize = 9.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // 运行明细：内存 / CPU / 前后台时间 / 本次运行
            item {
                Text(
                    "运行明细",
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (loadingDetail) {
                item {
                    CircularProgressIndicator(modifier = Modifier.fillMaxWidth().padding(8.dp))
                }
            } else if (appDetail == null) {
                item {
                    Text(
                        "明细读取失败\n请确认 Shizuku/Whizuku 已授权",
                        fontSize = 9.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                appDetail?.let { d ->
                    item {
                        Chip(
                            onClick = {},
                            label = { Text("内存 ${String.format(java.util.Locale.US, "%.1f", d.memoryKb / 1024.0)} MB") },
                            secondaryLabel = { Text("当前实际占用（RSS）", maxLines = 1) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item {
                        Chip(
                            onClick = {},
                            label = { Text("CPU ${detailDuration(d.cpuSeconds)}") },
                            secondaryLabel = { Text("累计占用处理器时间", maxLines = 1) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item {
                        Chip(
                            onClick = {},
                            label = { Text("前台 ${detailDuration(d.foregroundSeconds)}") },
                            secondaryLabel = { Text("系统统计的前台时长", maxLines = 1) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item {
                        Chip(
                            onClick = {},
                            label = { Text("后台 ${detailDuration(d.backgroundSeconds)}") },
                            secondaryLabel = { Text("后台时长（本次运行估）", maxLines = 1) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item {
                        Chip(
                            onClick = {},
                            label = { Text("本次运行 ${detailDuration(d.aliveSeconds)}") },
                            secondaryLabel = { Text("当前进程存活时长", maxLines = 1) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            item {
                Chip(
                    onClick = { runAction(p.packageName, { "am kill $it" }, "已结束后台进程") },
                    label = { Text("结束后台进程") },
                    secondaryLabel = { Text("安全：不影响前台", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = { runAction(p.packageName, { "am force-stop $it" }, "已强制停止") },
                    label = { Text("强制停止") },
                    secondaryLabel = { Text("彻底：含前台与通知", maxLines = 1) },
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Chip(
                    onClick = { screen = detailFrom },
                    label = { Text("返回") },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
