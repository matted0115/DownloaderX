package dev.velox.downloader.engine

import dev.velox.downloader.data.model.CustomExtractorRules
import dev.velox.downloader.data.model.CustomModelEntity
import dev.velox.downloader.data.model.CustomModelExportBundle
import dev.velox.downloader.data.model.ExportableModelDto
import dev.velox.downloader.data.model.ModelAnalysisResult
import dev.velox.downloader.data.model.ModelConnectionTestResult
import dev.velox.downloader.data.model.ModelRole
import dev.velox.downloader.data.model.ModelSourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Multi-Source Custom Model Engine:
 * Connects directly via OkHttp to any user-configured AI provider endpoint (Google Gemini REST,
 * OpenAI-compatible, Anthropic Claude, OpenRouter, Groq, DeepSeek, Mistral, Ollama/Local LAN,
 * or custom third-party REST sources) AND manages Custom Site Extractor Rule Models.
 */
class CustomModelEngine(
    baseClient: OkHttpClient
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    /**
     * Live connection & latency test against the configured model endpoint.
     */
    suspend fun testModelConnection(model: CustomModelEntity): ModelConnectionTestResult = withContext(Dispatchers.IO) {
        if (model.role == ModelRole.SITE_EXTRACTOR || model.sourceType == ModelSourceType.CUSTOM_EXTRACTOR) {
            val rules = runCatching {
                json.decodeFromString<CustomExtractorRules>(model.extractorRulesJson)
            }.getOrNull()
            return@withContext if (rules != null && (rules.cssSelectors.isNotEmpty() || rules.regexPattern.isNotBlank())) {
                ModelConnectionTestResult(
                    success = true,
                    latencyMs = 1L,
                    message = "Extractor rule schema valid (${rules.cssSelectors.size} CSS selectors)",
                    previewResponse = "Domain scope: ${rules.domainPattern.ifBlank { "*" }}"
                )
            } else {
                ModelConnectionTestResult(
                    success = false,
                    latencyMs = 0L,
                    message = "Add at least one CSS selector or Regex pattern in extractor rules"
                )
            }
        }

        if (model.sourceType.requiresApiKey && model.apiKey.isBlank()) {
            return@withContext ModelConnectionTestResult(
                success = false,
                latencyMs = 0L,
                message = "Enter your ${model.sourceType.label} API key in this model's settings first"
            )
        }
        if (model.modelId.isBlank()) {
            return@withContext ModelConnectionTestResult(
                success = false,
                latencyMs = 0L,
                message = "Specify a valid Model ID (e.g. gemini-2.5-flash, gpt-4.1-mini, llama3.2)"
            )
        }

        val started = System.currentTimeMillis()
        runCatching {
            val reply = invokeCompletion(
                model = model,
                systemPrompt = "You are a concise connection probe.",
                userPrompt = "Reply with exactly: OK"
            )
            val latency = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            ModelConnectionTestResult(
                success = true,
                latencyMs = latency,
                message = "Connected in ${latency}ms",
                previewResponse = reply.trim().take(120)
            )
        }.getOrElse { err ->
            val latency = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            ModelConnectionTestResult(
                success = false,
                latencyMs = latency,
                message = err.message?.take(200) ?: "Connection failed"
            )
        }
    }

    /**
     * Runs the active AI model on a webpage, document, or gallery context to generate a clean
     * suggested filename, concise summary, and recommended download strategy.
     */
    suspend fun analyzePageOrDocument(
        model: CustomModelEntity,
        pageUrl: String,
        pageTitle: String,
        textExcerpt: String,
        detectedSummary: String
    ): Result<ModelAnalysisResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(model.role == ModelRole.AI_ASSISTANT) { "Select an AI Analyzer model for smart analysis" }
            if (model.sourceType.requiresApiKey && model.apiKey.isBlank()) {
                error("Add an API key for ${model.name} in Models Studio first")
            }

            val sysPrompt = model.systemPrompt.ifBlank {
                "You are an expert media, document, and web download analyst. Return concise JSON with keys: " +
                    "suggestedFileName (clean filename without extension), summary (2-3 sentences), " +
                    "recommendedAction (best capture/download strategy), extractedLinks (array of up to 5 key URLs if any)."
            }
            val userPrompt = buildString {
                appendLine("URL: $pageUrl")
                appendLine("Title: $pageTitle")
                if (detectedSummary.isNotBlank()) appendLine("Detected resources: $detectedSummary")
                if (textExcerpt.isNotBlank()) {
                    appendLine("Page content snippet:")
                    appendLine(textExcerpt.take(3500))
                }
            }

            val raw = invokeCompletion(model, sysPrompt, userPrompt)
            parseAnalysisResponse(model, raw)
        }
    }

    private fun invokeCompletion(
        model: CustomModelEntity,
        systemPrompt: String,
        userPrompt: String
    ): String {
        val baseUrl = model.baseUrl.trim().trimEnd('/')
        require(baseUrl.startsWith("http://", true) || baseUrl.startsWith("https://", true)) {
            "Base URL must start with http:// or https://"
        }

        val customHeaders = parseCustomHeaders(model.customHeadersJson)

        val request = when (model.sourceType) {
            ModelSourceType.GEMINI_API -> buildGeminiRequest(model, baseUrl, systemPrompt, userPrompt, customHeaders)
            ModelSourceType.ANTHROPIC -> buildAnthropicRequest(model, baseUrl, systemPrompt, userPrompt, customHeaders)
            else -> buildOpenAiCompatibleRequest(model, baseUrl, systemPrompt, userPrompt, customHeaders)
        }

        client.newCall(request).execute().use { resp ->
            val bodyText = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errDetail = runCatching {
                    val root = JSONObject(bodyText)
                    root.optJSONObject("error")?.optString("message")
                        ?: root.optString("message")
                }.getOrNull().orEmpty().ifBlank { bodyText.take(180) }
                error("HTTP ${resp.code}: $errDetail")
            }
            return extractTextFromProviderJson(model.sourceType, bodyText)
        }
    }

    private fun buildGeminiRequest(
        model: CustomModelEntity,
        baseUrl: String,
        systemPrompt: String,
        userPrompt: String,
        customHeaders: Map<String, String>
    ): Request {
        val endpoint = "$baseUrl/models/${model.modelId.trim()}:generateContent"
        val payload = JSONObject().apply {
            if (systemPrompt.isNotBlank()) {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                )
            }
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                )
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", model.temperature.toDouble())
                    .put("maxOutputTokens", model.maxTokens.coerceIn(64, 8192))
            )
        }
        return Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .apply {
                if (model.apiKey.isNotBlank()) header("x-goog-api-key", model.apiKey.trim())
                customHeaders.forEach { (k, v) -> header(k, v) }
            }
            .build()
    }

    private fun buildAnthropicRequest(
        model: CustomModelEntity,
        baseUrl: String,
        systemPrompt: String,
        userPrompt: String,
        customHeaders: Map<String, String>
    ): Request {
        val endpoint = if (baseUrl.endsWith("/messages")) baseUrl else "$baseUrl/messages"
        val payload = JSONObject().apply {
            put("model", model.modelId.trim())
            put("max_tokens", model.maxTokens.coerceIn(64, 8192))
            put("temperature", model.temperature.toDouble())
            if (systemPrompt.isNotBlank()) put("system", systemPrompt)
            put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", userPrompt))
            )
        }
        return Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("anthropic-version", "2023-06-01")
            .apply {
                if (model.apiKey.isNotBlank()) header("x-api-key", model.apiKey.trim())
                customHeaders.forEach { (k, v) -> header(k, v) }
            }
            .build()
    }

    private fun buildOpenAiCompatibleRequest(
        model: CustomModelEntity,
        baseUrl: String,
        systemPrompt: String,
        userPrompt: String,
        customHeaders: Map<String, String>
    ): Request {
        val endpoint = if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"
        val messages = JSONArray().apply {
            if (systemPrompt.isNotBlank()) {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
            }
            put(JSONObject().put("role", "user").put("content", userPrompt))
        }
        val payload = JSONObject().apply {
            put("model", model.modelId.trim())
            put("messages", messages)
            put("temperature", model.temperature.toDouble())
            put("max_tokens", model.maxTokens.coerceIn(64, 8192))
        }
        return Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .apply {
                if (model.apiKey.isNotBlank()) header("Authorization", "Bearer ${model.apiKey.trim()}")
                if (model.sourceType == ModelSourceType.OPENROUTER) {
                    header("X-Title", "DownloaderX")
                }
                customHeaders.forEach { (k, v) -> header(k, v) }
            }
            .build()
    }

    private fun extractTextFromProviderJson(sourceType: ModelSourceType, rawBody: String): String {
        val root = JSONObject(rawBody)
        return when (sourceType) {
            ModelSourceType.GEMINI_API -> {
                val parts = root.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                buildString {
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            append(parts.optJSONObject(i)?.optString("text").orEmpty())
                        }
                    }
                }.ifBlank { error("Empty response from Gemini model") }
            }
            ModelSourceType.ANTHROPIC -> {
                val content = root.optJSONArray("content")
                buildString {
                    if (content != null) {
                        for (i in 0 until content.length()) {
                            val item = content.optJSONObject(i)
                            if (item?.optString("type") == "text") {
                                append(item.optString("text"))
                            }
                        }
                    }
                }.ifBlank { error("Empty response from Anthropic model") }
            }
            else -> {
                root.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    ?.takeIf { it.isNotBlank() }
                    ?: error("Empty response from model endpoint")
            }
        }
    }

    private fun parseAnalysisResponse(model: CustomModelEntity, raw: String): ModelAnalysisResult {
        val jsonBlock = Regex("""\{[\s\S]*\}""").find(raw)?.value
        val parsed = jsonBlock?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (parsed != null) {
            val linksArr = parsed.optJSONArray("extractedLinks")
            val links = buildList {
                if (linksArr != null) {
                    for (i in 0 until linksArr.length()) {
                        val u = linksArr.optString(i).trim()
                        if (UrlParser.isSupportedHttpUrl(u)) add(u)
                    }
                }
            }
            return ModelAnalysisResult(
                modelName = model.name,
                sourceLabel = model.sourceType.label,
                suggestedFileName = UrlParser.sanitizeFileName(parsed.optString("suggestedFileName").trim())
                    .takeIf { parsed.optString("suggestedFileName").isNotBlank() }.orEmpty(),
                summary = parsed.optString("summary").trim().ifBlank { raw.take(400) },
                recommendedAction = parsed.optString("recommendedAction").trim(),
                extractedLinks = links,
                rawOutput = raw
            )
        }
        return ModelAnalysisResult(
            modelName = model.name,
            sourceLabel = model.sourceType.label,
            summary = raw.trim().take(600),
            rawOutput = raw
        )
    }

    private fun parseCustomHeaders(rawJson: String): Map<String, String> {
        if (rawJson.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(rawJson)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next().trim()
                val v = obj.optString(k).trim()
                if (k.isNotBlank() && v.isNotBlank()) map[k] = v
            }
            map
        }.getOrDefault(emptyMap())
    }

    fun exportModelsToJson(models: List<CustomModelEntity>): String {
        val dtos = models.map {
            ExportableModelDto(
                name = it.name,
                sourceType = it.sourceType,
                role = it.role,
                baseUrl = it.baseUrl,
                modelId = it.modelId,
                customHeadersJson = it.customHeadersJson,
                systemPrompt = it.systemPrompt,
                extractorRulesJson = it.extractorRulesJson,
                temperature = it.temperature,
                maxTokens = it.maxTokens
            )
        }
        return json.encodeToString(CustomModelExportBundle(models = dtos))
    }

    fun importModelsFromJson(rawJson: String): Result<List<CustomModelEntity>> = runCatching {
        val bundle = json.decodeFromString<CustomModelExportBundle>(rawJson)
        require(bundle.models.isNotEmpty()) { "No models found in JSON bundle" }
        bundle.models.map { dto ->
            CustomModelEntity(
                name = dto.name.trim().ifBlank { dto.modelId.ifBlank { "Imported Model" } },
                sourceType = dto.sourceType,
                role = dto.role,
                baseUrl = dto.baseUrl.trim().ifBlank { dto.sourceType.defaultBaseUrl },
                modelId = dto.modelId.trim(),
                apiKey = "",
                customHeadersJson = dto.customHeadersJson,
                systemPrompt = dto.systemPrompt,
                extractorRulesJson = dto.extractorRulesJson,
                temperature = dto.temperature.coerceIn(0f, 2f),
                maxTokens = dto.maxTokens.coerceIn(128, 16384),
                isBuiltIn = false,
                isEnabled = true,
                isDefault = false
            )
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * Curated multi-source built-in model catalog seeded cleanly on first launch / migration.
         * Users can configure keys, toggle, duplicate, or add unlimited extra custom models from any source.
         */
        fun defaultBuiltInModels(): List<CustomModelEntity> {
            val rulesJson = Json { encodeDefaults = true }
            return listOf(
                CustomModelEntity(
                    name = "Gemini 2.5 Flash",
                    sourceType = ModelSourceType.GEMINI_API,
                    role = ModelRole.AI_ASSISTANT,
                    baseUrl = ModelSourceType.GEMINI_API.defaultBaseUrl,
                    modelId = "gemini-2.5-flash",
                    isBuiltIn = true,
                    isDefault = true
                ),
                CustomModelEntity(
                    name = "Gemini 2.5 Pro",
                    sourceType = ModelSourceType.GEMINI_API,
                    role = ModelRole.AI_ASSISTANT,
                    baseUrl = ModelSourceType.GEMINI_API.defaultBaseUrl,
                    modelId = "gemini-2.5-pro",
                    isBuiltIn = true
                ),
                CustomModelEntity(
                    name = "GPT-4.1 Mini",
                    sourceType = ModelSourceType.OPENAI_COMPATIBLE,
                    role = ModelRole.AI_ASSISTANT,
                    baseUrl = ModelSourceType.OPENAI_COMPATIBLE.defaultBaseUrl,
                    modelId = "gpt-4.1-mini",
                    isBuiltIn = true
                ),
                CustomModelEntity(
                    name = "Claude Sonnet 4",
                    sourceType = ModelSourceType.ANTHROPIC,
                    role = ModelRole.AI_ASSISTANT,
                    baseUrl = ModelSourceType.ANTHROPIC.defaultBaseUrl,
                    modelId = "claude-sonnet-4-20250514",
                    isBuiltIn = true
                ),
                CustomModelEntity(
                    name = "OpenRouter Auto",
                    sourceType = ModelSourceType.OPENROUTER,
                    role = ModelRole.AI_ASSISTANT,
                    baseUrl = ModelSourceType.OPENROUTER.defaultBaseUrl,
                    modelId = "openrouter/auto",
                    isBuiltIn = true
                ),
                CustomModelEntity(
                    name = "DeepSeek V3",
                    sourceType = ModelSourceType.DEEPSEEK,
                    role = ModelRole.AI_ASSISTANT,
                    baseUrl = ModelSourceType.DEEPSEEK.defaultBaseUrl,
                    modelId = "deepseek-chat",
                    isBuiltIn = true
                ),
                CustomModelEntity(
                    name = "Groq Llama 3.3 70B",
                    sourceType = ModelSourceType.GROQ,
                    role = ModelRole.AI_ASSISTANT,
                    baseUrl = ModelSourceType.GROQ.defaultBaseUrl,
                    modelId = "llama-3.3-70b-versatile",
                    isBuiltIn = true
                ),
                CustomModelEntity(
                    name = "Mistral Large",
                    sourceType = ModelSourceType.MISTRAL,
                    role = ModelRole.AI_ASSISTANT,
                    baseUrl = ModelSourceType.MISTRAL.defaultBaseUrl,
                    modelId = "mistral-large-latest",
                    isBuiltIn = true
                ),
                CustomModelEntity(
                    name = "Ollama Local (Qwen 2.5)",
                    sourceType = ModelSourceType.OLLAMA_LOCAL,
                    role = ModelRole.AI_ASSISTANT,
                    baseUrl = "http://127.0.0.1:11434/v1",
                    modelId = "qwen2.5:7b",
                    isBuiltIn = true
                ),
                CustomModelEntity(
                    name = "Universal Gallery-DL High-Res",
                    sourceType = ModelSourceType.CUSTOM_EXTRACTOR,
                    role = ModelRole.SITE_EXTRACTOR,
                    baseUrl = "*",
                    modelId = "extractor-gallery-hd",
                    extractorRulesJson = rulesJson.encodeToString(
                        CustomExtractorRules(
                            domainPattern = "*",
                            cssSelectors = listOf("a[href$=.png]", "a[href$=.jpg]", "a[href$=.webp]", "img[data-original]", "img[data-full]"),
                            attributeNames = listOf("data-original", "data-full", "data-zoom-image", "href", "src"),
                            categoryHint = "IMAGE"
                        )
                    ),
                    isBuiltIn = true
                ),
                CustomModelEntity(
                    name = "Document & Office Viewer Extractor",
                    sourceType = ModelSourceType.CUSTOM_EXTRACTOR,
                    role = ModelRole.SITE_EXTRACTOR,
                    baseUrl = "*",
                    modelId = "extractor-doc-viewer",
                    extractorRulesJson = rulesJson.encodeToString(
                        CustomExtractorRules(
                            domainPattern = "*",
                            cssSelectors = listOf(
                                "a[href$=.pdf]",
                                "a[href$=.docx]",
                                "a[href$=.xlsx]",
                                "a[href$=.pptx]",
                                "a[href$=.epub]",
                                "iframe[src*=.pdf]",
                                "embed[type='application/pdf']"
                            ),
                            attributeNames = listOf("href", "src", "data"),
                            categoryHint = "DOCUMENT"
                        )
                    ),
                    isBuiltIn = true
                )
            )
        }
    }
}
