package com.watch.procmanager

import android.content.Context
import android.content.pm.PackageManager
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/**
 * 进程管理逻辑（解析部分）。
 *
 * 命令执行通过 [exec]（由 Shizuku UserService 以 shell/root 身份运行）传入，
 * shell 用户天然拥有 FORCE_STOP_PACKAGES / KILL_BACKGROUND_PROCESSES 等系统权限：
 *   - am kill <pkg>        结束指定应用的"后台缓存"进程（安全，不影响前台）
 *   - am force-stop <pkg>  强制停止整个应用（彻底，前台也会被杀）
 *   - am kill-all          结束所有后台缓存进程（一键清理）
 *   - ps -A                列出所有进程
 *   - pm list packages -3  列出所有第三方应用
 */
data class RunningProcess(
    val packageName: String,
    val label: String,
    val pids: List<Int>,
    val rssKb: Long,
)

data class MemoryInfo(
    val totalKb: Long,
    val availableKb: Long,
) {
    val usedPercent: Int
        get() = if (totalKb <= 0) 0 else (((totalKb - availableKb) * 100) / totalKb).toInt()
}

object ProcessManager {

    /** 进程范围 */
    const val SCOPE_THIRD = 0   // 仅第三方应用
    const val SCOPE_ALL = 1     // 全部应用
    const val SCOPE_SYSTEM = 2  // 仅系统应用

    /**
     * 是否为"无图标的系统服务进程"：包名查不到已安装应用信息（PackageManager 抛异常），
     * 说明它不是普通 APK，而是系统原生服务/HAL 守护进程（如
     * vendor.qti.hardware.*、android.hardware.audio.*）。这类进程只有进程名、没有图标，
     * 是手表运行所必需的系统框架，不建议结束。
     */
    fun isIconlessSystemService(pm: PackageManager, name: String): Boolean {
        val pkg = name.substringBefore(':')
        return try {
            pm.getApplicationInfo(pkg, 0)
            false
        } catch (e: Exception) {
            // 查不到应用信息 = 不是已安装 APK = 原生系统服务
            true
        }
    }

    // ---- 反射访问 Shizuku API 底层（requireService 为 protected、
    //      ShizukuRemoteProcess 构造器为包私有，均无法直接调用）----
    private val requireServiceMethod by lazy {
        Shizuku::class.java.getDeclaredMethod("requireService").apply { isAccessible = true }
    }
    private val remoteProcessCtor by lazy {
        Class.forName("rikka.shizuku.ShizukuRemoteProcess")
            .getDeclaredConstructor(Class.forName("moe.shizuku.server.IRemoteProcess"))
            .apply { isAccessible = true }
    }

    /**
     * 以 shell/root 身份执行一条命令并返回输出。
     * 等价于旧版 Shizuku.newProcess()（官方 Shizuku、Whizuku 及各分支均支持此底层通道）。
     */
    fun runShell(command: String): String {
        val service = requireServiceMethod.invoke(null) as IShizukuService
        val process = remoteProcessCtor.newInstance(
            service.newProcess(arrayOf("sh", "-c", command), null, null)
        ) as java.lang.Process
        val out = StringBuilder()
        val err = StringBuilder()
        // stdout / stderr 分别用线程读，避免缓冲区满导致死锁
        val tOut = Thread {
            try {
                val reader = process.inputStream.bufferedReader()
                var line: String? = reader.readLine()
                while (line != null) {
                    out.appendLine(line)
                    line = reader.readLine()
                }
            } catch (e: Exception) {
                // 进程结束
            }
        }
        val tErr = Thread {
            try {
                val reader = process.errorStream.bufferedReader()
                var line: String? = reader.readLine()
                while (line != null) {
                    err.appendLine(line)
                    line = reader.readLine()
                }
            } catch (e: Exception) {
                // 进程结束
            }
        }
        tOut.start()
        tErr.start()
        tOut.join(15_000)
        tErr.join(15_000)
        // 兜底：读取线程若仍存活，说明命令可能挂起，强制销毁避免无限阻塞。
        // 不能用 process.waitFor(timeout, unit)：Shizuku 的 RemoteProcess 在进程
        // 未退出时，其内部 exitValue() 抛 IllegalArgumentException: process hasn't
        // exited（标准 waitFor 只捕获 IllegalThreadStateException），会直接冒出来
        // 导致「查看进程」报读取失败。改用读取线程状态判断即可。
        if (tOut.isAlive || tErr.isAlive) {
            process.destroyForcibly()
        }
        // 无超时 waitFor 走阻塞等待，不触发上述异常；捕获异常兜底各 Shizuku 分支差异
        try {
            process.waitFor()
        } catch (e: Exception) {
            // 忽略：销毁竞态或定制 Shizuku 实现差异
        }
        return if (err.isBlank()) out.toString().trim()
        else (out.toString() + "\n[stderr]\n" + err.toString()).trim()
    }

    /** 判断命令输出是否成功 */
    fun isOk(output: String): Boolean {
        val bad = listOf("Exception", "Error", "Failure", "not permitted", "denied")
        return bad.none { output.contains(it, ignoreCase = true) }
    }

    /**
     * 一键清理：只清理第三方应用的后台缓存进程，绝不碰系统应用。
     * @param exclude 被用户锁定的包名，跳过不清理
     * 用一条 shell 命令完成（pm list packages -3 取第三方包 → 逐个 am kill），
     * 避免多次 binder 往返；包名只含字母数字点下划线，直接拼接安全。
     */
    fun killThirdParty(exclude: Set<String> = emptySet()): String {
        val filter = if (exclude.isEmpty()) {
            "am kill \"\$p\""
        } else {
            // case 匹配锁定的包，命中则跳过
            val skip = exclude.joinToString("|") { it.replace("|", "\\|") }
            "case \"\$p\" in $skip) ;; *) am kill \"\$p\" ;; esac"
        }
        return runShell(
            "pm list packages -3 | sed 's/^package://' | while read p; do $filter; done"
        )
    }

    /** 仅读取内存概况（单条轻量命令，打开应用时自动刷新用） */
    fun readMemoryInfo(): MemoryInfo? = parseMemInfo(runShell("cat /proc/meminfo"))

    /** 一次采集的完整快照 */
    data class Snapshot(val mem: MemoryInfo?, val processes: List<RunningProcess>)

    /**
     * 一次 shell 调用同时取回内存概况、第三方包列表、进程列表。
     * 关键性能优化：以前每次各发一条命令（3 次 binder 往返，Whizuku 上每次 1~2 秒），
     * 合并成一条后总耗时约等于单次。
     * @param scope 进程范围：SCOPE_THIRD / SCOPE_ALL / SCOPE_SYSTEM
     * @param showSysServices 是否显示"无图标的系统服务进程"，默认 false（隐藏）
     */
    fun collectSnapshot(
        context: Context,
        scope: Int = SCOPE_THIRD,
        showSysServices: Boolean = false
    ): Snapshot {
        val combined = runShell(
            "cat /proc/meminfo; echo __M__; pm list packages -3; echo __P__; ps -A -o PID,RSS,NAME"
        )
        val memPart = combined.substringBefore("__M__")
        val pkgPart = combined.substringAfter("__M__").substringBefore("__P__")
        // trim 去掉分隔符后的空行，否则表头检测会失败（v1.3.3 修复 0MB bug）
        val psPart = combined.substringAfter("__P__", "").trim()

        val mem = parseMemInfo(memPart)

        val thirdParty = pkgPart.lines()
            .mapNotNull { line ->
                if (line.startsWith("package:")) line.removePrefix("package:").trim().takeIf { it.isNotEmpty() } else null
            }
            .toSet()

        // 解析 ps 输出：优先 -o 格式，失败回退默认格式（多一次命令，仅兜底用）
        val rows = parsePs(psPart)
        val parsed = if (rows.isNotEmpty()) rows else parsePsDefault(runShell("ps -A"))

        // 性能优化：只对实际在跑的几个包查询应用名
        // （以前是 getInstalledPackages 全量拉取，手表上要 1~2 秒）
        val pm = context.packageManager

        // 汇总：进程名 -> 包名（子进程形如 pkg:subproc）
        val agg = linkedMapOf<String, Pair<MutableList<Int>, Long>>()
        for ((pid, rss, name) in parsed) {
            val pkg = name.substringBefore(':')
            if (pkg == context.packageName) continue // 排除自己
            val isThird = name in thirdParty || pkg in thirdParty
            // 无图标的系统服务进程（vendor.qti.hardware.* / android.hardware.audio.* 等）：
            // 默认隐藏；仅当开关打开且范围为"全部/仅系统"时显示；"第三方应用"范围下永远不显示。
            if (!isThird && isIconlessSystemService(pm, name)) {
                if (!showSysServices || scope == SCOPE_THIRD) continue
            }
            when (scope) {
                SCOPE_THIRD -> if (!isThird) continue
                SCOPE_SYSTEM -> if (isThird) continue
            }
            val entry: Pair<MutableList<Int>, Long> =
                agg.getOrPut(pkg) { mutableListOf<Int>() to 0L }
            entry.first.add(pid)
            agg[pkg] = entry.first to (entry.second + rss)
        }

        val processes = agg.entries
            .sortedByDescending { it.value.second }
            .map { (pkg, v) ->
                val label = try {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                } catch (e: Exception) {
                    pkg
                }
                RunningProcess(
                    packageName = pkg,
                    label = label,
                    pids = v.first,
                    rssKb = v.second,
                )
            }

        return Snapshot(mem, processes)
    }

    /** 解析 meminfo 片段 */
    private fun parseMemInfo(text: String): MemoryInfo? {
        var total = 0L
        var avail = 0L
        for (line in text.lines()) {
            val v = line.substringAfter(":", "").trim()
                .substringBefore(" kB").replace(" ", "").toLongOrNull() ?: continue
            when {
                line.startsWith("MemTotal") -> total = v
                line.startsWith("MemAvailable") -> avail = v
            }
        }
        return if (total > 0) MemoryInfo(total, avail) else null
    }

    /**
     * 解析 ps 输出（表头驱动，通用格式）：
     * 不管是 "ps -A -o PID,RSS,NAME" 还是默认 "ps -A"（USER PID PPID VSZ RSS ... NAME），
     * 都按表头里 PID / RSS / NAME 的实际列位置取值，避免读错列。
     */
    private fun parsePs(output: String): List<Triple<Int, Long, String>> {
        val lines = output.trim().lines()
        if (lines.size < 2) return emptyList()
        val header = lines.first().trim().split(Regex("\\s+")).map { it.uppercase() }
        val pidIdx = header.indexOfFirst { it == "PID" }
        val rssIdx = header.indexOfFirst { it == "RSS" }
        val nameIdx = header.indexOfFirst { it == "NAME" || it == "CMD" || it == "COMMAND" || it == "ARGS" }
        if (pidIdx < 0 || nameIdx < 0 || nameIdx == pidIdx) return emptyList()
        return lines.drop(1).mapNotNull { line ->
            val cols = line.trim().split(Regex("\\s+"))
            if (cols.size <= maxOf(pidIdx, nameIdx)) return@mapNotNull null
            val pid = cols[pidIdx].toIntOrNull() ?: return@mapNotNull null
            val rss = if (rssIdx >= 0 && rssIdx < cols.size) {
                cols[rssIdx].replace(",", "").toLongOrNull() ?: 0L
            } else 0L
            Triple(pid, rss, cols[nameIdx])
        }
    }

    /** 解析默认 "ps -A" 输出（同样走表头驱动解析） */
    private fun parsePsDefault(output: String): List<Triple<Int, Long, String>> = parsePs(output)

    // ---------------- 耗电统计 / 运行时间 ----------------

    /** 数据来源：系统 batterystats 计量 / CPU 时间估算（大多数手表不支持前者，自动回退后者） */
    const val BATTERY_SOURCE_STATS = "stats"
    const val BATTERY_SOURCE_CPU = "cpu"

    /** 单个应用的耗电（自统计起点，单位 mAh） */
    data class BatteryDrain(val packageName: String, val label: String, val mah: Double)

    data class BatteryStatsInfo(
        val level: Int,          // 当前电量 0-100，-1 表示未知
        val uptimeSeconds: Long, // 开机至今运行秒数
        val drains: List<BatteryDrain>,
        val source: String = BATTERY_SOURCE_STATS,
    )

    /** CPU 估算系数：手表 SoC 满载约 0.8W、电池电压约 3.85V → 每 CPU 秒 ≈ 0.0577 mAh */
    private const val CPU_MAH_PER_SECOND = 0.8 / 3.85 / 3600 * 1000

    /**
     * 单个应用的运行明细（详情页展示）。
     * 时间单位均为秒；-1 表示该手表不提供对应统计。
     */
    data class AppDetail(
        val memoryKb: Long,          // 当前占用内存（各进程 RSS 之和）
        val cpuSeconds: Long,        // 累计占用 CPU 时间（进程 TIME 之和）
        val foregroundSeconds: Long, // 系统统计的前台累计时间（-1=未知）
        val backgroundSeconds: Long, // 系统统计的后台累计时间（-1=未知）
        val aliveSeconds: Long,      // 当前进程本次存活时长
    )

    /**
     * 一次 shell 调用采集单个应用的运行明细：内存、CPU 时间、前台/后台时间、进程存活时长。
     * 应用若已不在运行（如耗电历史里的应用），内存/CPU/存活为 0，前后台时间仍可能取到系统统计。
     */
    fun collectAppDetail(pkg: String): AppDetail {
        val cmd = "echo __P__; pidof $pkg; echo __M__; " +
            "for p in \$(pidof $pkg); do cat /proc/\$p/statm; done; echo __S__; " +
            "for p in \$(pidof $pkg); do sed 's/.*) //' /proc/\$p/stat | awk '{print \$20}'; done; " +
            "echo __C__; ps -A -o PID,TIME,NAME; echo __U__; cat /proc/uptime; " +
            "echo __F__; dumpsys usagestats $pkg"
        val out = runShell(cmd)

        fun part(a: String, b: String) =
            if (out.contains(a)) out.substringAfter(a).substringBefore(b, "") else ""

        // 内存：statm 每行第二列是驻留页数，×4 = KB（页 4KB）
        val memoryKb = part("__M__", "__S__").lines().mapNotNull { line ->
            line.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull()
        }.sum() * 4

        // 进程存活时长：uptime - 最早进程的 starttime(clock ticks, 通常 100Hz)
        val uptime = part("__U__", "__F__").trim().split(Regex("\\s+"))
            .firstOrNull()?.toDoubleOrNull() ?: 0.0
        val startTicks = part("__S__", "__C__").lines().mapNotNull { it.trim().toLongOrNull() }
        val aliveSeconds = if (startTicks.isNotEmpty()) {
            val earliest = startTicks.minOrNull()!! / 100.0
            maxOf(0L, (uptime - earliest).toLong())
        } else 0L

        // CPU 时间：ps 表头驱动解析 TIME 列，按包名聚合
        val cpuSeconds = parsePsWithTime(part("__C__", "__U__"))
            .filter { it.third.substringBefore(':') == pkg }
            .sumOf { it.second }

        // 前台/后台时间：解析 usagestats 的 "Total time in foreground"
        val fg = parseForegroundTime(part("__F__", ""))
        val bg = if (fg >= 0 && aliveSeconds > fg) aliveSeconds - fg else -1L

        return AppDetail(memoryKb, cpuSeconds, fg, bg, aliveSeconds)
    }

    /** 解析 ps 输出，返回 (pid, CPU秒, name) 三元组 */
    private fun parsePsWithTime(output: String): List<Triple<Int, Long, String>> {
        val lines = output.trim().lines()
        if (lines.size < 2) return emptyList()
        val header = lines.first().trim().split(Regex("\\s+")).map { it.uppercase() }
        val pidIdx = header.indexOfFirst { it == "PID" }
        val timeIdx = header.indexOfFirst { it == "TIME" }
        val nameIdx = header.indexOfFirst { it == "NAME" || it == "CMD" || it == "COMMAND" || it == "ARGS" }
        if (pidIdx < 0 || timeIdx < 0 || nameIdx < 0) return emptyList()
        return lines.drop(1).mapNotNull { line ->
            val cols = line.trim().split(Regex("\\s+"))
            if (cols.size <= maxOf(pidIdx, timeIdx, nameIdx)) return@mapNotNull null
            val pid = cols[pidIdx].toIntOrNull() ?: return@mapNotNull null
            Triple(pid, parseCpuTime(cols[timeIdx]), cols[nameIdx])
        }
    }

    /** 从 dumpsys usagestats 里解析该应用的前台累计秒数，拿不到返回 -1 */
    private fun parseForegroundTime(text: String): Long {
        val m = Regex("Total time in foreground:\\s*([^\\n\\r]+)", RegexOption.IGNORE_CASE)
            .find(text) ?: return -1L
        return parseDuration(m.groupValues[1]) ?: -1L
    }

    /** 解析 "1h23m45s" / "45s" / "2m" / "1234ms" 等时长字符串为秒 */
    private fun parseDuration(s: String): Long? {
        Regex("(\\d+)\\s*ms", RegexOption.IGNORE_CASE).find(s)?.let {
            return it.groupValues[1].toLongOrNull()?.div(1000)
        }
        var sec = 0L
        var found = false
        Regex("(\\d+)\\s*h", RegexOption.IGNORE_CASE).find(s)?.let {
            it.groupValues[1].toLongOrNull()?.let { v -> sec += v * 3600; found = true }
        }
        Regex("(\\d+)\\s*m(?!s)", RegexOption.IGNORE_CASE).find(s)?.let {
            it.groupValues[1].toLongOrNull()?.let { v -> sec += v * 60; found = true }
        }
        Regex("(\\d+)\\s*s", RegexOption.IGNORE_CASE).find(s)?.let {
            it.groupValues[1].toLongOrNull()?.let { v -> sec += v; found = true }
        }
        return if (found) sec else null
    }

    /**
     * 采集耗电统计。优先系统 dumpsys batterystats 的 "Estimated power use (mAh)"；
     * 若该手表没有输出分应用数据（很多 Wear OS 表拿不到），自动回退为
     * 基于 /proc 各进程 CPU 时间增量的估算模式（所有手表都可用）。
     * @param scope 展示范围（与首页进程范围联动）：SCOPE_THIRD / SCOPE_ALL / SCOPE_SYSTEM
     * @param showSysServices 是否显示无图标系统服务进程，默认 false（隐藏）
     */
    fun collectBattery(
        context: Context,
        scope: Int = SCOPE_THIRD,
        showSysServices: Boolean = false
    ): BatteryStatsInfo {
        val combined = runShell(
            "dumpsys battery; echo __B__; cat /proc/uptime; echo __U__; dumpsys batterystats"
        )
        val batteryPart = combined.substringBefore("__B__")
        val uptimePart = combined.substringAfter("__B__").substringBefore("__U__")
        val statsPart = combined.substringAfter("__U__", "")

        val level = Regex("level:\\s*(\\d+)").find(batteryPart)
            ?.groupValues?.get(1)?.toIntOrNull() ?: -1
        val uptime = uptimePart.trim().split(Regex("\\s+")).firstOrNull()
            ?.toDoubleOrNull()?.toLong() ?: 0L

        val pm = context.packageManager
        val drains = parsePowerUse(statsPart).mapNotNull { (uid, mah) ->
            val pkg = pm.getPackagesForUid(uid)?.firstOrNull() ?: return@mapNotNull null
            if (!inScope(pm, pkg, scope, showSysServices)) return@mapNotNull null
            val label = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (e: Exception) {
                pkg
            }
            BatteryDrain(pkg, label, mah)
        }.sortedByDescending { it.mah }.take(20)

        return if (drains.isNotEmpty()) {
            BatteryStatsInfo(level, uptime, drains, BATTERY_SOURCE_STATS)
        } else {
            collectBatteryByCpu(context, level, uptime, scope, showSysServices)
        }
    }

    /**
     * 应用是否属于指定展示范围（第三方 / 全部 / 系统）。
     * 关键的 bug 修复点：查不到 ApplicationInfo 的原生系统服务不能再被当成"第三方"，
     * 否则切到"第三方应用"范围时它们仍会全部显示（v2.8.0 遗留问题）。
     */
    private fun inScope(
        pm: PackageManager,
        pkg: String,
        scope: Int,
        showSysServices: Boolean
    ): Boolean {
        // 无图标系统服务：默认隐藏；仅开关打开且为"全部/仅系统"时显示，第三方范围永不显示
        if (isIconlessSystemService(pm, pkg)) {
            return showSysServices && scope != SCOPE_THIRD
        }
        if (scope == SCOPE_ALL) return true
        val isThird = try {
            (pm.getApplicationInfo(pkg, 0).flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0
        } catch (e: Exception) {
            false // 查不到信息的不算第三方（避免误显示为第三方应用）
        }
        return if (scope == SCOPE_THIRD) isThird else !isThird
    }

    /**
     * CPU 时间估算模式（回退方案，所有手表可用）：
     * 每次打开耗电页记录一次全部进程的 CPU 累计时间（ps -o TIME），
     * 与上次快照求差得到各应用的 CPU 消耗增量，按 [CPU_MAH_PER_SECOND] 换算 mAh
     * 并累计保存（应用重启后依然保留，重置按钮清零）。
     */
    private fun collectBatteryByCpu(
        context: Context,
        level: Int,
        uptime: Long,
        scope: Int,
        showSysServices: Boolean
    ): BatteryStatsInfo {
        val prefs = context.getSharedPreferences("cpu_stats", Context.MODE_PRIVATE)
        val out = runShell("ps -A -o PID,TIME,NAME")

        // 表头驱动解析 PID / TIME / NAME 三列
        val lines = out.trim().lines()
        val rows = mutableListOf<Triple<Int, Long, String>>() // pid, cpuSeconds, name
        if (lines.size >= 2) {
            val header = lines.first().trim().split(Regex("\\s+")).map { it.uppercase() }
            val pidIdx = header.indexOfFirst { it == "PID" }
            val timeIdx = header.indexOfFirst { it == "TIME" }
            val nameIdx = header.indexOfFirst { it == "NAME" || it == "CMD" || it == "COMMAND" || it == "ARGS" }
            if (pidIdx >= 0 && timeIdx >= 0 && nameIdx >= 0) {
                for (line in lines.drop(1)) {
                    val cols = line.trim().split(Regex("\\s+"))
                    if (cols.size <= maxOf(pidIdx, timeIdx, nameIdx)) continue
                    val pid = cols[pidIdx].toIntOrNull() ?: continue
                    val sec = parseCpuTime(cols[timeIdx])
                    rows.add(Triple(pid, sec, cols[nameIdx]))
                }
            }
        }

        val prev = loadPidSnap(prefs)
        val prevTime = prefs.getLong("t", 0L)
        val now = System.currentTimeMillis()

        // 本次增量：按 pid 求差（进程重启后 TIME 变小则跳过，防负数）
        val deltaByPkg = HashMap<String, Long>()
        for ((pid, sec, name) in rows) {
            val prevSec = prev[pid] ?: continue
            val d = sec - prevSec
            if (d <= 0) continue
            val pkg = name.substringBefore(':')
            if (pkg == context.packageName || !pkg.contains('.')) continue // 排除自己与内核线程
            deltaByPkg[pkg] = (deltaByPkg[pkg] ?: 0L) + d
        }

        // 累计到历史数据
        val acc = loadAcc(prefs)
        for ((pkg, d) in deltaByPkg) {
            acc[pkg] = (acc[pkg] ?: 0.0) + d * CPU_MAH_PER_SECOND
        }

        // 保存本次快照与累计
        prefs.edit()
            .putString("p", rows.joinToString(",") { "${it.first}=${it.second}" })
            .putLong("t", now)
            .putString("a", acc.entries.joinToString(",") { "${it.key}=${it.value}" })
            .apply()

        val drains = acc.entries
            .filter { it.value >= 0.05 }
            .filter { inScope(context.packageManager, it.key, scope, showSysServices) }
            .sortedByDescending { it.value }
            .take(20)
            .map { (pkg, mah) ->
                val label = try {
                    context.packageManager.getApplicationLabel(
                        context.packageManager.getApplicationInfo(pkg, 0)
                    ).toString()
                } catch (e: Exception) {
                    pkg
                }
                BatteryDrain(pkg, label, mah)
            }

        return BatteryStatsInfo(level, uptime, drains, BATTERY_SOURCE_CPU)
    }

    /** CPU 估算模式的"重置起点"：清空累计与基准快照，下次打开重新计量 */
    fun resetCpuAccumulation(context: Context) {
        context.getSharedPreferences("cpu_stats", Context.MODE_PRIVATE).edit().clear().apply()
    }

    /** 解析 ps TIME 列，兼容 "SS" / "MM:SS" / "HH:MM:SS" / "D-HH:MM:SS" */
    private fun parseCpuTime(s: String): Long {
        val days = if (s.contains('-')) (s.substringBefore('-').toLongOrNull() ?: 0L) else 0L
        var sec = 0L
        for (p in s.substringAfter('-').split(':')) sec = sec * 60 + (p.toLongOrNull() ?: 0L)
        return sec + days * 86400
    }

    private fun loadPidSnap(prefs: android.content.SharedPreferences): Map<Int, Long> {
        val raw = prefs.getString("p", null) ?: return emptyMap()
        return raw.split(",").mapNotNull {
            val i = it.indexOf('='); if (i <= 0) return@mapNotNull null
            val pid = it.substring(0, i).toIntOrNull() ?: return@mapNotNull null
            pid to (it.substring(i + 1).toLongOrNull() ?: 0L)
        }.toMap()
    }

    private fun loadAcc(prefs: android.content.SharedPreferences): MutableMap<String, Double> {
        val raw = prefs.getString("a", null) ?: return mutableMapOf()
        val map = mutableMapOf<String, Double>()
        for (it in raw.split(",")) {
            val i = it.indexOf('='); if (i <= 0) continue
            val v = it.substring(i + 1).toDoubleOrNull() ?: continue
            map[it.substring(0, i)] = v
        }
        return map
    }

    /** 重置耗电统计起点（之后的数据从现在开始计量） */
    fun resetBatteryStats(): Boolean = isOk(runShell("dumpsys batterystats --reset"))

    /** 解析 "Estimated power use (mAh)" 区段里的 Uid 耗电行 */
    private fun parsePowerUse(stats: String): List<Pair<Int, Double>> {
        val out = mutableListOf<Pair<Int, Double>>()
        var inSection = false
        val re = Regex("^\\s*Uid\\s+(\\S+):\\s*([0-9]+(?:\\.[0-9]+)?)")
        for (line in stats.lines()) {
            if (!inSection) {
                if (line.contains("Estimated power use")) inSection = true
                continue
            }
            // 遇到顶层区段（不缩进的非空行）说明耗电估算结束
            if (line.isNotBlank() && !line.startsWith(" ")) break
            val m = re.find(line) ?: continue
            val token = m.groupValues[1]
            val mah = m.groupValues[2].toDoubleOrNull() ?: continue
            // u0a123 → uid 100123；纯数字（如 1000）就是系统 uid
            val uid = when {
                token.startsWith("u0a") -> token.removePrefix("u0a").toIntOrNull()?.plus(100000)
                token.startsWith("u") -> null
                else -> token.toIntOrNull()
            } ?: continue
            out.add(uid to mah)
        }
        return out
    }
}
