package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AiProviderConfig
import com.example.data.ModelPresets
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ProviderConfigDialog(
    initialProvider: AiProviderConfig?,
    onDismiss: () -> Unit,
    onSave: (AiProviderConfig) -> Unit
) {
    var name by remember(initialProvider) { mutableStateOf(initialProvider?.name.orEmpty()) }
    var baseUrl by remember(initialProvider) { mutableStateOf(initialProvider?.baseUrl.orEmpty()) }
    var apiKey by remember(initialProvider) { mutableStateOf(initialProvider?.apiKey.orEmpty()) }
    var modelId by remember(initialProvider) { mutableStateOf(initialProvider?.modelId.orEmpty()) }
    var supportsVision by remember(initialProvider) { mutableStateOf(initialProvider?.supportsVision ?: false) }
    var showApiKey by remember { mutableStateOf(false) }
    var presetDropdownExpanded by remember { mutableStateOf(false) }

    val availablePresets = remember(name, baseUrl) {
        ModelPresets.presetsForProvider(name, baseUrl)
    }

    val canSave = name.isNotBlank() && baseUrl.isNotBlank() && modelId.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(18.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(
                    if (initialProvider == null) R.string.dialog_add_provider_title
                    else R.string.dialog_edit_provider_title
                ),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (initialProvider == null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        AssistChip(
                            onClick = {
                                name = "Groq"
                                baseUrl = "https://api.groq.com/openai/v1"
                                modelId = ModelPresets.GROQ_MODELS.first()
                                supportsVision = false
                            },
                            label = { Text("Groq") }
                        )
                        AssistChip(
                            onClick = {
                                name = "OpenRouter"
                                baseUrl = "https://openrouter.ai/api/v1"
                                modelId = ModelPresets.OPENROUTER_MODELS.first()
                                supportsVision = true
                            },
                            label = { Text("OpenRouter") }
                        )
                        AssistChip(
                            onClick = {
                                name = "NVIDIA NIM"
                                baseUrl = "https://integrate.api.nvidia.com/v1"
                                modelId = ModelPresets.NVIDIA_NIM_MODELS.first()
                                supportsVision = false
                            },
                            label = { Text("NVIDIA NIM") }
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.field_provider_name)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_name_input")
                )

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text(stringResource(R.string.field_base_url)) },
                    placeholder = { Text("https://api.groq.com/openai/v1") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_url_input")
                )

                // Preset Model Dropdown (when provider has built-in presets)
                if (availablePresets.isNotEmpty()) {
                    ExposedDropdownMenuBox(
                        expanded = presetDropdownExpanded,
                        onExpandedChange = { presetDropdownExpanded = !presetDropdownExpanded }
                    ) {
                        OutlinedTextField(
                            value = if (modelId in availablePresets) modelId else "Custom Model",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.field_preset_model)) },
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetDropdownExpanded)
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth()
                                .testTag("provider_model_preset_dropdown")
                        )

                        ExposedDropdownMenu(
                            expanded = presetDropdownExpanded,
                            onDismissRequest = { presetDropdownExpanded = false }
                        ) {
                            availablePresets.forEach { presetModel ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = presetModel,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    },
                                    onClick = {
                                        modelId = presetModel
                                        presetDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                // Editable Custom Model ID text field (always editable for any model)
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text(stringResource(R.string.field_model_id)) },
                    placeholder = { Text("openai/gpt-oss-120b") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_model_input")
                )

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text(stringResource(R.string.field_api_key)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = stringResource(R.string.cd_toggle_password)
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_key_input")
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.field_supports_vision),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = supportsVision,
                        onCheckedChange = { supportsVision = it },
                        modifier = Modifier.testTag("provider_vision_switch")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    onSave(
                        AiProviderConfig(
                            id = initialProvider?.id ?: UUID.randomUUID().toString(),
                            name = name.trim(),
                            baseUrl = baseUrl.trim().trimEnd('/'),
                            apiKey = apiKey.trim(),
                            modelId = modelId.trim(),
                            supportsVision = supportsVision,
                            enabled = initialProvider?.enabled ?: true,
                            isPreset = initialProvider?.isPreset ?: false
                        )
                    )
                },
                modifier = Modifier.testTag("save_provider_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
