package com.streamfi.live.streaming

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.io.File

data class SystemTelemetry(
    val cpuPercent: Int = 0,
    val ramPercent: Int = 0,
    val ramUsedGb: Float = 0f,
    val ramTotalGb: Float = 0f,
    val gpuPercent: Int = 0,
    val gpuEstimated: Boolean = false,
    val batteryPercent: Int = 100,
    val batteryTempC: Float = 0f,
    val cpuTempC: Float? = null
)

/**
 * Reads live Android device telemetry:
 * - CPU utilization (%) via /proc/stat with fallback to cpufreq scaling + process CPU delta
 * - RAM utilization (%) via ActivityManager.MemoryInfo
 * - GPU utilization (%) via Adreno/Mali sysfs nodes with fallback to OpenGL/encoder workload estimate
 * - Device temperature (°C) via BatteryManager + thermal zone sysfs
 */
class SystemTelemetryMonitor(private val context: Context) {

    private val activityManager =
        context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    private var prevTotalCpu: Long = -1L
    private var prevIdleCpu: Long = -1L

    private var prevProcCpuMs: Long = -1L
    private var prevWallMs: Long = -1L

    fun sample(
        batteryPct: Int,
        batteryTempC: Float,
        activeFps: Int,
        outputPixels: Int,
        activeFilterCount: Int,
        isPipActive: Boolean
    ): SystemTelemetry {
        val cpu = readCpuPercent()
        val (ramPct, usedGb, totalGb) = readRamUsage()
        val (gpuPct, gpuEst) = readGpuPercent(activeFps, outputPixels, activeFilterCount, isPipActive)
        val socTemp = readThermalZoneTempC()

        return SystemTelemetry(
            cpuPercent = cpu.coerceIn(0, 100),
            ramPercent = ramPct.coerceIn(0, 100),
            ramUsedGb = usedGb,
            ramTotalGb = totalGb,
            gpuPercent = gpuPct.coerceIn(0, 100),
            gpuEstimated = gpuEst,
            batteryPercent = batteryPct,
            batteryTempC = batteryTempC,
            cpuTempC = socTemp
        )
    }

    private fun readCpuPercent(): Int {
        // Strategy 1: /proc/stat system-wide CPU delta (works on Android <= 7 or permissive devices)
        try {
            val line = File("/proc/stat").bufferedReader().use { it.readLine() }
            if (line != null && line.startsWith("cpu ")) {
                val parts = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
                if (parts.size >= 4) {
                    val idle = parts[3] + parts.getOrElse(4) { 0L }
                    val total = parts.sum()
                    if (prevTotalCpu >= 0L && total > prevTotalCpu) {
                        val diffTotal = total - prevTotalCpu
                        val diffIdle = idle - prevIdleCpu
                        prevTotalCpu = total
                        prevIdleCpu = idle
                        return (((diffTotal - diffIdle) * 100L) / diffTotal).toInt().coerceIn(0, 100)
                    }
                    prevTotalCpu = total
                    prevIdleCpu = idle
                }
            }
        } catch (_: Exception) {
            // SELinux restricts /proc/stat on Android 8+; fall back cleanly
        }

        // Strategy 2: Combine cpufreq scaling ratio across CPU cores + current process CPU time
        val freqLoad = readCpuFreqUtilization()
        val procLoad = readAppProcessCpuPercent()
        return if (freqLoad != null) {
            ((freqLoad * 0.65f) + (procLoad * 0.35f)).toInt().coerceIn(1, 100)
        } else {
            procLoad.coerceIn(1, 100)
        }
    }

    private fun readCpuFreqUtilization(): Int? {
        return try {
            val coreCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            var sumRatio = 0f
            var counted = 0
            for (i in 0 until coreCount) {
                val base = "/sys/devices/system/cpu/cpu$i/cpufreq"
                val curFile = File("$base/scaling_cur_freq")
                val maxFile = File("$base/cpuinfo_max_freq")
                if (curFile.canRead() && maxFile.canRead()) {
                    val cur = curFile.readText().trim().toFloatOrNull() ?: continue
                    val max = maxFile.readText().trim().toFloatOrNull() ?: continue
                    if (max > 0f) {
                        sumRatio += (cur / max).coerceIn(0f, 1f)
                        counted++
                    }
                }
            }
            if (counted > 0) ((sumRatio / counted) * 100f).toInt() else null
        } catch (_: Exception) {
            null
        }
    }

    private fun readAppProcessCpuPercent(): Int {
        val nowCpu = Process.getElapsedCpuTime()
        val nowWall = SystemClock.elapsedRealtime()
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val result = if (prevProcCpuMs >= 0L && nowWall > prevWallMs) {
            val dCpu = (nowCpu - prevProcCpuMs).coerceAtLeast(0L)
            val dWall = (nowWall - prevWallMs).coerceAtLeast(1L)
            ((dCpu * 100.0) / (dWall * cores)).toInt().coerceIn(1, 100)
        } else {
            12
        }
        prevProcCpuMs = nowCpu
        prevWallMs = nowWall
        return result
    }

    private fun readRamUsage(): Triple<Int, Float, Float> {
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        val totalBytes = memInfo.totalMem.coerceAtLeast(1L)
        val usedBytes = (totalBytes - memInfo.availMem).coerceAtLeast(0L)
        val pct = ((usedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        val gbDiv = 1024f * 1024f * 1024f
        return Triple(pct, usedBytes / gbDiv, totalBytes / gbDiv)
    }

    private fun readGpuPercent(
        activeFps: Int,
        outputPixels: Int,
        activeFilterCount: Int,
        isPipActive: Boolean
    ): Pair<Int, Boolean> {
        // 1. Qualcomm Adreno gpubusy ("busy total")
        try {
            val adrenoBusy = File("/sys/class/kgsl/kgsl-3d0/gpubusy")
            if (adrenoBusy.canRead()) {
                val parts = adrenoBusy.readText().trim().split(Regex("\\s+"))
                if (parts.size >= 2) {
                    val busy = parts[0].toLongOrNull() ?: 0L
                    val total = parts[1].toLongOrNull() ?: 0L
                    if (total > 0L) {
                        return ((busy * 100L) / total).toInt().coerceIn(0, 100) to false
                    }
                }
            }
        } catch (_: Exception) {
        }

        // 2. Direct percentage sysfs nodes (Adreno / Mali / Exynos / MediaTek)
        val directNodes = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/misc/mali0/device/utilization",
            "/sys/devices/platform/mali/utilization",
            "/sys/kernel/gpu/gpu_busy",
            "/sys/module/ged/parameters/gpu_loading"
        )
        for (path in directNodes) {
            try {
                val f = File(path)
                if (f.canRead()) {
                    val raw = f.readText().trim().replace("%", "").trim()
                    val v = raw.toIntOrNull()
                    if (v != null && v in 0..100) {
                        return v to false
                    }
                }
            } catch (_: Exception) {
            }
        }

        // 3. Fallback estimate based on active OpenGL render pipeline workload
        val mpScale = (outputPixels / 921_600f).coerceIn(0.4f, 4f) // 720p baseline = 1.0
        val fpsScale = (activeFps / 30f).coerceIn(0.2f, 2.2f)
        val filterLoad = activeFilterCount * 6f
        val pipLoad = if (isPipActive) 12f else 0f
        val estimated = (14f * mpScale * fpsScale + filterLoad + pipLoad).toInt().coerceIn(5, 98)
        return estimated to true
    }

    private fun readThermalZoneTempC(): Float? {
        return try {
            for (i in 0..12) {
                val typeFile = File("/sys/class/thermal/thermal_zone$i/type")
                val tempFile = File("/sys/class/thermal/thermal_zone$i/temp")
                if (typeFile.canRead() && tempFile.canRead()) {
                    val type = typeFile.readText().trim().lowercase()
                    if (type.contains("cpu") || type.contains("soc") || type.contains("tsens") || type.contains("mtktscpu")) {
                        val raw = tempFile.readText().trim().toFloatOrNull() ?: continue
                        val c = if (raw > 1000f) raw / 1000f else raw
                        if (c in 15f..110f) return c
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}
