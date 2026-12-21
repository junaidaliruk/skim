package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ai.AiModelProfile
import com.example.ai.AiProfileSerializer
import com.example.ai.ApiKeyVault
import com.example.ai.BUILTIN_DEEP_PROFILE
import com.example.ai.BUILTIN_FAST_PROFILE
import com.example.ai.BUILTIN_PROFILES
import com.example.ui.AiMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.skimDataStore by preferencesDataStore(name = "skim_settings")

data class SkimSettings(
    val aiMode: AiMode = AiMode.DEEP,
    val activeProfileId: String = BUILTIN_DEEP_PROFILE.id,
    val fallbackProfileId: String = BUILTIN_FAST_PROFILE.id,
    val customProfiles: List<AiModelProfile> = emptyList(),
    val liteMode: Boolean = true,
    val speakReplies: Boolean = false,
    val maskPasswords: Boolean = true,
    val maxScreenNodes: Int = 90,
    val alwaysListenInBg: Boolean = true
) {
    val allProfiles: List<AiModelProfile>
        get() = BUILTIN_PROFILES + customProfiles

    val activeProfile: AiModelProfile
        get() = allProfiles.firstOrNull { it.id == activeProfileId }
            ?: if (aiMode == AiMode.DEEP) BUILTIN_DEEP_PROFILE else BUILTIN_FAST_PROFILE

    val fallbackProfile: AiModelProfile?
        get() = if (fallbackProfileId.isBlank()) null
        else allProfiles.firstOrNull { it.id == fallbackProfileId && it.id != activeProfile.id }
}

class SkimPreferences(private val context: Context) {
    private val keyVault = ApiKeyVault(context)

    private object Keys {
        val AI_MODE = stringPreferencesKey("ai_mode")
        val ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
        val FALLBACK_PROFILE_ID = stringPreferencesKey("fallback_profile_id")
        val CUSTOM_PROFILES_JSON = stringPreferencesKey("custom_profiles_json")
        val LITE_MODE = booleanPreferencesKey("lite_mode")
        val SPEAK_REPLIES = booleanPreferencesKey("speak_replies")
        val MASK_PASSWORDS = booleanPreferencesKey("mask_passwords")
        val MAX_SCREEN_NODES = intPreferencesKey("max_screen_nodes")
        val ALWAYS_LISTEN_BG = booleanPreferencesKey("always_listen_bg")
    }

    val settingsFlow: Flow<SkimSettings> = context.skimDataStore.data.map { prefs ->
        val rawMode = prefs[Keys.AI_MODE]
        val mode = AiMode.entries.firstOrNull { it.name == rawMode } ?: AiMode.DEEP
        val decoded = AiProfileSerializer.decode(prefs[Keys.CUSTOM_PROFILES_JSON]).map { p ->
            p.copy(hasApiKey = keyVault.hasKey(p.id))
        }
        val defaultProfileId = if (mode == AiMode.DEEP) BUILTIN_DEEP_PROFILE.id else BUILTIN_FAST_PROFILE.id
        val storedActive = prefs[Keys.ACTIVE_PROFILE_ID].orEmpty().ifBlank { defaultProfileId }
        val storedFallback = prefs[Keys.FALLBACK_PROFILE_ID]
        val effectiveFallback = if (storedFallback == null) {
            if (storedActive == BUILTIN_FAST_PROFILE.id) BUILTIN_DEEP_PROFILE.id else BUILTIN_FAST_PROFILE.id
        } else {
            storedFallback
        }
        SkimSettings(
            aiMode = mode,
            activeProfileId = storedActive,
            fallbackProfileId = effectiveFallback,
            customProfiles = decoded,
            liteMode = prefs[Keys.LITE_MODE] ?: true,
            speakReplies = prefs[Keys.SPEAK_REPLIES] ?: false,
            maskPasswords = prefs[Keys.MASK_PASSWORDS] ?: true,
            maxScreenNodes = (prefs[Keys.MAX_SCREEN_NODES] ?: 90).coerceIn(40, 120),
            alwaysListenInBg = prefs[Keys.ALWAYS_LISTEN_BG] ?: true
        )
    }

    fun getApiKey(profileId: String): String = keyVault.getKey(profileId)

    suspend fun saveCustomProfile(profile: AiModelProfile, apiKey: String?, setAsActive: Boolean = false): Boolean {
        val keySaved = if (apiKey != null) keyVault.saveKey(profile.id, apiKey) else true
        val savedProfile = profile.copy(hasApiKey = keyVault.hasKey(profile.id))
        context.skimDataStore.edit { prefs ->
            val current = AiProfileSerializer.decode(prefs[Keys.CUSTOM_PROFILES_JSON])
            val updated = current.filterNot { it.id == savedProfile.id } + savedProfile
            prefs[Keys.CUSTOM_PROFILES_JSON] = AiProfileSerializer.encode(updated)
            if (setAsActive) {
                prefs[Keys.ACTIVE_PROFILE_ID] = savedProfile.id
            }
        }
        return keySaved
    }

    suspend fun deleteCustomProfile(profileId: String) {
        keyVault.deleteKey(profileId)
        context.skimDataStore.edit { prefs ->
            val current = AiProfileSerializer.decode(prefs[Keys.CUSTOM_PROFILES_JSON])
            val updated = current.filterNot { it.id == profileId }
            prefs[Keys.CUSTOM_PROFILES_JSON] = AiProfileSerializer.encode(updated)
            if (prefs[Keys.ACTIVE_PROFILE_ID] == profileId) {
                prefs[Keys.ACTIVE_PROFILE_ID] = BUILTIN_FAST_PROFILE.id
            }
            if (prefs[Keys.FALLBACK_PROFILE_ID] == profileId) {
                prefs[Keys.FALLBACK_PROFILE_ID] = ""
            }
        }
    }

    suspend fun setActiveProfileId(profileId: String) {
        context.skimDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_PROFILE_ID] = profileId
            when (profileId) {
                BUILTIN_FAST_PROFILE.id -> prefs[Keys.AI_MODE] = AiMode.FAST.name
                BUILTIN_DEEP_PROFILE.id -> prefs[Keys.AI_MODE] = AiMode.DEEP.name
            }
        }
    }

    suspend fun setFallbackProfileId(profileId: String) {
        context.skimDataStore.edit { it[Keys.FALLBACK_PROFILE_ID] = profileId }
    }

    suspend fun setAiMode(mode: AiMode) {
        context.skimDataStore.edit {
            it[Keys.AI_MODE] = mode.name
            it[Keys.ACTIVE_PROFILE_ID] = if (mode == AiMode.DEEP) BUILTIN_DEEP_PROFILE.id else BUILTIN_FAST_PROFILE.id
        }
    }

    suspend fun setLiteMode(enabled: Boolean) {
        context.skimDataStore.edit { it[Keys.LITE_MODE] = enabled }
    }

    suspend fun setSpeakReplies(enabled: Boolean) {
        context.skimDataStore.edit { it[Keys.SPEAK_REPLIES] = enabled }
    }

    suspend fun setMaskPasswords(enabled: Boolean) {
        context.skimDataStore.edit { it[Keys.MASK_PASSWORDS] = enabled }
    }

    suspend fun setMaxScreenNodes(limit: Int) {
        context.skimDataStore.edit { it[Keys.MAX_SCREEN_NODES] = limit.coerceIn(40, 120) }
    }

    suspend fun setAlwaysListenInBg(enabled: Boolean) {
        context.skimDataStore.edit { it[Keys.ALWAYS_LISTEN_BG] = enabled }
    }
}
