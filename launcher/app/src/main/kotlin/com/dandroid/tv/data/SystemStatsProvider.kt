package com.dandroid.tv.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import com.dandroid.tv.BuildConfig
import java.io.File
import java.util.Locale

/** Aggregated live hardware, storage, wallpaper, network, and system telemetry for Settings. */
data class SystemStats(
    val usedRamMb: Long,
    val freeRamMb: Long,
    val totalRamMb: Long,
    val ramUsedPercent: Int,
    val lowMemory: Boolean,
    val launcherPssMb: Double,
    val launcherPrivateDirtyMb: Double,
    val swapUsedMb: Long,
    val swapTotalMb: Long,
    val usedStorageGb: Double,
    val freeStorageGb: Double,
    val totalStorageGb: Double,
    val storageUsedPercent: Int,
    val uploadedPhotoCount: Int,
    val uploadedPhotoSizeKb: Long,
    val cpuCores: Int,
    val loadAverage: String,
    val uptimeFormatted: String,
    val deviceModel: String,
    val androidVersion: String,
    val apiLevel: Int,
    val primaryAbi: String,
    val installedAppsCount: Int,
    val appVersion: String
)

/** Reads live Android memory, ZRAM swap, internal storage, CPU load, uptime, and wallpaper stats. */
class SystemStatsProvider(private val context: Context) {

    fun collect(
        catalog: AppCatalogRepository,
        wallpaperStore: WallpaperStore
    ): SystemStats {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)

        val totalRamMb = (memInfo.totalMem / BYTES_PER_MIB).coerceAtLeast(1L)
        val freeRamMb = (memInfo.availMem / BYTES_PER_MIB).coerceAtLeast(0L)
        val usedRamMb = (totalRamMb - freeRamMb).coerceAtLeast(0L)
        val ramUsedPercent = ((usedRamMb * 100L) / totalRamMb).toInt().coerceIn(0, 100)

        val debugMem = Debug.MemoryInfo()
        Debug.getMemoryInfo(debugMem)
        val launcherPssMb = debugMem.totalPss / KIB_PER_MIB
        val launcherPrivateDirtyMb = debugMem.totalPrivateDirty / KIB_PER_MIB

        val (swapUsedMb, swapTotalMb) = readSwapStatsMb()
        val (usedStorageGb, freeStorageGb, totalStorageGb, storageUsedPercent) = readInternalStorageStats()

        val photos = wallpaperStore.listUploadedPhotos()
        val photosSizeKb = photos.sumOf { it.file.length() } / 1024L

        return SystemStats(
            usedRamMb = usedRamMb,
            freeRamMb = freeRamMb,
            totalRamMb = totalRamMb,
            ramUsedPercent = ramUsedPercent,
            lowMemory = memInfo.lowMemory,
            launcherPssMb = launcherPssMb,
            launcherPrivateDirtyMb = launcherPrivateDirtyMb,
            swapUsedMb = swapUsedMb,
            swapTotalMb = swapTotalMb,
            usedStorageGb = usedStorageGb,
            freeStorageGb = freeStorageGb,
            totalStorageGb = totalStorageGb,
            storageUsedPercent = storageUsedPercent,
            uploadedPhotoCount = photos.size,
            uploadedPhotoSizeKb = photosSizeKb,
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
            loadAverage = readLoadAverage(),
            uptimeFormatted = formatUptime(SystemClock.elapsedRealtime()),
            deviceModel = Build.MODEL.orEmpty().ifBlank { "Android TV" },
            androidVersion = Build.VERSION.RELEASE.orEmpty().ifBlank { "11" },
            apiLevel = Build.VERSION.SDK_INT,
            primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "armeabi-v7a" },
            installedAppsCount = catalog.listAllLaunchableApps().size,
            appVersion = BuildConfig.VERSION_NAME
        )
    }

    private fun readSwapStatsMb(): Pair<Long, Long> {
        val text = readProcFileSafe("/proc/meminfo") ?: return 0L to 0L
        return parseProcMemInfoSwap(text)
    }

    private fun readLoadAverage(): String {
        val text = readProcFileSafe("/proc/loadavg") ?: return "N/A"
        return parseLoadAverage(text)
    }

    private fun readInternalStorageStats(): StorageSnapshot {
        return try {
            val dataDir = Environment.getDataDirectory()
            val stat = StatFs(dataDir.path)
            val totalBytes = stat.totalBytes.coerceAtLeast(1L)
            val availBytes = stat.availableBytes.coerceAtLeast(0L)
            val usedBytes = (totalBytes - availBytes).coerceAtLeast(0L)
            val totalGb = totalBytes / BYTES_PER_GIB
            val freeGb = availBytes / BYTES_PER_GIB
            val usedGb = usedBytes / BYTES_PER_GIB
            val percent = ((usedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
            StorageSnapshot(usedGb, freeGb, totalGb, percent)
        } catch (_: RuntimeException) {
            StorageSnapshot(0.0, 0.0, 0.0, 0)
        }
    }

    private fun readProcFileSafe(path: String): String? {
        return try {
            val file = File(path)
            if (file.canRead()) file.readText() else null
        } catch (_: Exception) {
            null
        }
    }

    private data class StorageSnapshot(
        val usedGb: Double,
        val freeGb: Double,
        val totalGb: Double,
        val percent: Int
    )

    companion object {
        private const val BYTES_PER_MIB = 1024L * 1024L
        private const val KIB_PER_MIB = 1024.0
        private const val BYTES_PER_GIB = 1024.0 * 1024.0 * 1024.0

        internal fun parseProcMemInfoSwap(content: String): Pair<Long, Long> {
            var swapTotalKb = 0L
            var swapFreeKb = 0L
            for (line in content.lineSequence()) {
                when {
                    line.startsWith("SwapTotal:") -> swapTotalKb = extractKbValue(line)
                    line.startsWith("SwapFree:") -> swapFreeKb = extractKbValue(line)
                }
            }
            val totalMb = (swapTotalKb / 1024L).coerceAtLeast(0L)
            val usedMb = ((swapTotalKb - swapFreeKb) / 1024L).coerceAtLeast(0L)
            return usedMb to totalMb
        }

        internal fun parseLoadAverage(content: String): String {
            val tokens = content.trim().split(Regex("\\s+"))
            return if (tokens.size >= 3) {
                "${tokens[0]} / ${tokens[1]} / ${tokens[2]}"
            } else {
                "N/A"
            }
        }

        internal fun formatUptime(elapsedMs: Long): String {
            val totalMinutes = (elapsedMs / 60_000L).coerceAtLeast(0L)
            val days = totalMinutes / (24 * 60)
            val hours = (totalMinutes % (24 * 60)) / 60
            val minutes = totalMinutes % 60
            return when {
                days > 0 -> String.format(Locale.UK, "%dd %02dh %02dm", days, hours, minutes)
                hours > 0 -> String.format(Locale.UK, "%dh %02dm", hours, minutes)
                else -> String.format(Locale.UK, "%dm", minutes)
            }
        }

        private fun extractKbValue(line: String): Long =
            line.substringAfter(':').trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: 0L
    }
}