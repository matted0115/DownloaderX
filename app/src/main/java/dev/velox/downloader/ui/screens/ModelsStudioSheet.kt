package dev.velox.downloader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.velox.downloader.data.model.CustomExtractorRules
import dev.velox.downloader.data.model.CustomModelEntity
import dev.velox.downloader.data.model.ModelConnectionTestResult
import dev.velox.downloader.data.model.ModelRole
import dev.velox.downloader.data.model.ModelSourceType
import dev.velox.downloader.ui.components.OneUiSurfaceCard
import dev.velox.downloader.ui.theme.VeloxColors
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val rulesSerializer = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsStudioSheet(
    models: List<CustomModelEntity>,
    testResults: Map<Long, ModelConnectionTestResult>,
    testingIds: Set<Long>,
    onSaveModel: (CustomModelEntity) -> Unit,
    onDeleteModel: (CustomModelEntity) -> Unit,
    onToggleEnabled: (CustomModelEntity, Boolean) -> Unit,
    onSetDefault: (CustomModelEntity) -> Unit,
    onTestModel: (CustomModelEntity) -> Unit,
    onExportJson: ((String) -> Unit) -> Unit,
    onImportJson: (String) -> Unit,
    onShowToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current

    var activeRole by remember { mutableStateOf(ModelRole.AI_ASSISTANT) }
    var selectedSourceFilter by remember { mutableStateOf<ModelSourceType?>(null) }
    var editingModel by remember { mutableStateOf<CustomModelEntity?>(null) }
    var isCreatingNew by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importInput by remember { mutableStateOf("") }

    val filteredModels = remember(models, activeRole, selectedSourceFilter) {
        models.filter { m ->
            m.role == activeRole && (selectedSourceFilter == null || m.sourceType == selectedSourceFilter)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = VeloxColors.ObsidianSurface,
        contentColor = VeloxColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(VeloxColors.VioletContainer)
                            .border(1.dp, VeloxColors.VioletAccent.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = "Models Studio",
                            tint = VeloxColors.VioletAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Multi-Source Models Studio",
                            style = MaterialTheme.typography.titleLarge,
                            color = VeloxColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${models.size} models • Add unlimited custom sources",
                            style = MaterialTheme.typography.bodySmall,
                            color = VeloxColors.TextSecondary
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("models_studio_close")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Models Studio",
                        tint = VeloxColors.TextSecondary
                    )
                }
            }

            // Role Switcher + Add / Import / Export Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ModelRole.entries.forEach { role ->
                    val selected = activeRole == role
                    val count = models.count { it.role == role }
                    FilterChip(
                        selected = selected,
                        onClick = {
                            activeRole = role
                            selectedSourceFilter = null
                        },
                        label = {
                            Text(
                                text = "${role.label} ($count)",
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        modifier = Modifier.testTag("models_role_${role.name.lowercase()}"),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = VeloxColors.CyanContainer,
                            selectedLabelColor = VeloxColors.CyanPrimary,
                            containerColor = VeloxColors.ObsidianCard,
                            labelColor = VeloxColors.TextSecondary
                        )
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(
                    onClick = {
                        onExportJson { exported ->
                            clipboard.setText(AnnotatedString(exported))
                            onShowToast("Exported models JSON to clipboard")
                        }
                    },
                    modifier = Modifier.testTag("models_export_json_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "Export models JSON",
                        tint = VeloxColors.TextSecondary
                    )
                }
                IconButton(
                    onClick = { showImportDialog = true },
                    modifier = Modifier.testTag("models_import_json_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = "Import models JSON",
                        tint = VeloxColors.CyanPrimary
                    )
                }
            }

            // Provider Source Filter Row (for AI Models)
            if (activeRole == ModelRole.AI_ASSISTANT) {
                val aiSources = remember {
                    ModelSourceType.entries.filter { it != ModelSourceType.CUSTOM_EXTRACTOR }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = selectedSourceFilter == null,
                            onClick = { selectedSourceFilter = null },
                            label = { Text("All Sources", style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = VeloxColors.VioletContainer,
                                selectedLabelColor = VeloxColors.VioletAccent,
                                containerColor = VeloxColors.ObsidianCard,
                                labelColor = VeloxColors.TextSecondary
                            )
                        )
                    }
                    items(aiSources) { source ->
                        val selected = selectedSourceFilter == source
                        FilterChip(
                            selected = selected,
                            onClick = { selectedSourceFilter = if (selected) null else source },
                            label = { Text(source.label, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = VeloxColors.VioletContainer,
                                selectedLabelColor = VeloxColors.VioletAccent,
                                containerColor = VeloxColors.ObsidianCard,
                                labelColor = VeloxColors.TextSecondary
                            )
                        )
                    }
                }
            }

            // Models List
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filteredModels, key = { it.id }) { model ->
                    ModelItemCard(
                        model = model,
                        testResult = testResults[model.id],
                        isTesting = model.id in testingIds,
                        onToggleEnabled = { onToggleEnabled(model, it) },
                        onSetDefault = { onSetDefault(model) },
                        onTest = { onTestModel(model) },
                        onEdit = {
                            isCreatingNew = false
                            editingModel = model
                        },
                        onDelete = { onDeleteModel(model) }
                    )
                }
            }

            // Add Custom Model CTA
            Button(
                onClick = {
                    isCreatingNew = true
                    editingModel = if (activeRole == ModelRole.SITE_EXTRACTOR) {
                        CustomModelEntity(
                            name = "",
                            sourceType = ModelSourceType.CUSTOM_EXTRACTOR,
                            role = ModelRole.SITE_EXTRACTOR,
                            baseUrl = "*",
                            modelId = "custom-extractor-${System.currentTimeMillis() % 10000}",
                            extractorRulesJson = rulesSerializer.encodeToString(CustomExtractorRules())
                        )
                    } else {
                        CustomModelEntity(
                            name = "",
                            sourceType = ModelSourceType.OPENAI_COMPATIBLE,
                            role = ModelRole.AI_ASSISTANT,
                            baseUrl = ModelSourceType.OPENAI_COMPATIBLE.defaultBaseUrl,
                            modelId = ""
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("models_add_custom_button"),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VeloxColors.CyanPrimary,
                    contentColor = VeloxColors.PitchBlack
                )
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (activeRole == ModelRole.SITE_EXTRACTOR) {
                        "Add Custom Site Extractor Model"
                    } else {
                        "Add Custom AI Model from Any Source"
                    },
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    if (editingModel != null) {
        ModelEditorDialog(
            initial = editingModel!!,
            isNew = isCreatingNew,
            onSave = { updated ->
                onSaveModel(updated)
                editingModel = null
            },
            onDismiss = { editingModel = null }
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            containerColor = VeloxColors.ObsidianCard,
            title = { Text("Import Models JSON Bundle", color = VeloxColors.TextPrimary) },
            text = {
                OutlinedTextField(
                    value = importInput,
                    onValueChange = { importInput = it },
                    placeholder = { Text("Paste exported DownloaderX models JSON…") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("models_import_json_input"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VeloxColors.CyanPrimary,
                        unfocusedBorderColor = VeloxColors.HairlineBorder,
                        focusedTextColor = VeloxColors.TextPrimary,
                        unfocusedTextColor = VeloxColors.TextPrimary
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onImportJson(importInput)
                        importInput = ""
                        showImportDialog = false
                    },
                    modifier = Modifier.testTag("models_import_confirm_button")
                ) {
                    Text("Import", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text("Cancel", color = VeloxColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun ModelItemCard(
    model: CustomModelEntity,
    testResult: ModelConnectionTestResult?,
    isTesting: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onSetDefault: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val borderColor = if (model.isDefault) VeloxColors.CyanPrimary.copy(alpha = 0.5f) else VeloxColors.HairlineBorder
    val keyReady = !model.sourceType.requiresApiKey || model.apiKey.isNotBlank()

    OneUiSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("model_card_${model.id}"),
        borderColor = borderColor
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (keyReady) VeloxColors.EmeraldSuccess else VeloxColors.AmberPaused)
                        )
                        Text(
                            text = model.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = VeloxColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = "${model.sourceType.label} • ${model.modelId.ifBlank { "Custom Rules" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = VeloxColors.CyanPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = model.baseUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = VeloxColors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Switch(
                    checked = model.isEnabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = VeloxColors.PitchBlack,
                        checkedTrackColor = VeloxColors.CyanPrimary,
                        uncheckedThumbColor = VeloxColors.TextSecondary,
                        uncheckedTrackColor = VeloxColors.ObsidianElevated
                    )
                )
            }

            if (testResult != null) {
                val resColor = if (testResult.success) VeloxColors.EmeraldSuccess else VeloxColors.CoralError
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = resColor.copy(alpha = 0.12f),
                    border = BorderStroke(0.75.dp, resColor.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = testResult.message + if (testResult.previewResponse.isNotBlank()) " — ${testResult.previewResponse}" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = resColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onTest,
                    enabled = !isTesting,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.75.dp, VeloxColors.HairlineBorder),
                    modifier = Modifier
                        .height(36.dp)
                        .testTag("model_test_${model.id}")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = VeloxColors.CyanPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Bolt,
                            contentDescription = "Test connection",
                            tint = VeloxColors.CyanPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Test", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextPrimary)
                }

                IconButton(
                    onClick = onSetDefault,
                    modifier = Modifier.testTag("model_default_${model.id}")
                ) {
                    Icon(
                        imageVector = if (model.isDefault) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                        contentDescription = "Set active default",
                        tint = if (model.isDefault) VeloxColors.AmberPaused else VeloxColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.testTag("model_edit_${model.id}")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "Edit model",
                        tint = VeloxColors.TextSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("model_delete_${model.id}")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Delete model",
                        tint = VeloxColors.CoralError.copy(alpha = 0.85f),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelEditorDialog(
    initial: CustomModelEntity,
    isNew: Boolean,
    onSave: (CustomModelEntity) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initial.name) }
    var role by remember { mutableStateOf(initial.role) }
    var sourceType by remember { mutableStateOf(initial.sourceType) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var modelId by remember { mutableStateOf(initial.modelId) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var customHeaders by remember { mutableStateOf(initial.customHeadersJson) }
    var systemPrompt by remember { mutableStateOf(initial.systemPrompt) }

    val initialRules = remember(initial.extractorRulesJson) {
        runCatching { rulesSerializer.decodeFromString<CustomExtractorRules>(initial.extractorRulesJson) }
            .getOrDefault(CustomExtractorRules())
    }
    var domainPattern by remember { mutableStateOf(initialRules.domainPattern) }
    var cssSelectors by remember { mutableStateOf(initialRules.cssSelectors.joinToString(", ")) }
    var regexPattern by remember { mutableStateOf(initialRules.regexPattern) }
    var replaceRegex by remember { mutableStateOf(initialRules.urlReplaceRegex) }
    var replaceTarget by remember { mutableStateOf(initialRules.urlReplaceTarget) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = VeloxColors.CyanPrimary,
        unfocusedBorderColor = VeloxColors.HairlineBorder,
        focusedTextColor = VeloxColors.TextPrimary,
        unfocusedTextColor = VeloxColors.TextPrimary
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VeloxColors.ObsidianCard,
        title = {
            Text(
                text = if (isNew) "Add Custom Model" else "Configure Model",
                color = VeloxColors.TextPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display Name") },
                    placeholder = { Text("e.g. My Groq Llama / Local Ollama / PDF Extractor") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("model_editor_name")
                )

                if (isNew && role == ModelRole.AI_ASSISTANT) {
                    Text("Quick Templates", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextTertiary)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val presets = listOf(
                            Triple("Gemini 2.5", ModelSourceType.GEMINI_API, "gemini-2.5-flash"),
                            Triple("GPT-4.1 Mini", ModelSourceType.OPENAI_COMPATIBLE, "gpt-4.1-mini"),
                            Triple("Claude Sonnet", ModelSourceType.ANTHROPIC, "claude-sonnet-4-20250514"),
                            Triple("Groq Llama", ModelSourceType.GROQ, "llama-3.3-70b-versatile"),
                            Triple("OpenRouter", ModelSourceType.OPENROUTER, "google/gemini-2.5-flash"),
                            Triple("DeepSeek", ModelSourceType.DEEPSEEK, "deepseek-chat"),
                            Triple("Ollama LAN", ModelSourceType.OLLAMA_LOCAL, "qwen2.5:7b")
                        )
                        items(presets) { (presetName, presetSource, presetModelId) ->
                            FilterChip(
                                selected = sourceType == presetSource && modelId == presetModelId,
                                onClick = {
                                    name = presetName
                                    sourceType = presetSource
                                    baseUrl = presetSource.defaultBaseUrl
                                    modelId = presetModelId
                                    role = ModelRole.AI_ASSISTANT
                                },
                                label = { Text(presetName, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = VeloxColors.VioletContainer,
                                    selectedLabelColor = VeloxColors.VioletAccent,
                                    containerColor = VeloxColors.ObsidianElevated,
                                    labelColor = VeloxColors.TextSecondary
                                )
                            )
                        }
                    }
                }

                Text("Source Provider", style = MaterialTheme.typography.labelSmall, color = VeloxColors.TextSecondary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(ModelSourceType.entries) { src ->
                        FilterChip(
                            selected = sourceType == src,
                            onClick = {
                                sourceType = src
                                baseUrl = src.defaultBaseUrl
                                role = if (src == ModelSourceType.CUSTOM_EXTRACTOR) {
                                    ModelRole.SITE_EXTRACTOR
                                } else {
                                    ModelRole.AI_ASSISTANT
                                }
                            },
                            label = { Text(src.label, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = VeloxColors.CyanContainer,
                                selectedLabelColor = VeloxColors.CyanPrimary,
                                containerColor = VeloxColors.ObsidianElevated,
                                labelColor = VeloxColors.TextSecondary
                            )
                        )
                    }
                }

                if (role == ModelRole.AI_ASSISTANT) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("API Base URL (Custom / Proxy / LAN)") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("model_editor_base_url")
                    )
                    OutlinedTextField(
                        value = modelId,
                        onValueChange = { modelId = it },
                        label = { Text("Model ID") },
                        placeholder = { Text("gemini-2.5-flash, gpt-4.1, qwen2.5:7b…") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("model_editor_model_id")
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text(if (sourceType.requiresApiKey) "API Key" else "API Key (Optional)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("model_editor_api_key")
                    )
                    OutlinedTextField(
                        value = customHeaders,
                        onValueChange = { customHeaders = it },
                        label = { Text("Custom Headers JSON (Optional)") },
                        placeholder = { Text("{\"X-Custom-Auth\": \"token\"}") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = systemPrompt,
                        onValueChange = { systemPrompt = it },
                        label = { Text("Custom System Prompt (Optional)") },
                        minLines = 2,
                        maxLines = 4,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    OutlinedTextField(
                        value = domainPattern,
                        onValueChange = { domainPattern = it },
                        label = { Text("Domain Pattern (* for all sites)") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = cssSelectors,
                        onValueChange = { cssSelectors = it },
                        label = { Text("CSS Selectors (comma-separated)") },
                        placeholder = { Text("img.full-res, a[href$=.pdf], iframe[src]") },
                        minLines = 2,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = regexPattern,
                        onValueChange = { regexPattern = it },
                        label = { Text("Regex Pattern (Optional)") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = replaceRegex,
                        onValueChange = { replaceRegex = it },
                        label = { Text("URL Upgrade Regex (Optional)") },
                        placeholder = { Text("_thumb\\.(jpg|png)$") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = replaceTarget,
                        onValueChange = { replaceTarget = it },
                        label = { Text("URL Upgrade Replacement") },
                        placeholder = { Text("_orig.$1") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val cleanName = name.trim().ifBlank {
                        modelId.trim().ifBlank { sourceType.label }
                    }
                    val rulesJson = if (role == ModelRole.SITE_EXTRACTOR) {
                        rulesSerializer.encodeToString(
                            CustomExtractorRules(
                                domainPattern = domainPattern.trim().ifBlank { "*" },
                                cssSelectors = cssSelectors.split(',').map { it.trim() }.filter { it.isNotBlank() },
                                regexPattern = regexPattern.trim(),
                                urlReplaceRegex = replaceRegex.trim(),
                                urlReplaceTarget = replaceTarget.trim()
                            )
                        )
                    } else ""
                    onSave(
                        initial.copy(
                            name = cleanName,
                            role = role,
                            sourceType = sourceType,
                            baseUrl = baseUrl.trim().ifBlank { sourceType.defaultBaseUrl },
                            modelId = modelId.trim(),
                            apiKey = apiKey.trim(),
                            customHeadersJson = customHeaders.trim(),
                            systemPrompt = systemPrompt.trim(),
                            extractorRulesJson = rulesJson,
                            isBuiltIn = if (isNew) false else initial.isBuiltIn
                        )
                    )
                },
                modifier = Modifier.testTag("model_editor_save_button")
            ) {
                Text("Save Model", color = VeloxColors.CyanPrimary, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = VeloxColors.TextSecondary)
            }
        }
    )
}
