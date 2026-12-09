package dev.velox.downloader.data.model

import androidx.compose.runtime.Immutable
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import kotlinx.serialization.Serializable

enum class DownloadStatus {
    QUEUED,
    PROBING,
    DOWNLOADING,
    MUXING,
    PAUSED,
    COMPLETED,
    FAILED;

    val isActive: Boolean
        get() = this == QUEUED || this == PROBING || this == DOWNLOADING || this == MUXING
}

enum class SegmentState {
    PENDING,
    ACTIVE,
    DONE,
    ERROR
}

enum class DownloadCategory(val label: String) {
    VIDEO("Video"),
    AUDIO("Audio"),
    ARCHIVE("Archives"),
    DOCUMENT("Docs"),
    APP("Apps"),
    IMAGE("Images"),
    OTHER("Other")
}

enum class TaskFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    COMPLETED("Done"),
    VIDEO("Video"),
    ARCHIVE("Archives"),
    APP("Apps"),
    DOCUMENT("Docs"),
    AUDIO("Audio"),
    IMAGE("Images"),
    OTHER("Other")
}

enum class SortMode(val label: String) {
    NEWEST("Newest"),
    NAME("Name"),
    SIZE("Size"),
    PROGRESS("Progress")
}

enum class TaskPriority(val value: Int, val label: String) {
    HIGH(1, "High"),
    NORMAL(0, "Normal"),
    LOW(-1, "Low");

    companion object {
        fun fromValue(value: Int): TaskPriority = when {
            value > 0 -> HIGH
            value < 0 -> LOW
            else -> NORMAL
        }
    }
}

enum class HashAlgorithm(val label: String, val jcaName: String) {
    SHA256("SHA-256", "SHA-256"),
    SHA512("SHA-512", "SHA-512"),
    SHA1("SHA-1", "SHA-1"),
    MD5("MD5", "MD5"),
    CRC32("CRC32", "CRC32")
}

enum class VideoCompressPreset(val label: String, val maxHeight: Int, val crf: Int, val audioBitrate: String) {
    BALANCED_1080P("1080p HQ", 1080, 23, "160k"),
    COMPACT_720P("720p Compact", 720, 26, "128k"),
    SAVER_480P("480p Ultra-Small", 480, 29, "96k")
}

enum class UserAgentPreset(val label: String, val value: String) {
    CHROME_ANDROID_15(
        "Chrome 138 (Android 15)",
        "Mozilla/5.0 (Linux; Android 15; SM-S938B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Mobile Safari/537.36"
    ),
    SAMSUNG_INTERNET(
        "Samsung Internet 28",
        "Mozilla/5.0 (Linux; Android 15; SAMSUNG SM-S938B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/28.0 Chrome/134.0.0.0 Mobile Safari/537.36"
    ),
    DESKTOP_CHROME(
        "Chrome Desktop",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36"
    ),
    VELOX_NATIVE(
        "DownloaderX/7.0",
        "DownloaderX/7.0 (Linux; Android 15; arm64-v8a)"
    )
}

@Immutable
@Serializable
data class BrowserBookmark(
    val title: String,
    val url: String
)

@Immutable
@Entity(
    tableName = "browser_history",
    indices = [
        Index(value = ["visitedAt"]),
        Index(value = ["url"], unique = true)
    ]
)
data class BrowserHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val title: String = "",
    val host: String = "",
    val visitedAt: Long = System.currentTimeMillis()
)

object CategoryClassifier {
    private val videoExts = setOf(
        "mp4", "mkv", "webm", "mov", "avi", "m4v", "ts", "m2ts", "flv", "wmv", "3gp",
        "m3u8", "mpd", "m4s", "ogv", "mpg", "mpeg", "vob"
    )
    private val audioExts = setOf(
        "mp3", "flac", "wav", "aac", "ogg", "opus", "m4a", "wma", "alac", "aiff", "mid", "midi", "amr"
    )
    private val archiveExts = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "iso", "tgz", "tbz2", "lz4",
        "img", "cab", "ar", "cbz", "cbr", "obb"
    )
    private val documentExts = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub", "mobi",
        "azw3", "djvu", "rtf", "odt", "ods", "odp", "csv", "json", "xml", "yaml", "yml",
        "srt", "ass", "vtt", "log", "sql", "db"
    )
    private val appExts = setOf(
        "apk", "apks", "apkm", "xapk", "aab", "exe", "msi", "dmg", "pkg", "deb", "rpm",
        "appimage", "flatpak", "snap", "jar", "bin", "run", "sh", "ipa", "wasm"
    )
    private val imageExts = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "svg", "heic", "heif", "avif",
        "tiff", "tif", "raw", "dng", "cr2", "nef", "ico", "psd", "ai", "eps"
    )

    fun classify(fileName: String, contentType: String? = null): DownloadCategory {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when {
            ext in videoExts -> DownloadCategory.VIDEO
            ext in audioExts -> DownloadCategory.AUDIO
            ext in archiveExts -> DownloadCategory.ARCHIVE
            ext in documentExts -> DownloadCategory.DOCUMENT
            ext in appExts -> DownloadCategory.APP
            ext in imageExts -> DownloadCategory.IMAGE
            contentType != null -> classifyByMime(contentType)
            else -> DownloadCategory.OTHER
        }
    }

    fun isHlsUrlOrMime(url: String, mimeType: String? = null): Boolean {
        val cleanUrl = url.substringBefore('?').substringBefore('#').lowercase()
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return cleanUrl.endsWith(".m3u8") ||
            url.lowercase().contains(".m3u8?") ||
            mime == "application/vnd.apple.mpegurl" ||
            mime == "application/x-mpegurl" ||
            mime == "audio/mpegurl"
    }

    fun isDashUrlOrMime(url: String, mimeType: String? = null): Boolean {
        val cleanUrl = url.substringBefore('?').substringBefore('#').lowercase()
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return cleanUrl.endsWith(".mpd") ||
            url.lowercase().contains(".mpd?") ||
            mime == "application/dash+xml"
    }

    fun isAdaptiveStream(url: String, mimeType: String? = null): Boolean =
        isHlsUrlOrMime(url, mimeType) || isDashUrlOrMime(url, mimeType)

    fun isLiveStreamProtocolUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("rtmp://") ||
            lower.startsWith("rtmps://") ||
            lower.startsWith("rtsp://") ||
            lower.startsWith("rtsps://") ||
            lower.startsWith("mms://") ||
            lower.startsWith("mmsh://") ||
            lower.startsWith("srt://") ||
            lower.startsWith("udp://")
    }

    fun protocolBadgeForUrl(
        url: String,
        isHls: Boolean = false,
        isDash: Boolean = false,
        supportsRanges: Boolean = false
    ): String {
        val lower = url.trim().lowercase()
        return when {
            lower.startsWith("rtmps://") -> "RTMPS"
            lower.startsWith("rtmp://") -> "RTMP"
            lower.startsWith("rtsps://") -> "RTSPS"
            lower.startsWith("rtsp://") -> "RTSP"
            lower.startsWith("srt://") -> "SRT"
            lower.startsWith("mms://") || lower.startsWith("mmsh://") -> "MMS"
            lower.startsWith("udp://") -> "UDP"
            isDash -> "MPEG-DASH"
            isHls -> "HLS / LL-HLS"
            supportsRanges -> "Multi-TCP"
            else -> "HTTP Direct"
        }
    }

    fun describeFileType(fileName: String, mimeType: String? = null): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return when (ext) {
            "mp4", "m4v" -> "MP4 Video"
            "mkv" -> "MKV Video"
            "webm" -> "WebM Media"
            "mov" -> "QuickTime Video"
            "avi" -> "AVI Video"
            "ts", "m2ts" -> "MPEG-TS Video"
            "flv" -> "Flash Video"
            "m3u8" -> "HLS Playlist"
            "mpd" -> "DASH Manifest"
            "mp3" -> "MP3 Audio"
            "m4a", "aac" -> "M4A / AAC Audio"
            "flac" -> "FLAC Lossless Audio"
            "opus" -> "Opus Audio"
            "ogg" -> "Ogg Audio"
            "wav" -> "WAV Audio"
            "zip" -> "ZIP Archive"
            "rar" -> "RAR Archive"
            "7z" -> "7-Zip Archive"
            "tar", "gz", "tgz", "xz", "zst" -> "Compressed Archive"
            "iso", "img" -> "Disk Image"
            "apk", "apks", "apkm", "xapk", "aab" -> "Android Package"
            "exe", "msi" -> "Windows Installer"
            "dmg", "pkg" -> "macOS Package"
            "deb", "rpm", "appimage", "flatpak" -> "Linux Package"
            "pdf" -> "PDF Document"
            "epub", "mobi", "azw3" -> "eBook Document"
            "docx", "doc", "odt", "rtf" -> "Word Document"
            "xlsx", "xls", "ods", "csv" -> "Spreadsheet"
            "pptx", "ppt", "odp" -> "Presentation"
            "srt", "ass", "vtt", "sub" -> "Subtitle Track"
            "json", "xml", "yaml", "yml", "sql", "sqlite", "db" -> "Structured Data"
            "ttf", "otf", "woff2" -> "Font File"
            "torrent" -> "BitTorrent Metadata"
            "jpg", "jpeg" -> "JPEG Image"
            "png" -> "PNG Image"
            "webp" -> "WebP Image"
            "avif" -> "AVIF Image"
            "gif" -> "GIF Animation"
            "heic", "heif" -> "HEIF Image"
            "svg" -> "SVG Vector"
            else -> when {
                mime.startsWith("video/") -> "${mime.substringAfter('/').uppercase()} Video"
                mime.startsWith("audio/") -> "${mime.substringAfter('/').uppercase()} Audio"
                mime.startsWith("image/") -> "${mime.substringAfter('/').uppercase()} Image"
                mime == "application/pdf" -> "PDF Document"
                mime == "application/zip" -> "ZIP Archive"
                mime == "application/dash+xml" -> "MPEG-DASH Stream"
                mime.contains("mpegurl") -> "HLS Stream"
                ext.isNotBlank() && ext.length <= 6 -> "${ext.uppercase()} File"
                else -> "Binary File"
            }
        }
    }

    private fun classifyByMime(contentType: String): DownloadCategory {
        val mime = contentType.substringBefore(';').trim().lowercase()
        return when {
            mime.startsWith("video/") || mime.contains("mpegurl") || mime == "application/dash+xml" -> DownloadCategory.VIDEO
            mime.startsWith("audio/") -> DownloadCategory.AUDIO
            mime.startsWith("image/") -> DownloadCategory.IMAGE
            mime == "application/vnd.android.package-archive" ||
                mime == "application/x-msdownload" ||
                mime == "application/x-apple-diskimage" -> DownloadCategory.APP
            mime in setOf(
                "application/zip",
                "application/x-7z-compressed",
                "application/x-rar-compressed",
                "application/vnd.rar",
                "application/gzip",
                "application/x-gzip",
                "application/x-tar",
                "application/x-xz",
                "application/zstd",
                "application/x-bzip2",
                "application/x-iso9660-image"
            ) -> DownloadCategory.ARCHIVE
            mime == "application/pdf" ||
                mime == "application/epub+zip" ||
                mime.startsWith("text/") ||
                mime.contains("word") ||
                mime.contains("spreadsheet") ||
                mime.contains("presentation") -> DownloadCategory.DOCUMENT
            else -> DownloadCategory.OTHER
        }
    }
}

@Immutable
@Entity(
    tableName = "download_tasks",
    indices = [Index(value = ["status"]), Index(value = ["createdAt"])]
)
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val finalUrl: String = url,
    val fileName: String,
    val category: DownloadCategory = DownloadCategory.OTHER,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val segmentCount: Int = 12,
    val supportsRanges: Boolean = false,
    val etag: String = "",
    val mimeType: String = "application/octet-stream",
    val savePath: String = "",
    val mediaStoreUri: String = "",
    val userAgent: String = UserAgentPreset.CHROME_ANDROID_15.value,
    val referer: String = "",
    val cookieHeader: String = "",
    val isHlsStream: Boolean = false,
    val isDashStream: Boolean = false,
    val streamConfigJson: String = "",
    val expectedChecksum: String = "",
    val computedSha256: String = "",
    val errorMessage: String = "",
    val peakSpeedBytesPerSec: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long = 0L,
    val priority: Int = 0,
    val mirrorUrlsJson: String = ""
) {
    val taskPriority: TaskPriority
        get() = TaskPriority.fromValue(priority)

    fun mirrorUrlList(): List<String> {
        if (mirrorUrlsJson.isBlank()) return emptyList()
        return mirrorUrlsJson
            .lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
            .toList()
    }
}

@Immutable
@Entity(
    tableName = "download_segments",
    foreignKeys = [
        ForeignKey(
            entity = DownloadTaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["taskId"])]
)
data class DownloadSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val currentByte: Long,
    val state: SegmentState = SegmentState.PENDING
) {
    val totalBytes: Long
        get() = if (endByte >= startByte) (endByte - startByte + 1L) else 0L

    val downloadedBytes: Long
        get() = (currentByte - startByte).coerceAtLeast(0L)

    val progressFraction: Float
        get() {
            val total = totalBytes
            return if (total <= 0L) 0f else (downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }
}

@Immutable
data class TaskWithSegments(
    @Embedded val task: DownloadTaskEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "taskId"
    )
    val segments: List<DownloadSegmentEntity>
)

@Immutable
data class ProbeResult(
    val originalUrl: String,
    val finalUrl: String,
    val suggestedFileName: String,
    val contentLength: Long,
    val supportsRanges: Boolean,
    val mimeType: String,
    val etag: String,
    val category: DownloadCategory,
    val isHtmlPage: Boolean = false,
    val isHlsStream: Boolean = false,
    val isDashStream: Boolean = false,
    val isLiveProtocol: Boolean = false,
    val fileTypeLabel: String = "",
    val protocolLabel: String = "",
    val videoCodec: String = "",
    val audioCodec: String = "",
    val resolutionLabel: String = "",
    val durationSeconds: Double = -1.0,
    val bitrateLabel: String = "",
    val qualityBadge: String = "",
    val containerFormat: String = "",
    val isHdr: Boolean = false
) {
    val isAdaptiveStream: Boolean get() = isHlsStream || isDashStream
    val codecSummary: String
        get() = listOf(videoCodec, audioCodec).filter { it.isNotBlank() }.joinToString(" + ")
}

@Immutable
data class ParsedLinkEntry(
    val url: String,
    val explicitFileName: String = "",
    val expectedChecksum: String = "",
    val mirrorUrls: List<String> = emptyList()
)

@Immutable
data class SniffedResource(
    val url: String,
    val fileName: String,
    val mimeType: String,
    val contentLength: Long = -1L,
    val category: DownloadCategory,
    val referer: String = "",
    val cookies: String = "",
    val userAgent: String = "",
    val isStream: Boolean = false,
    val isDash: Boolean = false,
    val isLiveProtocol: Boolean = false,
    val isPopupCapture: Boolean = false,
    val mediaHint: String = "",
    val detectedAt: Long = System.currentTimeMillis()
)

@Immutable
data class ParsedCurlCommand(
    val url: String,
    val userAgent: String = "",
    val referer: String = "",
    val cookieHeader: String = "",
    val explicitFileName: String = ""
)

enum class ArticleExportFormat(val label: String, val extension: String, val mimeType: String) {
    PDF("PDF", "pdf", "application/pdf"),
    READER_HTML("Clean HTML", "html", "text/html"),
    MARKDOWN("Markdown", "md", "text/markdown"),
    PLAIN_TEXT("Plain Text", "txt", "text/plain")
}

enum class ArticlePdfTheme(val label: String) {
    CLEAN_LIGHT("Print White"),
    WARM_SEPIA("Warm Sepia"),
    AMOLED_DARK("AMOLED Dark")
}

enum class ArticleFontScale(val label: String, val multiplier: Float) {
    COMPACT("Compact", 0.90f),
    STANDARD("Standard", 1.0f),
    LARGE("Large", 1.18f)
}

@Immutable
data class ArticleExportOptions(
    val fileName: String,
    val format: ArticleExportFormat = ArticleExportFormat.PDF,
    val pdfTheme: ArticlePdfTheme = ArticlePdfTheme.CLEAN_LIGHT,
    val fontScale: ArticleFontScale = ArticleFontScale.STANDARD,
    val includeImages: Boolean = true,
    val includeSourceFooter: Boolean = true
)

sealed interface ArticleBlock {
    @Immutable
    data class Heading(val level: Int, val text: String) : ArticleBlock

    @Immutable
    data class Paragraph(val text: String) : ArticleBlock

    @Immutable
    data class BlockQuote(val text: String) : ArticleBlock

    @Immutable
    data class ListItem(val bullet: String, val text: String) : ArticleBlock

    @Immutable
    data class CodeBlock(val text: String) : ArticleBlock

    @Immutable
    data class TableBlock(val rows: List<List<String>>) : ArticleBlock

    @Immutable
    data class ImageBlock(val url: String, val caption: String = "") : ArticleBlock

    data object Divider : ArticleBlock
}

@Immutable
data class ExtractedArticle(
    val title: String,
    val byline: String = "",
    val siteName: String = "",
    val publishedDate: String = "",
    val sourceUrl: String = "",
    val leadImageUrl: String = "",
    val excerpt: String = "",
    val blocks: List<ArticleBlock> = emptyList(),
    val wordCount: Int = 0,
    val estimatedReadMinutes: Int = 1,
    val imageCount: Int = 0
)

enum class StreamProtocol(val label: String) {
    HLS("HLS"),
    LL_HLS("LL-HLS"),
    DASH("DASH"),
    RTMP("RTMP"),
    RTSP("RTSP"),
    LIVE_STREAM("Live Stream"),
    DIRECT("Direct")
}

@Immutable
@Serializable
data class StreamVideoVariant(
    val id: String,
    val label: String,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 0f,
    val bandwidthBps: Long = 0L,
    val codecs: String = "",
    val codecBadge: String = "",
    val estimatedBytes: Long = -1L,
    val mediaUrl: String = "",
    val audioGroupId: String = "",
    val mimeType: String = "video/mp4",
    val hasEmbeddedAudio: Boolean = true,
    val dashRepresentationId: String = ""
)

@Immutable
@Serializable
data class StreamAudioTrack(
    val id: String,
    val label: String,
    val language: String = "",
    val bandwidthBps: Long = 0L,
    val codecs: String = "",
    val codecBadge: String = "",
    val channels: String = "",
    val estimatedBytes: Long = -1L,
    val mediaUrl: String = "",
    val groupId: String = "",
    val isDefault: Boolean = false,
    val mimeType: String = "audio/mp4",
    val dashRepresentationId: String = ""
)

@Immutable
data class StreamManifestInfo(
    val sourceUrl: String,
    val protocol: StreamProtocol,
    val suggestedTitle: String,
    val durationSeconds: Double = -1.0,
    val videoVariants: List<StreamVideoVariant> = emptyList(),
    val audioTracks: List<StreamAudioTrack> = emptyList(),
    val isLive: Boolean = false,
    val isLowLatency: Boolean = false,
    val isDrmProtected: Boolean = false,
    val fileTypeLabel: String = "",
    val userAgent: String = "",
    val referer: String = "",
    val cookieHeader: String = ""
)

@Immutable
@Serializable
data class StreamSelectionSpec(
    val protocol: StreamProtocol = StreamProtocol.HLS,
    val videoVariantId: String = "",
    val videoMediaUrl: String = "",
    val videoCodecBadge: String = "",
    val videoLabel: String = "",
    val audioTrackId: String = "",
    val audioMediaUrl: String = "",
    val audioCodecBadge: String = "",
    val audioOnly: Boolean = false,
    val outputContainer: String = "mp4",
    val estimatedTotalBytes: Long = -1L
)

