package dev.velox.downloader.data.model

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Multi-source model provider types supported natively in DownloaderX v6.
 * Users can configure built-in sources or add unlimited custom endpoints/sources.
 */
@Serializable
enum class ModelSourceType(
    val label: String,
    val defaultBaseUrl: String,
    val requiresApiKey: Boolean,
    val protocolHint: String
) {
    GEMINI_API(
        label = "Google Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        requiresApiKey = true,
        protocolHint = "Gemini REST"
    ),
    OPENAI_COMPATIBLE(
        label = "OpenAI / Compatible",
        defaultBaseUrl = "https://api.openai.com/v1",
        requiresApiKey = true,
        protocolHint = "Chat Completions"
    ),
    ANTHROPIC(
        label = "Anthropic Claude",
        defaultBaseUrl = "https://api.anthropic.com/v1",
        requiresApiKey = true,
        protocolHint = "Messages API"
    ),
    OPENROUTER(
        label = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        requiresApiKey = true,
        protocolHint = "OpenRouter Unified"
    ),
    GROQ(
        label = "Groq Cloud",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        requiresApiKey = true,
        protocolHint = "Ultra-Fast LPU"
    ),
    DEEPSEEK(
        label = "DeepSeek",
        defaultBaseUrl = "https://api.deepseek.com/v1",
        requiresApiKey = true,
        protocolHint = "DeepSeek API"
    ),
    MISTRAL(
        label = "Mistral AI",
        defaultBaseUrl = "https://api.mistral.ai/v1",
        requiresApiKey = true,
        protocolHint = "Mistral REST"
    ),
    OLLAMA_LOCAL(
        label = "Ollama / Local LAN",
        defaultBaseUrl = "http://127.0.0.1:11434/v1",
        requiresApiKey = false,
        protocolHint = "Local / Self-Hosted"
    ),
    CUSTOM_EXTRACTOR(
        label = "Custom Extractor Model",
        defaultBaseUrl = "*",
        requiresApiKey = false,
        protocolHint = "DOM / CSS / Regex Rules"
    )
}

@Serializable
enum class ModelRole(val label: String) {
    AI_ASSISTANT("AI Analyzer"),
    SITE_EXTRACTOR("Site Extractor")
}

@Immutable
@Entity(
    tableName = "custom_models",
    indices = [Index(value = ["sourceType"]), Index(value = ["role"])]
)
data class CustomModelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val sourceType: ModelSourceType,
    val role: ModelRole = ModelRole.AI_ASSISTANT,
    val baseUrl: String = sourceType.defaultBaseUrl,
    val modelId: String = "",
    val apiKey: String = "",
    val customHeadersJson: String = "",
    val systemPrompt: String = "",
    val extractorRulesJson: String = "",
    val temperature: Float = 0.25f,
    val maxTokens: Int = 1024,
    val isBuiltIn: Boolean = false,
    val isEnabled: Boolean = true,
    val isDefault: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Immutable
@Serializable
data class CustomModelExportBundle(
    val schemaVersion: Int = 1,
    val models: List<ExportableModelDto> = emptyList()
)

@Immutable
@Serializable
data class ExportableModelDto(
    val name: String,
    val sourceType: ModelSourceType,
    val role: ModelRole = ModelRole.AI_ASSISTANT,
    val baseUrl: String,
    val modelId: String,
    val customHeadersJson: String = "",
    val systemPrompt: String = "",
    val extractorRulesJson: String = "",
    val temperature: Float = 0.25f,
    val maxTokens: Int = 1024
)

@Immutable
@Serializable
data class CustomExtractorRules(
    val domainPattern: String = "*",
    val cssSelectors: List<String> = emptyList(),
    val attributeNames: List<String> = listOf("data-original", "data-full", "data-src", "src", "href"),
    val regexPattern: String = "",
    val urlReplaceRegex: String = "",
    val urlReplaceTarget: String = "",
    val categoryHint: String = "IMAGE"
)

@Immutable
data class ModelConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val message: String,
    val previewResponse: String = ""
)

@Immutable
data class ModelAnalysisResult(
    val modelName: String,
    val sourceLabel: String,
    val suggestedFileName: String = "",
    val summary: String = "",
    val recommendedAction: String = "",
    val extractedLinks: List<String> = emptyList(),
    val rawOutput: String = ""
)

// ───────────────────────── Gallery-DL & Document Capture Models ─────────────────────────

enum class GalleryItemKind(val label: String) {
    IMAGE("Image"),
    DOCUMENT("Document"),
    VIDEO("Video"),
    CANVAS_PAGE("Viewer Page")
}

@Immutable
data class GalleryItem(
    val id: String,
    val url: String,
    val previewUrl: String = url,
    val title: String = "",
    val fileName: String = "",
    val mimeType: String = "image/jpeg",
    val width: Int = 0,
    val height: Int = 0,
    val kind: GalleryItemKind = GalleryItemKind.IMAGE,
    val sourceTag: String = "DOM",
    val upscaledFromThumbnail: Boolean = false,
    val dataUri: String = ""
) {
    val resolutionBadge: String
        get() = when {
            width > 0 && height > 0 -> "${width}×${height}"
            upscaledFromThumbnail -> "Full-Res"
            else -> sourceTag
        }
}

@Immutable
data class DocumentCaptureBundle(
    val pageUrl: String,
    val pageTitle: String,
    val items: List<GalleryItem> = emptyList(),
    val embeddedDocuments: List<GalleryItem> = emptyList(),
    val viewerPages: List<GalleryItem> = emptyList(),
    val htmlSnapshot: String = "",
    val detectedViewerType: String = "",
    val referer: String = "",
    val cookieHeader: String = "",
    val userAgent: String = ""
) {
    val totalCount: Int
        get() = items.size + embeddedDocuments.size + viewerPages.size
}

enum class PdfPageSize(val label: String, val widthPt: Float, val heightPt: Float) {
    AUTO_FIT("Original Fit", 0f, 0f),
    A4("A4 Print", 595.28f, 841.89f),
    LETTER("US Letter", 612f, 792f)
}

enum class PdfImageQuality(val label: String, val jpegQuality: Float, val lossless: Boolean) {
    LOSSLESS("Lossless PNG", 1.0f, true),
    HIGH("Ultra High (94%)", 0.94f, false),
    BALANCED("Balanced (84%)", 0.84f, false)
}

@Immutable
data class PdfCompileOptions(
    val fileName: String,
    val pageSize: PdfPageSize = PdfPageSize.AUTO_FIT,
    val quality: PdfImageQuality = PdfImageQuality.HIGH,
    val marginPt: Float = 0f,
    val author: String = "DownloaderX PDFBox Studio",
    val sourceUrl: String = ""
)

@Immutable
data class PdfInspectionInfo(
    val pageCount: Int = 0,
    val title: String = "",
    val author: String = "",
    val isEncrypted: Boolean = false,
    val textPreview: String = ""
)

@Immutable
data class MetalinkEntry(
    val fileName: String,
    val sizeBytes: Long = -1L,
    val urls: List<String> = emptyList(),
    val checksum: String = "",
    val description: String = ""
)
