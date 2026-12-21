package com.example.core

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.example.ui.DeviceSnapshot
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Reads live device telemetry using standard Android APIs (zero mock values)
 * and safely downscales picked images so 3 GB RAM / 32-bit devices never OOM.
 */
object DeviceDiagnostics {

    fun snapshot(context: Context): DeviceSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(memInfo) }

        val totalRamMb = memInfo.totalMem / (1024L * 1024L)
        val availRamMb = memInfo.availMem / (1024L * 1024L)
        val usedRamMb = max(0L, totalRamMb - availRamMb)

        val storagePair = runCatching {
            val statFs = StatFs(Environment.getDataDirectory().path)
            val total = (statFs.blockCountLong * statFs.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
            val free = (statFs.availableBlocksLong * statFs.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
            total to free
        }.getOrDefault(0.0 to 0.0)
        val storageTotalGb = storagePair.first
        val storageFreeGb = storagePair.second

        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val healthCode = batteryIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        val healthLabel = when (healthCode) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Warm"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Weak"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over-volt"
            else -> "Unknown"
        }

        val abis = Build.SUPPORTED_ABIS.orEmpty()
        val is32BitOnly = abis.isNotEmpty() && abis.none { it.contains("64") }

        val runtime = Runtime.getRuntime()
        val usedHeapMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)
        val maxHeapMb = runtime.maxMemory() / (1024L * 1024L)

        val isLowRamDevice = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
        val isLiteRecommended = totalRamMb in 1..3584 || is32BitOnly || isLowRamDevice

        return DeviceSnapshot(
            model = Build.MODEL.orEmpty().ifBlank { "Android Device" },
            manufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() },
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            primaryAbi = abis.firstOrNull().orEmpty().ifBlank { "unknown" },
            allAbis = abis.joinToString(", ").ifBlank { "unknown" },
            is32BitOnly = is32BitOnly,
            cpuCores = runtime.availableProcessors(),
            ramUsedMb = usedRamMb,
            ramTotalMb = totalRamMb,
            ramAvailMb = availRamMb,
            isLowRamFlag = memInfo.lowMemory || isLowRamDevice,
            storageFreeGb = storageFreeGb,
            storageTotalGb = storageTotalGb,
            batteryPercent = batteryPct,
            batteryTempC = tempTenths / 10.0,
            batteryCharging = isCharging,
            batteryHealth = healthLabel,
            appHeapUsedMb = usedHeapMb,
            appHeapMaxMb = maxHeapMb,
            isLiteRecommended = isLiteRecommended
        )
    }

    /**
     * Loads a user-picked image/screenshot scaled to <= maxDimension px using RGB_565
     * on memory-constrained phones (halves Bitmap RAM cost compared to ARGB_8888).
     */
    fun decodeScaledBitmap(
        context: Context,
        uri: Uri,
        maxDimension: Int = 960,
        useLowMemoryConfig: Boolean = true
    ): Bitmap? = try {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val opened = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
            true
        } ?: false
        if (!opened || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            null
        } else {
            var sample = 1
            while ((bounds.outWidth / sample) > maxDimension || (bounds.outHeight / sample) > maxDimension) {
                sample *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = if (useLowMemoryConfig) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            }
            val raw = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
            if (raw == null) {
                null
            } else {
                // Re-encode lightly via JPEG byte array if still oversized to guarantee tiny payload
                val largest = max(raw.width, raw.height)
                val finalBitmap = if (largest > maxDimension) {
                    val scale = maxDimension.toFloat() / largest.toFloat()
                    val targetW = max(1, (raw.width * scale).toInt())
                    val targetH = max(1, (raw.height * scale).toInt())
                    Bitmap.createScaledBitmap(raw, targetW, targetH, true).also {
                        if (it !== raw) raw.recycle()
                    }
                } else {
                    raw
                }

                val out = ByteArrayOutputStream()
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)
                val bytes = out.toByteArray()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also {
                    if (it !== finalBitmap) finalBitmap.recycle()
                } ?: finalBitmap
            }
        }
    } catch (_: Throwable) {
        null
    }
}
