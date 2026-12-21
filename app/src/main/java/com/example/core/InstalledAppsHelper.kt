package com.example.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.Locale

data class LaunchableApp(
    val label: String,
    val packageName: String
)

/**
 * Play-Policy compliant helper that lists only MAIN/LAUNCHER apps declared via <queries>.
 * Cached lightly in memory so the autonomous agent can open any installed app by name or package.
 */
class InstalledAppsHelper(private val context: Context) {

    @Volatile
    private var cachedApps: List<LaunchableApp> = emptyList()
    @Volatile
    private var cachedAtMs: Long = 0L

    fun getLaunchableApps(forceRefresh: Boolean = false): List<LaunchableApp> {
        val fresh = System.currentTimeMillis() - cachedAtMs < 60_000L
        if (!forceRefresh && cachedApps.isNotEmpty() && fresh) return cachedApps
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        val selfPkg = context.packageName
        val list = resolved
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == selfPkg) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isEmpty()) null else LaunchableApp(label = label, packageName = pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
        cachedApps = list
        cachedAtMs = System.currentTimeMillis()
        return list
    }

    fun compactAppCatalog(limit: Int = 80): String {
        val apps = getLaunchableApps()
        return apps.take(limit).joinToString(", ") { "${it.label} (${it.packageName})" }
    }

    fun launchApp(queryOrPackage: String): Pair<Boolean, String> {
        val clean = queryOrPackage.trim()
        if (clean.isEmpty()) return false to "Empty app name."
        val pm = context.packageManager

        // 1. Direct package launch
        pm.getLaunchIntentForPackage(clean)?.let { direct ->
            direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching {
                context.startActivity(direct)
                true to "Opened $clean."
            }.getOrElse { false to "Couldn't launch $clean." }
        }

        // 2. Exact / contains label match
        val qLower = clean.lowercase(Locale.ROOT)
        val apps = getLaunchableApps()
        val match = apps.firstOrNull { it.label.lowercase(Locale.ROOT) == qLower }
            ?: apps.firstOrNull { it.label.lowercase(Locale.ROOT).startsWith(qLower) }
            ?: apps.firstOrNull { it.label.lowercase(Locale.ROOT).contains(qLower) }
            ?: apps.firstOrNull { it.packageName.lowercase(Locale.ROOT).contains(qLower) }
            ?: return false to "No installed app matched \"$clean\"."

        val intent = pm.getLaunchIntentForPackage(match.packageName)
            ?: return false to "${match.label} cannot be launched."
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true to "Opened ${match.label}."
        }.getOrElse { false to "Couldn't open ${match.label}." }
    }
}
