package com.example.ui

import android.graphics.Bitmap

enum class SkimTab {
    ASSIST,
    ACTIONS,
    DEVICE
}

enum class AiMode(val label: String, val modelTag: String, val subtitle: String) {
    FAST(
        label = "Fast",
        modelTag = "flash-lite · minimal",
        subtitle = "Ultra-low latency & light quota for everyday screen tasks."
    ),
    DEEP(
        label = "Deep",
        modelTag = "hydrogen · low",
        subtitle = "Richer reasoning with automatic fast-model failover."
    )
}

enum class RunMode(val label: String) {
    ACT("Act"),
    CHAT("Chat")
}

enum class MessageSource(val badge: String) {
    USER("You"),
    OFFLINE("Offline"),
    AI_FAST("Fast AI"),
    AI_DEEP("Deep AI"),
    ACCESSIBILITY("Screen Guide"),
    AGENT("Agent"),
    ERROR("Error")
}

enum class AgentActionType {
    OPEN_APP,
    TAP_NODE,
    TAP_COORDS,
    TYPE_TEXT,
    PRESS_ENTER,
    SCROLL_DOWN,
    SCROLL_UP,
    SWIPE_LEFT,
    SWIPE_RIGHT,
    BACK,
    HOME,
    RECENTS,
    NOTIFICATIONS,
    QUICK_SETTINGS,
    OPEN_SETTINGS,
    WAIT,
    DONE,
    ASK_USER
}

data class AgentDecision(
    val action: AgentActionType,
    val targetId: Int = 0,
    val text: String = "",
    val xPercent: Int = 50,
    val yPercent: Int = 50,
    val reason: String = "",
    val thought: String = "",
    val submitAfterType: Boolean = false,
    val requiresConfirm: Boolean = false
)

data class AgentStepLog(
    val stepNumber: Int,
    val action: AgentActionType,
    val summary: String,
    val succeeded: Boolean,
    val packageName: String = "",
    val screenChanged: Boolean? = null,
    val thought: String = ""
)

data class PendingConfirmation(
    val goal: String,
    val decision: AgentDecision,
    val stepNumber: Int
)

data class PlanStep(
    val action: String,
    val target: String,
    val explanation: String
)

data class ActionPlanCard(
    val summary: String,
    val offlineShortcut: String,
    val safetyNote: String,
    val steps: List<PlanStep>
)

data class ChatEntry(
    val id: Long,
    val source: MessageSource,
    val text: String,
    val latencyMs: Long? = null,
    val hasScreenshot: Boolean = false,
    val plan: ActionPlanCard? = null,
    val agentTrace: List<AgentStepLog> = emptyList(),
    val needsAccessibilityCta: Boolean = false,
    val canContinue: Boolean = false,
    val canRetry: Boolean = false,
    val isStreaming: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

data class QuickCommandItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val command: String,
    val category: String,
    val iconKey: String,
    val requiresAccessibility: Boolean = false
)

data class SavedNote(
    val id: Long,
    val title: String,
    val body: String,
    val createdAtMs: Long
)

data class DeviceSnapshot(
    val model: String = "",
    val manufacturer: String = "",
    val androidRelease: String = "",
    val sdkInt: Int = 0,
    val primaryAbi: String = "",
    val allAbis: String = "",
    val is32BitOnly: Boolean = false,
    val cpuCores: Int = 0,
    val ramUsedMb: Long = 0,
    val ramTotalMb: Long = 0,
    val ramAvailMb: Long = 0,
    val isLowRamFlag: Boolean = false,
    val storageFreeGb: Double = 0.0,
    val storageTotalGb: Double = 0.0,
    val batteryPercent: Int = 0,
    val batteryTempC: Double = 0.0,
    val batteryCharging: Boolean = false,
    val batteryHealth: String = "Unknown",
    val appHeapUsedMb: Long = 0,
    val appHeapMaxMb: Long = 0,
    val isLiteRecommended: Boolean = false
)

data class PendingAttachment(
    val bitmap: Bitmap,
    val label: String,
    val width: Int,
    val height: Int
)

sealed interface AssistantState {
    data object Idle : AssistantState
    data object Thinking : AssistantState
    data object Listening : AssistantState
    data object Streaming : AssistantState
    data class Acting(val step: Int, val maxSteps: Int, val status: String) : AssistantState
    data class Error(val message: String) : AssistantState
}
