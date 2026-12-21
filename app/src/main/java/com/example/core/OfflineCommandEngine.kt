package com.example.core

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import com.example.accessibility.SkimAccessibilityService
import java.util.Locale

sealed interface OfflineResult {
    data class Handled(
        val reply: String,
        val screenReadText: String? = null,
        val saveNoteTitle: String? = null,
        val saveNoteBody: String? = null
    ) : OfflineResult

    data object NotMatched : OfflineResult
}

/**
 * Local zero-latency command router that executes device controls,
 * hardware status checks, and Accessibility actions without network traffic.
 */
class OfflineCommandEngine(
    private val context: Context,
    private val appsHelper: InstalledAppsHelper = InstalledAppsHelper(context)
) {

    @Volatile
    private var torchActive = false
    @Volatile
    private var torchCallbackRegistered = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            torchActive = enabled
        }
    }

    suspend fun tryExecute(
        rawInput: String,
        maxNodes: Int = 90,
        maskPasswords: Boolean = true
    ): OfflineResult {
        val trimmed = rawInput.trim()
        val key = trimmed.lowercase(Locale.ROOT)
        if (key.isEmpty()) return OfflineResult.NotMatched

        return matchTorch(key)
            ?: matchVolume(key)
            ?: matchDiagnostics(key)
            ?: matchScreenActions(trimmed, key, maxNodes, maskPasswords)
            ?: matchSettings(key)
            ?: matchAppsAndTools(trimmed, key)
            ?: matchNotesAndHelp(trimmed, key)
            ?: OfflineResult.NotMatched
    }

    private fun matchTorch(key: String): OfflineResult? = when (key) {
        "flashlight on", "torch on", "turn on flashlight", "turn on torch", "light on" ->
            updateTorch(true)
        "flashlight off", "torch off", "turn off flashlight", "turn off torch", "light off" ->
            updateTorch(false)
        "flashlight", "torch", "toggle flashlight", "toggle torch" ->
            updateTorch(!torchActive)
        else -> null
    }

    private fun matchVolume(key: String): OfflineResult? = when {
        key.contains("volume up") || key == "louder" ->
            changeMediaVolume(AudioManager.ADJUST_RAISE, "Volume increased.")
        key.contains("volume down") || key == "quieter" ->
            changeMediaVolume(AudioManager.ADJUST_LOWER, "Volume decreased.")
        key == "mute" || key.contains("mute volume") ->
            changeMediaVolume(AudioManager.ADJUST_MUTE, "Media audio muted.")
        key == "unmute" || key.contains("unmute volume") ->
            changeMediaVolume(AudioManager.ADJUST_UNMUTE, "Media audio unmuted.")
        else -> null
    }

    private fun matchDiagnostics(key: String): OfflineResult? {
        val info by lazy { DeviceDiagnostics.snapshot(context) }
        return when {
            key == "battery" || (key.contains("battery") && (key.contains("status") || key.contains("level") || key.contains("check"))) -> {
                val powerMode = if (info.batteryCharging) "charging" else "discharging"
                OfflineResult.Handled(
                    "Battery is ${info.batteryPercent}% ($powerMode), health ${info.batteryHealth}, ${"%.1f".format(info.batteryTempC)}°C."
                )
            }
            key == "ram" || key.contains("ram usage") || key.contains("memory") || key.contains("free ram") ->
                OfflineResult.Handled(
                    "RAM: ${info.ramUsedMb} / ${info.ramTotalMb} MB used (${info.ramAvailMb} MB free). App heap: ${info.appHeapUsedMb} / ${info.appHeapMaxMb} MB."
                )
            key == "storage" || key.contains("storage free") || key.contains("disk space") ->
                OfflineResult.Handled(
                    "Storage: ${"%.1f".format(info.storageFreeGb)} GB free of ${"%.1f".format(info.storageTotalGb)} GB."
                )
            key == "device info" || key == "specs" || key == "about phone" ->
                OfflineResult.Handled(
                    "${info.manufacturer} ${info.model} · Android ${info.androidRelease} (SDK ${info.sdkInt}) · ${info.primaryAbi} · ${info.cpuCores} cores · ${info.ramTotalMb} MB RAM."
                )
            else -> null
        }
    }

    private suspend fun matchScreenActions(
        original: String,
        key: String,
        maxNodes: Int,
        maskPasswords: Boolean
    ): OfflineResult? {
        val service = SkimAccessibilityService.instance()
        return when {
            key in setOf("read screen", "inspect screen", "what's on screen", "whats on screen") -> {
                if (service == null) {
                    OfflineResult.Handled(
                        "Screen Guide is off. Enable it under Device or attach a screenshot using the image button."
                    )
                } else {
                    val result = service.captureCompactSummary(maxNodes, maskPasswords)
                    OfflineResult.Handled(
                        reply = "Read ${result.nodeCount} labels from ${result.packageName.ifBlank { "current app" }}.",
                        screenReadText = result.summary
                    )
                }
            }
            key == "scroll down" -> scrollResult(service, true)
            key == "scroll up" -> scrollResult(service, false)
            key == "go home" || key == "home" -> globalResult(service, AccessibilityService.GLOBAL_ACTION_HOME, "Returned home.")
            key == "go back" || key == "back" -> globalResult(service, AccessibilityService.GLOBAL_ACTION_BACK, "Navigated back.")
            key == "recents" || key == "recent apps" -> globalResult(service, AccessibilityService.GLOBAL_ACTION_RECENTS, "Opened recent apps.")
            key == "notifications" || key == "open notifications" -> globalResult(service, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Opened notifications.")
            key == "quick settings" -> globalResult(service, AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "Opened quick settings.")
            key.startsWith("tap ") -> {
                val label = original.drop(4).trim()
                val ok = service?.tapNodeByText(label)
                OfflineResult.Handled(
                    when (ok) {
                        true -> "Tapped \"$label\"."
                        false -> "No clickable label matched \"$label\"."
                        null -> "Enable Screen Guide in the Device tab to tap items."
                    }
                )
            }
            else -> null
        }
    }

    private fun matchSettings(key: String): OfflineResult? = when {
        key == "wifi" || key == "wi-fi" || key.contains("wifi settings") ->
            launch(Intent(Settings.ACTION_WIFI_SETTINGS), "Opened Wi-Fi settings.")
        key == "bluetooth" || key.contains("bluetooth settings") ->
            launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Opened Bluetooth settings.")
        key.contains("display settings") || key.contains("brightness") ->
            launch(Intent(Settings.ACTION_DISPLAY_SETTINGS), "Opened display settings.")
        key.contains("battery settings") || key.contains("power saver") ->
            launch(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS), "Opened battery saver settings.")
        key.contains("accessibility settings") ->
            launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), "Opened accessibility settings.")
        key == "settings" || key == "open settings" ->
            launch(Intent(Settings.ACTION_SETTINGS), "Opened device settings.")
        else -> null
    }

    private fun matchAppsAndTools(original: String, key: String): OfflineResult? {
        return when {
            key == "camera" || key == "open camera" ->
                launch(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), "Opened camera.")
            key == "calculator" || key == "open calculator" ->
                launch(
                    Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR),
                    "Opened calculator."
                )
            key == "browser" || key == "open browser" ->
                launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")), "Opened browser.")
            key.startsWith("open ") &&
                key.split(" ").size <= 3 &&
                listOf(" and ", " then ", ",", "search", "type", "tap", "click", "scroll", "send", "play", "find", "message", "call", "turn", "enable", "disable", "settings", "notifications").none { it in key } -> {
                val appQuery = original.drop(5).trim()
                val (ok, msg) = appsHelper.launchApp(appQuery)
                if (ok) OfflineResult.Handled(msg) else null
            }
            key.startsWith("search ") -> {
                val q = original.drop(7).trim()
                launch(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${Uri.encode(q)}")),
                    "Searching for \"$q\"."
                )
            }
            key.startsWith("timer ") || key.startsWith("set timer ") -> {
                val parsed = Regex("(\\d+)\\s*(s|sec|second|m|min|minute|h|hr|hour)?").find(key)
                if (parsed != null) {
                    val value = parsed.groupValues[1].toIntOrNull() ?: 60
                    val unit = parsed.groupValues[2]
                    val totalSeconds = when {
                        unit.startsWith("h") -> value * 3600
                        unit.startsWith("s") -> value
                        else -> value * 60
                    }
                    val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, totalSeconds)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                    launch(intent, "Timer set for ${totalSeconds / 60.coerceAtLeast(1)}m (${totalSeconds}s).")
                } else null
            }
            else -> null
        }
    }

    private fun matchNotesAndHelp(original: String, key: String): OfflineResult? {
        if (key.startsWith("note ") || key.startsWith("take note ")) {
            val content = original.substringAfter("note ").trim()
            if (content.isNotEmpty()) {
                val heading = content.split(" ").take(4).joinToString(" ")
                return OfflineResult.Handled(
                    reply = "Saved note locally: \"$content\".",
                    saveNoteTitle = heading,
                    saveNoteBody = content
                )
            }
        }
        if (key == "help" || key == "commands" || key == "offline commands") {
            return OfflineResult.Handled(
                "Built-in offline commands: flashlight on/off, volume up/down/mute, battery, ram, storage, " +
                    "device info, wifi/bluetooth/display/battery settings, camera, calculator, browser, timer 5 min, " +
                    "note <text>, read screen, scroll up/down, tap <label>, home, back, recents, notifications."
            )
        }
        return null
    }

    private suspend fun scrollResult(service: SkimAccessibilityService?, forward: Boolean): OfflineResult {
        val ok = service?.scrollActiveScreen(forward)
        val label = if (forward) "down" else "up"
        return OfflineResult.Handled(
            when (ok) {
                true -> "Scrolled $label."
                false -> "No scrollable container found."
                null -> "Enable Screen Guide in the Device tab to scroll."
            }
        )
    }

    private fun globalResult(
        service: SkimAccessibilityService?,
        action: Int,
        success: String
    ): OfflineResult {
        if (service == null) {
            return OfflineResult.Handled("Enable Screen Guide in the Device tab to navigate apps.")
        }
        return OfflineResult.Handled(if (service.runGlobal(action)) success else "Action was declined by Android.")
    }

    private fun updateTorch(enable: Boolean): OfflineResult = try {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        if (!torchCallbackRegistered) {
            runCatching {
                manager.registerTorchCallback(torchCallback, null)
                torchCallbackRegistered = true
            }
        }
        val camId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return OfflineResult.Handled("No flash unit found on this device.")
        manager.setTorchMode(camId, enable)
        torchActive = enable
        OfflineResult.Handled(if (enable) "Flashlight on." else "Flashlight off.")
    } catch (e: Exception) {
        OfflineResult.Handled("Flashlight unavailable: ${e.localizedMessage ?: "busy"}.")
    }

    private fun changeMediaVolume(flag: Int, okMessage: String): OfflineResult = try {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, flag, AudioManager.FLAG_SHOW_UI)
        OfflineResult.Handled(okMessage)
    } catch (e: Exception) {
        OfflineResult.Handled("Volume change failed: ${e.localizedMessage ?: "restricted"}.")
    }

    private fun launch(intent: Intent, okMessage: String): OfflineResult = try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        OfflineResult.Handled(okMessage)
    } catch (_: Exception) {
        OfflineResult.Handled("No app available to handle that command.")
    }

    fun release() {
        if (!torchCallbackRegistered) return
        runCatching {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            manager.unregisterTorchCallback(torchCallback)
        }
        torchCallbackRegistered = false
    }
}
