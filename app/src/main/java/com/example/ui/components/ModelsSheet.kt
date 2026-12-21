package com.example.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.AiModelProfile
import com.example.ai.AiProviderKind
import com.example.ai.PROVIDER_PRESETS
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsBottomSheet(
    allProfiles: List<AiModelProfile>,
    activeProfileId: String,
    fallbackProfileId: String,
    aiHealthStatus: String?,
    aiHealthOk: Boolean?,
    aiTestRunning: Boolean,
    getSavedApiKey: (String) -> String,
    onSelectActive: (String) -> Unit,
    onSelectFallback: (String) -> Unit,
    onSaveProfile: (AiModelProfile, String?, Boolean) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onTestProfile: (AiModelProfile, String?) -> Unit,
    onFetchModels: suspend (AiModelProfile, String) -> Result<List<String>>,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editingProfile by remember { mutableStateOf<AiModelProfile?>(null) }
    var isCreatingNew by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        if (isCreatingNew || editingProfile != null) {
            ModelProfileEditor(
                initial = editingProfile,
                existingKey = editingProfile?.let { getSavedApiKey(it.id) }.orEmpty(),
                aiHealthStatus = aiHealthStatus,
                aiHealthOk = aiHealthOk,
                aiTestRunning = aiTestRunning,
                onTest = { draft, key -> onTestProfile(draft, key.ifBlank { null }) },
                onFetchModels = onFetchModels,
                onSave = { draft, key ->
                    onSaveProfile(draft, key, true)
                    editingProfile = null
                    isCreatingNew = false
                },
                onCancel = {
                    editingProfile = null
                    isCreatingNew = false
                }
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Models & API Keys", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            "Keys are encrypted on this phone only",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = { isCreatingNew = true },
                        modifier = Modifier.testTag("add_custom_model_button")
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Add")
                    }
                }

                aiHealthStatus?.let { status ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = when (aiHealthOk) {
                            true -> MaterialTheme.colorScheme.primaryContainer
                            false -> MaterialTheme.colorScheme.errorContainer
                            null -> MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            color = when (aiHealthOk) {
                                true -> MaterialTheme.colorScheme.onPrimaryContainer
                                false -> MaterialTheme.colorScheme.onErrorContainer
                                null -> MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                allProfiles.forEach { profile ->
                    val isActive = profile.id == activeProfileId
                    Surface(
                        onClick = { onSelectActive(profile.id) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (isActive) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth().testTag("profile_row_${profile.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = profile.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                    )
                                    if (isActive) {
                                        Icon(
                                            Icons.Outlined.Check,
                                            contentDescription = "Active",
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "${profile.kind.label} · ${profile.modelId.ifBlank { "no model" }}" +
                                        if (profile.hasApiKey) " · Key saved" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!profile.isBuiltIn) {
                                IconButton(
                                    onClick = { editingProfile = profile },
                                    modifier = Modifier.testTag("edit_profile_${profile.id}")
                                ) {
                                    Icon(Icons.Outlined.Edit, contentDescription = "Edit", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = { onDeleteProfile(profile.id) },
                                    modifier = Modifier.testTag("delete_profile_${profile.id}")
                                ) {
                                    Icon(ImageVector.vectorResource(R.drawable.ic_delete_outline), contentDescription = "Delete", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text("Fallback Model", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = fallbackProfileId.isBlank(),
                        onClick = { onSelectFallback("") },
                        label = { Text("None") }
                    )
                    allProfiles.filter { it.id != activeProfileId }.forEach { profile ->
                        FilterChip(
                            selected = fallbackProfileId == profile.id,
                            onClick = { onSelectFallback(profile.id) },
                            label = { Text(profile.name) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelProfileEditor(
    initial: AiModelProfile?,
    existingKey: String,
    aiHealthStatus: String?,
    aiHealthOk: Boolean?,
    aiTestRunning: Boolean,
    onTest: (AiModelProfile, String) -> Unit,
    onFetchModels: suspend (AiModelProfile, String) -> Result<List<String>>,
    onSave: (AiModelProfile, String) -> Unit,
    onCancel: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val profileId = remember(initial) { initial?.id ?: UUID.randomUUID().toString() }
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var kind by remember(initial) { mutableStateOf(initial?.kind ?: AiProviderKind.OPENAI_COMPAT) }
    var baseUrl by remember(initial) { mutableStateOf(initial?.baseUrl ?: kind.defaultBaseUrl) }
    var modelId by remember(initial) { mutableStateOf(initial?.modelId ?: kind.defaultModel) }
    var apiKey by remember(initial) { mutableStateOf(existingKey) }
    var requiresKey by remember(initial) {
        mutableStateOf(
            if (initial == null) {
                true
            } else {
                PROVIDER_PRESETS.firstOrNull {
                    it.baseUrl == initial.baseUrl && it.label == initial.name
                }?.requiresKey
                    ?: PROVIDER_PRESETS.firstOrNull { it.baseUrl == initial.baseUrl }?.requiresKey
                    ?: initial.kind.needsApiKey
            }
        )
    }
    var showKey by remember { mutableStateOf(false) }
    var headerName by remember(initial) { mutableStateOf(initial?.customHeaderName.orEmpty()) }
    var headerValue by remember(initial) { mutableStateOf(initial?.customHeaderValue.orEmpty()) }
    var temperature by remember(initial) { mutableFloatStateOf(initial?.temperature ?: 0.2f) }
    var maxTokensText by remember(initial) { mutableStateOf((initial?.maxTokens ?: 2048).toString()) }
    var timeoutText by remember(initial) { mutableStateOf((initial?.timeoutSec ?: 30).toString()) }
    var supportsVision by remember(initial) { mutableStateOf(initial?.supportsVision ?: true) }
    var showAdvanced by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var fetchMessage by remember { mutableStateOf<String?>(null) }
    var isFetching by remember { mutableStateOf(false) }

    fun buildDraft(): AiModelProfile = AiModelProfile(
        id = profileId,
        name = name.trim().ifBlank { kind.label },
        kind = kind,
        baseUrl = baseUrl.trim(),
        modelId = modelId.trim(),
        customHeaderName = headerName.trim(),
        customHeaderValue = headerValue.trim(),
        temperature = temperature,
        maxTokens = (maxTokensText.toIntOrNull() ?: 2048).coerceIn(128, 32768),
        timeoutSec = (timeoutText.toIntOrNull() ?: 30).coerceIn(5, 180),
        supportsVision = supportsVision,
        hasApiKey = apiKey.isNotBlank()
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            if (initial == null) "Add Custom Model" else "Edit Model",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface
        )

        if (initial == null) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PROVIDER_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = name == preset.label && baseUrl == preset.baseUrl,
                        onClick = {
                            name = preset.label
                            kind = preset.kind
                            baseUrl = preset.baseUrl
                            modelId = preset.defaultModel
                            headerName = preset.customHeaderName
                            headerValue = preset.customHeaderValue
                            requiresKey = preset.requiresKey
                            fetchedModels = emptyList()
                            fetchMessage = null
                        },
                        label = { Text(preset.label) }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AiProviderKind.entries.filterNot { it == AiProviderKind.BUILTIN }.forEach { option ->
                FilterChip(
                    selected = kind == option,
                    onClick = {
                        kind = option
                        requiresKey = option.needsApiKey
                        if (baseUrl.isBlank()) baseUrl = option.defaultBaseUrl
                    },
                    label = { Text(option.label) }
                )
            }
        }

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Display name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("model_name_input")
        )

        OutlinedTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it },
            label = { Text("Base URL") },
            placeholder = { Text(kind.defaultBaseUrl) },
            supportingText = if (baseUrl.contains("11434") || baseUrl.trim().startsWith("http://", ignoreCase = true)) {
                {
                    Text(
                        "Use HTTPS or a tunnel — Android blocks plain http:// by default.",
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            } else null,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("model_base_url_input")
        )

        val keyMissingWarning = requiresKey && apiKey.isBlank()
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text(if (requiresKey) "API Key" else "API Key (optional for local)") },
            supportingText = if (keyMissingWarning) {
                {
                    Text(
                        "API key required for this cloud provider.",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            } else null,
            isError = keyMissingWarning,
            singleLine = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(
                        ImageVector.vectorResource(if (showKey) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                        contentDescription = if (showKey) "Hide key" else "Show key"
                    )
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("model_api_key_input")
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = modelId,
                onValueChange = { modelId = it },
                label = { Text("Model ID") },
                placeholder = { Text(kind.defaultModel) },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("model_id_input")
            )
            if (kind.supportsModelFetch) {
                OutlinedButton(
                    enabled = !isFetching && baseUrl.isNotBlank(),
                    onClick = {
                        isFetching = true
                        fetchMessage = null
                        scope.launch {
                            onFetchModels(buildDraft(), apiKey)
                                .onSuccess { list ->
                                    fetchedModels = list
                                    fetchMessage = if (list.isEmpty()) "No models returned." else "Found ${list.size} models — tap to pick."
                                }
                                .onFailure { err ->
                                    fetchMessage = err.localizedMessage ?: "Couldn't fetch models."
                                }
                            isFetching = false
                        }
                    },
                    modifier = Modifier.testTag("fetch_models_button")
                ) {
                    Text(if (isFetching) "…" else "Fetch")
                }
            }
        }

        fetchMessage?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (fetchedModels.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                fetchedModels.take(30).forEach { id ->
                    FilterChip(
                        selected = modelId == id,
                        onClick = { modelId = id },
                        label = { Text(id, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Supports images (vision)", style = MaterialTheme.typography.bodyMedium)
            Switch(checked = supportsVision, onCheckedChange = { supportsVision = it })
        }

        OutlinedButton(
            onClick = { showAdvanced = !showAdvanced },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (showAdvanced) "Hide advanced settings" else "Advanced (headers, tokens, temp, timeout)")
        }

        if (showAdvanced) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Temperature", style = MaterialTheme.typography.bodySmall)
                    Text("%.2f".format(temperature), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = temperature,
                    onValueChange = { temperature = (it * 20).roundToInt() / 20f },
                    valueRange = 0f..1.5f
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxTokensText,
                        onValueChange = { maxTokensText = it.filter(Char::isDigit) },
                        label = { Text("Max tokens") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = timeoutText,
                        onValueChange = { timeoutText = it.filter(Char::isDigit) },
                        label = { Text("Timeout (s)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = headerName,
                    onValueChange = { headerName = it },
                    label = { Text("Custom header name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = headerValue,
                    onValueChange = { headerValue = it },
                    label = { Text("Custom header value (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        aiHealthStatus?.let { status ->
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = when (aiHealthOk) {
                    true -> MaterialTheme.colorScheme.primary
                    false -> MaterialTheme.colorScheme.error
                    null -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                Text("Cancel")
            }
            OutlinedButton(
                enabled = !aiTestRunning && modelId.isNotBlank() && baseUrl.isNotBlank(),
                onClick = { onTest(buildDraft(), apiKey) },
                modifier = Modifier.weight(1f).testTag("test_editor_model_button")
            ) {
                Text(if (aiTestRunning) "…" else "Test")
            }
            Button(
                enabled = modelId.isNotBlank() && baseUrl.isNotBlank(),
                onClick = { onSave(buildDraft(), apiKey) },
                modifier = Modifier.weight(1f).testTag("save_custom_model_button")
            ) {
                Text("Save")
            }
        }
    }
}
