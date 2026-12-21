package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private const val TAG = "SkimAgent"
private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

/**
 * Production-grade AccessibilityService tuned for Android 11+ / 3 GB RAM devices:
 * - Reads the real target TYPE_APPLICATION window via `windows` so floating overlays
 *   (Pip bubble, status pill) and the soft keyboard never hide the app underneath.
 * - Filters out empty decorative layout wrappers so the AI sees 100% of real buttons,
 *   tabs, search fields, and switches (with ON/OFF state) within a compact token budget.
 * - Guards against stale/disconnected nodes with windowId checks, IdentityHashMap recycling,
 *   and root-last cleanup.
 */
class SkimAccessibilityService : AccessibilityService() {

    private data class SnapshotNode(
        val id: Int,
        val label: String,
        val bounds: Rect,
        val isClickable: Boolean,
        val isEditable: Boolean,
        val isPassword: Boolean
    )

    private data class CapturedEntry(
        val label: String,
        val bounds: Rect,
        val isClickable: Boolean,
        val isEditable: Boolean,
        val isPassword: Boolean,
        val role: String,
        val stateTags: List<String>,
        val xp: Int,
        val yp: Int
    )

    private val lastSnapshot = HashMap<Int, SnapshotNode>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        _isConnected.value = true
        Log.d(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrBlank() && pkg != packageName) {
            _activePackage.value = pkg
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        lastSnapshot.clear()
        instanceRef = null
        _isConnected.value = false
        super.onDestroy()
    }

    /**
     * Picks the best real application window:
     * 1. Prefers the highest-layer TYPE_APPLICATION window that is NOT Skim itself
     *    (avoids getting fooled by Pip overlay, soft keyboard, or system shade).
     * 2. Falls back to `rootInActiveWindow` if `windows` is empty.
     */
    private fun obtainFreshRoot(preferExternalApp: Boolean = false): AccessibilityNodeInfo? {
        if (preferExternalApp) {
            val appWindows = try {
                windows
            } catch (_: Exception) {
                null
            }
            if (!appWindows.isNullOrEmpty()) {
                val sorted = appWindows
                    .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                    .sortedByDescending { it.layer }

                var systemUiCandidate: AccessibilityNodeInfo? = null

                for (win in sorted) {
                    val root = try {
                        win.root
                    } catch (_: Exception) {
                        null
                    } ?: continue

                    val validRoot = prepareRoot(root) ?: continue
                    val pkg = try {
                        validRoot.packageName?.toString().orEmpty()
                    } catch (_: IllegalStateException) {
                        ""
                    }

                    when {
                        pkg.isBlank() || pkg == packageName -> {
                            validRoot.recycleSafely()
                        }
                        pkg == SYSTEM_UI_PACKAGE -> {
                            if (systemUiCandidate == null) {
                                systemUiCandidate = validRoot
                            } else {
                                validRoot.recycleSafely()
                            }
                        }
                        else -> {
                            systemUiCandidate?.recycleSafely()
                            return validRoot
                        }
                    }
                }

                if (systemUiCandidate != null) {
                    return systemUiCandidate
                }
            }
        }

        val activeRoot = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return null

        return prepareRoot(activeRoot)
    }

    private fun prepareRoot(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        return try {
            if (root.windowId == -1) {
                root.recycleSafely()
                null
            } else if (!root.refresh() || root.windowId == -1) {
                root.recycleSafely()
                null
            } else {
                root
            }
        } catch (_: RuntimeException) {
            root.recycleSafely()
            null
        }
    }

    private fun safeWindowId(root: AccessibilityNodeInfo): Int {
        return try {
            root.windowId
        } catch (_: RuntimeException) {
            -1
        }
    }

    private fun enqueueChildren(
        node: AccessibilityNodeInfo,
        expectedWindowId: Int,
        remaining: Int,
        queue: ArrayDeque<AccessibilityNodeInfo>
    ) {
        if (remaining <= 0) return
        val count = try {
            minOf(node.childCount, remaining)
        } catch (_: RuntimeException) {
            return
        }
        for (i in 0 until count) {
            val child = try {
                node.getChild(i)
            } catch (_: RuntimeException) {
                break
            } ?: continue
            if (isNodeUsable(child, expectedWindowId)) {
                queue.add(child)
            } else {
                child.recycleSafely()
            }
        }
    }

    private fun isNodeUsable(node: AccessibilityNodeInfo, expectedWindowId: Int): Boolean {
        return try {
            node.windowId == expectedWindowId && node.windowId != -1
        } catch (_: IllegalStateException) {
            false
        }
    }

    suspend fun awaitReadableWindow(
        excludePackage: String? = null,
        timeoutMs: Long = 5_500L
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val root = obtainFreshRoot(preferExternalApp = !excludePackage.isNullOrBlank())
            if (root != null) {
                val (pkg, hasChildren) = try {
                    root.packageName?.toString().orEmpty() to (root.childCount > 0)
                } catch (_: IllegalStateException) {
                    "" to false
                } finally {
                    root.recycleSafely()
                }
                val isDifferent = excludePackage.isNullOrBlank() || pkg != excludePackage
                val isRealApp = pkg.isNotBlank() && pkg != SYSTEM_UI_PACKAGE
                if (isRealApp && isDifferent && hasChildren) {
                    return true
                }
            }
            delay(300L)
        }
        val check = obtainFreshRoot(preferExternalApp = !excludePackage.isNullOrBlank())
        val ok = check != null
        check?.recycleSafely()
        return ok
    }

    /**
     * Scans up to 450 nodes deep, filters out empty decorative layout wrappers, tags every
     * control with its role/state, and sorts results visually top-to-bottom, left-to-right
     * with reassigned sequential IDs `[1..N]`.
     */
    fun captureCompactSummary(
        maxItems: Int = 90,
        maskPasswords: Boolean = true,
        skipOwnAppLabeling: Boolean = true
    ): ScreenReadResult {
        val root = obtainFreshRoot(preferExternalApp = true) ?: return ScreenReadResult(
            packageName = _activePackage.value,
            nodeCount = 0,
            isOwnApp = false,
            summary = "Screen is still loading or has no readable window."
        )

        val expectedWindowId = safeWindowId(root)
        if (expectedWindowId == -1) {
            root.recycleSafely()
            return ScreenReadResult(
                packageName = _activePackage.value,
                nodeCount = 0,
                isOwnApp = false,
                summary = "Screen is still loading or has no readable window."
            )
        }
        val pkg = try {
            root.packageName?.toString().orEmpty().ifBlank { _activePackage.value }
        } catch (_: RuntimeException) {
            _activePackage.value
        }

        val isOwnApp = pkg == packageName
        if (isOwnApp && skipOwnAppLabeling) {
            root.recycleSafely()
            lastSnapshot.clear()
            return ScreenReadResult(
                packageName = pkg,
                nodeCount = 0,
                isOwnApp = true,
                summary = "Currently viewing Skim itself (not the target app). Call OPEN_APP, OPEN_SETTINGS, or HOME/BACK first."
            )
        }

        val entries = ArrayList<CapturedEntry>(minOf(maxItems, 96))
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val toRecycle = IdentityHashMap<AccessibilityNodeInfo, Boolean>()
        val seenKeys = HashSet<String>()
        lastSnapshot.clear()

        val dm = resources.displayMetrics
        val sw = maxOf(1, dm.widthPixels)
        val sh = maxOf(1, dm.heightPixels)

        val visitCap = 450
        queue.add(root)
        var visited = 0

        try {
            while (queue.isNotEmpty() && visited < visitCap && entries.size < maxItems) {
                val node = queue.removeFirst()
                if (node !== root) toRecycle[node] = true
                if (!isNodeUsable(node, expectedWindowId)) continue
                visited++

                try {
                    if (!node.isVisibleToUser) continue

                    val isSensitive = maskPasswords && node.isPassword
                    val textVal = when {
                        isSensitive -> "[masked password]"
                        !node.text.isNullOrBlank() -> node.text.toString().trim()
                        !node.contentDescription.isNullOrBlank() -> node.contentDescription.toString().trim()
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !node.hintText.isNullOrBlank() ->
                            node.hintText.toString().trim()
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !node.tooltipText.isNullOrBlank() ->
                            node.tooltipText.toString().trim()
                        else -> ""
                    }

                    val isCheckable = node.isCheckable
                    val isEditable = node.isEditable
                    val isScrollable = node.isScrollable
                    val isClickable = node.isClickable

                    // Only emit meaningful controls (skip empty decorative container boxes!)
                    val shouldEmit = textVal.isNotEmpty() || isEditable || isCheckable || isScrollable
                    if (shouldEmit) {
                        val bounds = Rect()
                        node.getBoundsInScreen(bounds)
                        val visibleOnScreen = !bounds.isEmpty &&
                            bounds.width() >= 12 && bounds.height() >= 12 &&
                            bounds.bottom > 0 && bounds.top < sh &&
                            bounds.right > 0 && bounds.left < sw

                        if (visibleOnScreen) {
                            val clean = textVal.replace("\n", " ").take(72)
                            val xp = (bounds.centerX() * 100 / sw).coerceIn(0, 100)
                            val yp = (bounds.centerY() * 100 / sh).coerceIn(0, 100)
                            val dedupKey = "$clean@$xp,$yp"

                            // Avoid duplicate lines for parent+child sharing the exact same text & center
                            if (clean.isNotEmpty() && !isEditable && !isCheckable && seenKeys.contains(dedupKey)) {
                                // Still expand children in case an inner icon/switch lives inside
                            } else {
                                if (clean.isNotEmpty()) seenKeys.add(dedupKey)
                                val role = roleTag(node)
                                val stateTags = buildList {
                                    if (isCheckable) add(if (node.isChecked) "ON" else "OFF")
                                    if (node.isSelected) add("selected")
                                    if (!node.isEnabled) add("disabled")
                                    if (node.isFocused) add("focused")
                                    if (isScrollable && role != "list") add("scroll")
                                    if (isSensitive) add("pw")
                                }
                                entries.add(
                                    CapturedEntry(
                                        label = clean,
                                        bounds = Rect(bounds),
                                        isClickable = isClickable,
                                        isEditable = isEditable,
                                        isPassword = isSensitive,
                                        role = role,
                                        stateTags = stateTags,
                                        xp = xp,
                                        yp = yp
                                    )
                                )
                            }
                        }
                    }

                    val remaining = visitCap - (visited + queue.size)
                    enqueueChildren(node, expectedWindowId, remaining, queue)
                } catch (_: RuntimeException) {
                    continue
                }
            }
        } finally {
            queue.forEach { if (it !== root) toRecycle[it] = true }
            toRecycle.keys.forEach { it.recycleSafely() }
            root.recycleSafely()
        }

        val sortedEntries = entries.sortedWith(compareBy({ it.bounds.top / 24 }, { it.bounds.left }))
        val lines = ArrayList<String>(sortedEntries.size)
        sortedEntries.forEachIndexed { idx, entry ->
            val nodeId = idx + 1
            lastSnapshot[nodeId] = SnapshotNode(
                id = nodeId,
                label = entry.label,
                bounds = entry.bounds,
                isClickable = entry.isClickable,
                isEditable = entry.isEditable,
                isPassword = entry.isPassword
            )
            val metaParts = buildList {
                add(entry.role)
                addAll(entry.stateTags)
            }
            val metaStr = "(${metaParts.joinToString(",")})"
            val labelPart = if (entry.label.isNotEmpty()) "\"${entry.label}\"" else "<control>"
            lines.add("[$nodeId] $labelPart $metaStr @${entry.xp},${entry.yp}")
        }

        Log.d(TAG, "Captured ${lines.size} items from $pkg (visited $visited)")
        val summary = if (lines.isEmpty()) {
            "App: $pkg\n(No labeled controls found — try WAIT once, SCROLL_DOWN, TAP_COORDS, or BACK.)"
        } else {
            buildString {
                append("App: ").append(pkg.ifBlank { "unknown" }).append('\n')
                append(lines.joinToString("\n"))
            }
        }
        return ScreenReadResult(
            packageName = pkg,
            nodeCount = lines.size,
            isOwnApp = isOwnApp,
            summary = summary
        )
    }

    fun labelForSnapshotId(targetId: Int): String? =
        lastSnapshot[targetId]?.label?.takeIf { it.isNotBlank() }

    private fun roleTag(node: AccessibilityNodeInfo): String {
        val cls = try {
            node.className?.toString().orEmpty().lowercase()
        } catch (_: RuntimeException) {
            ""
        }
        return when {
            node.isEditable || cls.contains("edittext") || cls.contains("autocomplete") -> "input"
            cls.contains("switch") || cls.contains("toggle") -> "switch"
            node.isCheckable || cls.contains("checkbox") || cls.contains("radiobutton") -> "check"
            cls.contains("tab") -> "tab"
            node.isClickable || cls.contains("button") -> "btn"
            cls.contains("image") -> "img"
            node.isScrollable || cls.contains("recyclerview") || cls.contains("listview") || cls.contains("scrollview") -> "list"
            else -> "txt"
        }
    }

    suspend fun tapNodeById(
        targetId: Int,
        maxNodes: Int = 90,
        maskPasswords: Boolean = true
    ): Boolean {
        val snap = lastSnapshot[targetId]
        Log.d(TAG, "tapNodeById($targetId) -> snap=${snap?.label} @${snap?.bounds}")
        if (snap == null) return false

        // 1. Tap the exact live node matching this snapshot ID's bounds/label
        val liveNode = findNodeBySnapshotId(targetId, maxNodes, maskPasswords)
        if (liveNode != null) {
            val clicked = try {
                clickSelfOrAncestor(liveNode)
            } catch (_: IllegalStateException) {
                false
            } finally {
                liveNode.recycleSafely()
            }
            if (clicked) return true
        }

        // 2. Tap directly at cached screen-center bounds using a real touch gesture (Compose/WebView safe)
        if (!snap.bounds.isEmpty) {
            val gestured = dispatchTap(snap.bounds.centerX().toFloat(), snap.bounds.centerY().toFloat())
            if (gestured) return true
        }

        // 3. Last resort only: match by label text
        if (snap.label.isNotEmpty() && !snap.isPassword && !snap.label.startsWith("[masked")) {
            return tapNodeByText(snap.label)
        }
        return false
    }

    suspend fun tapNodeByText(query: String): Boolean {
        val target = query.trim()
        if (target.isEmpty()) return false
        val root = obtainFreshRoot(preferExternalApp = true) ?: return false
        val expectedWindowId = safeWindowId(root)
        if (expectedWindowId == -1) {
            root.recycleSafely()
            return false
        }
        var clicked = false
        var fallbackBounds: Rect? = null
        val matches = try {
            root.findAccessibilityNodeInfosByText(target)
        } catch (_: RuntimeException) {
            emptyList()
        }

        try {
            for (node in matches) {
                if (node == null || !isNodeUsable(node, expectedWindowId)) continue
                try {
                    if (!node.isVisibleToUser) continue
                    if (clickSelfOrAncestor(node)) {
                        clicked = true
                        break
                    } else if (fallbackBounds == null) {
                        val r = Rect()
                        node.getBoundsInScreen(r)
                        if (!r.isEmpty) fallbackBounds = r
                    }
                } catch (_: RuntimeException) {
                    continue
                }
            }
        } finally {
            matches.forEach { if (it != null && it !== root) it.recycleSafely() }
            root.recycleSafely()
        }

        if (clicked) return true
        return fallbackBounds?.let { dispatchTap(it.centerX().toFloat(), it.centerY().toFloat()) } ?: false
    }

    suspend fun tapByPercent(xPercent: Int, yPercent: Int): Boolean {
        val dm = resources.displayMetrics
        val x = (dm.widthPixels * xPercent.coerceIn(1, 99)) / 100f
        val y = (dm.heightPixels * yPercent.coerceIn(1, 99)) / 100f
        Log.d(TAG, "tapByPercent($xPercent%, $yPercent%) -> ($x, $y)")
        return dispatchTap(x, y)
    }

    suspend fun typeText(
        targetId: Int,
        text: String,
        submitAfter: Boolean = false,
        maxNodes: Int = 90,
        maskPasswords: Boolean = true
    ): TypeResult {
        val snap = lastSnapshot[targetId]
        // First tap the target exact node/bounds if provided so fake search bars open their real EditText
        if (snap != null && !snap.isEditable) {
            tapNodeById(targetId, maxNodes, maskPasswords)
            delay(550L)
        }

        var targetNode = if (snap?.isEditable == true) {
            findNodeBySnapshotId(targetId, maxNodes, maskPasswords)
        } else {
            null
        }
        if (targetNode == null) {
            targetNode = findEditableNode(maskPasswords)
        }
        if (targetNode == null) {
            delay(350L)
            targetNode = findEditableNode(maskPasswords)
        }
        val node = targetNode ?: return TypeResult(typed = false, submitted = false)

        return try {
            if (maskPasswords && node.isPassword) return TypeResult(typed = false, submitted = false)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (node.isClickable) node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(150L)

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

            val submitted = if (ok && submitAfter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                delay(220L)
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } else {
                false
            }
            TypeResult(typed = ok, submitted = submitted)
        } catch (_: IllegalStateException) {
            TypeResult(typed = false, submitted = false)
        } finally {
            node.recycleSafely()
        }
    }

    fun pressImeEnter(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val root = obtainFreshRoot(preferExternalApp = true) ?: return false
        var focused: AccessibilityNodeInfo? = null
        return try {
            focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            focused?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) ?: false
        } catch (_: IllegalStateException) {
            false
        } finally {
            if (focused !== root) focused?.recycleSafely()
            root.recycleSafely()
        }
    }

    suspend fun scrollActiveScreen(forward: Boolean): Boolean {
        val root = obtainFreshRoot(preferExternalApp = true) ?: return false
        val expectedWindowId = safeWindowId(root)
        if (expectedWindowId == -1) {
            root.recycleSafely()
            return false
        }
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val toRecycle = IdentityHashMap<AccessibilityNodeInfo, Boolean>()
        queue.add(root)
        var visited = 0
        var scrolled = false

        try {
            while (queue.isNotEmpty() && visited < 120) {
                val node = queue.removeFirst()
                if (node !== root) toRecycle[node] = true
                if (!isNodeUsable(node, expectedWindowId)) continue
                visited++
                try {
                    if (node.isScrollable) {
                        scrolled = node.performAction(action)
                        if (scrolled) break
                    }
                    val remaining = 120 - (visited + queue.size)
                    enqueueChildren(node, expectedWindowId, remaining, queue)
                } catch (_: RuntimeException) {
                    continue
                }
            }
        } finally {
            queue.forEach { if (it !== root) toRecycle[it] = true }
            toRecycle.keys.forEach { it.recycleSafely() }
            root.recycleSafely()
        }

        if (scrolled) return true

        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val startY = dm.heightPixels * if (forward) 0.72f else 0.30f
        val endY = dm.heightPixels * if (forward) 0.28f else 0.72f
        return dispatchSwipe(cx, startY, cx, endY, durationMs = 280L)
    }

    suspend fun swipeHorizontal(toLeft: Boolean): Boolean {
        val dm = resources.displayMetrics
        val cy = dm.heightPixels * 0.5f
        val startX = dm.widthPixels * if (toLeft) 0.80f else 0.20f
        val endX = dm.widthPixels * if (toLeft) 0.20f else 0.80f
        return dispatchSwipe(startX, cy, endX, cy, durationMs = 260L)
    }

    fun runGlobal(action: Int): Boolean = performGlobalAction(action)

    private fun nodeMatchesLabel(node: AccessibilityNodeInfo, expectedLabel: String): Boolean {
        if (expectedLabel.isEmpty() || expectedLabel.startsWith("[masked")) return true
        val candidate = when {
            !node.text.isNullOrBlank() -> node.text.toString().trim()
            !node.contentDescription.isNullOrBlank() -> node.contentDescription.toString().trim()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !node.hintText.isNullOrBlank() ->
                node.hintText.toString().trim()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !node.tooltipText.isNullOrBlank() ->
                node.tooltipText.toString().trim()
            else -> ""
        }.replace("\n", " ").take(72)
        return candidate == expectedLabel || candidate.contains(expectedLabel, ignoreCase = true)
    }

    private fun findNodeBySnapshotId(
        targetId: Int,
        maxItems: Int,
        maskPasswords: Boolean
    ): AccessibilityNodeInfo? {
        val snap = lastSnapshot[targetId] ?: return null
        val root = obtainFreshRoot(preferExternalApp = true) ?: return null
        val expectedWindowId = safeWindowId(root)
        if (expectedWindowId == -1) {
            root.recycleSafely()
            return null
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val toRecycle = IdentityHashMap<AccessibilityNodeInfo, Boolean>()
        var exactMatch: AccessibilityNodeInfo? = null
        var nearMatch: AccessibilityNodeInfo? = null
        val visitCap = maxOf(450, maxItems * 5)

        queue.add(root)
        var visited = 0
        try {
            while (queue.isNotEmpty() && visited < visitCap) {
                val node = queue.removeFirst()
                if (node !== root) toRecycle[node] = true
                if (!isNodeUsable(node, expectedWindowId)) continue
                visited++
                try {
                    if (node.isVisibleToUser && (!maskPasswords || !node.isPassword)) {
                        val b = Rect()
                        node.getBoundsInScreen(b)
                        val labelOk = nodeMatchesLabel(node, snap.label)
                        if (b == snap.bounds && labelOk) {
                            exactMatch = node
                            break
                        }
                        if (nearMatch == null &&
                            !b.isEmpty &&
                            snap.label.isNotEmpty() &&
                            labelOk &&
                            abs(b.centerX() - snap.bounds.centerX()) <= 28 &&
                            abs(b.centerY() - snap.bounds.centerY()) <= 28
                        ) {
                            nearMatch = node
                        }
                    }
                    val remaining = visitCap - (visited + queue.size)
                    enqueueChildren(node, expectedWindowId, remaining, queue)
                } catch (_: RuntimeException) {
                    continue
                }
            }
        } finally {
            val winner = exactMatch ?: nearMatch
            queue.forEach { if (it !== root) toRecycle[it] = true }
            toRecycle.keys.forEach { if (it !== winner) it.recycleSafely() }
            if (winner !== root) root.recycleSafely()
        }
        return exactMatch ?: nearMatch
    }

    /**
     * Captures a downscaled software Bitmap screenshot on Android 11+ (API 30+) for
     * vision-capable AI models when the accessibility tree is sparse or stuck.
     * Safely returns null on older APIs, errors, or timeouts.
     */
    suspend fun takeScreenshotCompat(maxDim: Int = 720): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return withTimeoutOrNull(800L) {
            suspendCancellableCoroutine<Bitmap?> { cont ->
                try {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                var software: Bitmap? = null
                                val hwBuffer = screenshot.hardwareBuffer
                                try {
                                    val wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    if (wrapped != null) {
                                        val copy = try {
                                            wrapped.copy(Bitmap.Config.ARGB_8888, false)
                                        } finally {
                                            wrapped.recycle()
                                        }
                                        if (copy != null) {
                                            val longest = max(copy.width, copy.height)
                                            software = if (longest > maxDim) {
                                                val scale = maxDim.toFloat() / longest.toFloat()
                                                val targetW = (copy.width * scale).roundToInt().coerceAtLeast(1)
                                                val targetH = (copy.height * scale).roundToInt().coerceAtLeast(1)
                                                Bitmap.createScaledBitmap(copy, targetW, targetH, true).also {
                                                    if (it !== copy) copy.recycle()
                                                }
                                            } else {
                                                copy
                                            }
                                        }
                                    }
                                } catch (t: Throwable) {
                                    Log.w(TAG, "Screenshot conversion failed: ${t.message}")
                                    software?.recycle()
                                    software = null
                                } finally {
                                    try {
                                        hwBuffer.close()
                                    } catch (_: Throwable) {
                                    }
                                }
                                if (cont.isActive) cont.resume(software) else software?.recycle()
                            }

                            override fun onFailure(errorCode: Int) {
                                Log.w(TAG, "takeScreenshot failed with code $errorCode")
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "takeScreenshot threw: ${t.message}")
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun findEditableNode(maskPasswords: Boolean): AccessibilityNodeInfo? {
        val root = obtainFreshRoot(preferExternalApp = true) ?: return null
        val expectedWindowId = safeWindowId(root)
        if (expectedWindowId == -1) {
            root.recycleSafely()
            return null
        }
        val focused = try {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: RuntimeException) {
            null
        }
        if (focused != null) {
            val usable = try {
                isNodeUsable(focused, expectedWindowId) && focused.isEditable && !(maskPasswords && focused.isPassword)
            } catch (_: RuntimeException) {
                false
            }
            if (usable) {
                if (focused !== root) root.recycleSafely()
                return focused
            }
            if (focused !== root) focused.recycleSafely()
        }

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val toRecycle = IdentityHashMap<AccessibilityNodeInfo, Boolean>()
        var matched: AccessibilityNodeInfo? = null
        queue.add(root)
        var visited = 0

        try {
            while (queue.isNotEmpty() && visited < 180) {
                val node = queue.removeFirst()
                if (node !== root) toRecycle[node] = true
                if (!isNodeUsable(node, expectedWindowId)) continue
                visited++
                try {
                    if (node.isVisibleToUser && node.isEditable && !(maskPasswords && node.isPassword)) {
                        matched = node
                        break
                    }
                    val remaining = 180 - (visited + queue.size)
                    enqueueChildren(node, expectedWindowId, remaining, queue)
                } catch (_: RuntimeException) {
                    continue
                }
            }
        } finally {
            queue.forEach { if (it !== root) toRecycle[it] = true }
            toRecycle.keys.forEach { if (it !== matched) it.recycleSafely() }
            if (matched !== root) root.recycleSafely()
        }
        return matched
    }

    private fun clickSelfOrAncestor(node: AccessibilityNodeInfo): Boolean {
        val nodeUsable = try {
            node.windowId != -1
        } catch (_: RuntimeException) {
            return false
        }
        if (!nodeUsable) return false
        try {
            if (node.isClickable) {
                return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        } catch (_: RuntimeException) {
            return false
        }
        var parent: AccessibilityNodeInfo? = try {
            node.parent
        } catch (_: RuntimeException) {
            null
        }
        var depth = 0
        try {
            while (parent != null && depth < 4) {
                val p = parent
                val clicked = try {
                    if (p.windowId != -1 && p.isClickable) {
                        p.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    } else {
                        false
                    }
                } catch (_: RuntimeException) {
                    return false
                }
                if (clicked) return true
                val next = try {
                    if (p.windowId != -1) p.parent else null
                } catch (_: RuntimeException) {
                    null
                }
                parent = next
                p.recycleSafely()
                depth++
            }
        } finally {
            parent?.recycleSafely()
        }
        return false
    }

    private suspend fun dispatchTap(x: Float, y: Float): Boolean =
        dispatchSwipe(x, y, x, y, durationMs = 75L)

    private suspend fun dispatchSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply {
            moveTo(startX, startY)
            if (startX != endX || startY != endY) lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val accepted = try {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
        } catch (_: RuntimeException) {
            false
        }
        if (!accepted && cont.isActive) cont.resume(false)
    }

    @Suppress("DEPRECATION")
    private fun AccessibilityNodeInfo.recycleSafely() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                recycle()
            } catch (_: IllegalStateException) {
            }
        }
    }

    data class ScreenReadResult(
        val packageName: String,
        val nodeCount: Int,
        val isOwnApp: Boolean = false,
        val summary: String
    )

    data class TypeResult(
        val typed: Boolean,
        val submitted: Boolean
    )

    companion object {
        private var instanceRef: WeakReference<SkimAccessibilityService>? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _activePackage = MutableStateFlow("")
        val activePackage: StateFlow<String> = _activePackage.asStateFlow()

        fun instance(): SkimAccessibilityService? = instanceRef?.get()

        fun isEnabledInSettings(context: Context): Boolean {
            val expected = ComponentName(context, SkimAccessibilityService::class.java)
            val enabled = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            }.getOrNull() ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            while (splitter.hasNext()) {
                val component = ComponentName.unflattenFromString(splitter.next())
                if (component == expected) return true
            }
            return false
        }
    }
}
