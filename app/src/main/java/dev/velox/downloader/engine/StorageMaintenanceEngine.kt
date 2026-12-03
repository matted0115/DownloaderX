package dev.velox.downloader.engine

import dev.velox.downloader.data.db.VeloxDao
import dev.velox.downloader.data.model.DownloadStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Modular Storage & Cache Maintenance Engine:
 * - Reclaims duplicate private files once verified in public Downloads/DownloaderX
 * - Purges orphaned .veloxpart and stale stream caches safely without touching active tasks
 * - Shreds WebView disk caches, cookies, and temporary staging files
 */
class StorageMaintenanceEngine(
    private val dao: VeloxDao,
    private val storage: StorageHelper
) {

    suspend fun inspectStorageBreakdown(): StorageBreakdown = withContext(Dispatchers.IO) {
        storage.inspectStorageBreakdown()
    }

    suspend fun reclaimAppStorage(hasActiveDownloads: Boolean): StorageCleanupReport = withContext(Dispatchers.IO) {
        val allTasks = dao.getAllTasksSnapshot()
        val retainedCanonPaths = HashSet<String>()
        val activePartCanonPaths = HashSet<String>()
        val retainedStreamCacheCanonPaths = HashSet<String>()
        var deduplicated = 0
        var reclaimedBytes = 0L

        for (task in allTasks) {
            if (task.status == DownloadStatus.COMPLETED && task.mediaStoreUri.isNotBlank() && task.savePath.isNotBlank()) {
                val localFile = File(task.savePath)
                if (localFile.exists() && storage.isInsideDownloadsDir(localFile) && storage.isMediaStoreUriReadable(task.mediaStoreUri)) {
                    val bytes = localFile.length()
                    if (runCatching { localFile.delete() }.getOrDefault(false)) {
                        reclaimedBytes += bytes
                        deduplicated++
                    }
                    dao.clearTaskSavePath(task.id)
                    continue
                }
            }

            if (task.savePath.isNotBlank()) {
                val f = File(task.savePath)
                if (task.status == DownloadStatus.COMPLETED) {
                    retainedCanonPaths.add(runCatching { f.canonicalPath }.getOrDefault(f.absolutePath))
                } else {
                    val part = storage.partFileFor(task.savePath)
                    activePartCanonPaths.add(runCatching { part.canonicalPath }.getOrDefault(part.absolutePath))
                    storage.streamCacheDirsForTask(task.id).forEach { dir ->
                        retainedStreamCacheCanonPaths.add(runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath))
                    }
                }
            }
        }

        val (orphanFiles, orphanBytes) = storage.purgeOrphanedPrivateFiles(
            retainedCanonicalPaths = retainedCanonPaths,
            activePartCanonicalPaths = activePartCanonPaths,
            hasActiveDownloads = hasActiveDownloads,
            retainedStreamCacheCanonicalPaths = retainedStreamCacheCanonPaths
        )
        val (cacheFiles, cacheBytes) = storage.purgeAppCaches()

        StorageCleanupReport(
            reclaimedBytes = reclaimedBytes + orphanBytes + cacheBytes,
            deletedFilesCount = deduplicated + orphanFiles + cacheFiles,
            deduplicatedTasksCount = deduplicated
        )
    }

    suspend fun clearIncompleteTempFiles(hasActiveDownloads: Boolean): Int = withContext(Dispatchers.IO) {
        val activePartPaths = dao.getAllTasksSnapshot()
            .filter { it.status.isActive || it.status == DownloadStatus.PAUSED }
            .mapNotNull { t -> t.savePath.takeIf { it.isNotBlank() }?.let { storage.partFileFor(it).absolutePath } }
            .toSet()
        storage.clearOrphanedTempFiles(activePartPaths, hasActiveDownloads)
    }

    suspend fun shredBrowserData(clearCookiesAndSiteData: Boolean = true): Pair<Int, Long> =
        withContext(Dispatchers.IO) {
            storage.purgeWebViewStorageAndCache(clearCookiesAndSiteData)
        }

    suspend fun deepCleanAppData(hasActiveDownloads: Boolean): StorageCleanupReport = withContext(Dispatchers.IO) {
        val baseReport = reclaimAppStorage(hasActiveDownloads)
        val (browserCount, browserBytes) = storage.purgeWebViewStorageAndCache(clearCookiesAndSiteData = true)
        StorageCleanupReport(
            reclaimedBytes = baseReport.reclaimedBytes + browserBytes,
            deletedFilesCount = baseReport.deletedFilesCount + browserCount,
            deduplicatedTasksCount = baseReport.deduplicatedTasksCount
        )
    }
}
