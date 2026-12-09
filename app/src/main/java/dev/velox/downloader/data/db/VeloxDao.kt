package dev.velox.downloader.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import dev.velox.downloader.data.model.BrowserHistoryEntity
import dev.velox.downloader.data.model.CustomModelEntity
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadSegmentEntity
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.ModelRole
import dev.velox.downloader.data.model.SegmentState
import dev.velox.downloader.data.model.TaskWithSegments
import kotlinx.coroutines.flow.Flow

data class SegmentCheckpoint(
    val segmentId: Long,
    val currentByte: Long,
    val endByte: Long,
    val state: SegmentState
)

@Dao
interface VeloxDao {

    @Transaction
    @Query("SELECT * FROM download_tasks ORDER BY createdAt DESC")
    fun observeAllTasksWithSegments(): Flow<List<TaskWithSegments>>

    @Transaction
    @Query("SELECT * FROM download_tasks WHERE id = :taskId")
    suspend fun getTaskWithSegments(taskId: Long): TaskWithSegments?

    @Query("SELECT * FROM download_tasks WHERE id = :taskId")
    suspend fun getTaskById(taskId: Long): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE url = :url LIMIT 1")
    suspend fun findTaskByUrl(url: String): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks")
    suspend fun getAllTasksSnapshot(): List<DownloadTaskEntity>

    @Query("UPDATE download_tasks SET savePath = '' WHERE id = :taskId")
    suspend fun clearTaskSavePath(taskId: Long)

    @Query("SELECT * FROM download_tasks WHERE status = :status ORDER BY priority DESC, createdAt ASC")
    suspend fun getTasksByStatus(status: DownloadStatus): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status IN ('DOWNLOADING', 'PROBING', 'MUXING')")
    suspend fun getRunningTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_segments WHERE taskId = :taskId ORDER BY segmentIndex ASC")
    suspend fun getSegmentsForTask(taskId: Long): List<DownloadSegmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: DownloadTaskEntity): Long

    @Update
    suspend fun updateTask(task: DownloadTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegment(segment: DownloadSegmentEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegments(segments: List<DownloadSegmentEntity>)

    @Query("DELETE FROM download_segments WHERE taskId = :taskId")
    suspend fun deleteSegmentsForTask(taskId: Long)

    @Query(
        "UPDATE download_segments SET currentByte = :currentByte, endByte = :endByte, state = :state WHERE id = :segmentId"
    )
    suspend fun updateSegmentProgress(
        segmentId: Long,
        currentByte: Long,
        endByte: Long,
        state: SegmentState
    )

    @Query(
        "UPDATE download_tasks SET downloadedBytes = :downloadedBytes, peakSpeedBytesPerSec = CASE WHEN :speed > peakSpeedBytesPerSec THEN :speed ELSE peakSpeedBytesPerSec END WHERE id = :taskId"
    )
    suspend fun updateTaskProgress(taskId: Long, downloadedBytes: Long, speed: Long)

    /**
     * Commits task progress and all segment offsets in a single atomic SQLite transaction
     * to avoid 32+ separate invalidations per checkpoint (massive smoothness & battery win).
     */
    @Transaction
    suspend fun checkpointTaskAndSegments(
        taskId: Long,
        downloadedBytes: Long,
        speed: Long,
        segments: List<SegmentCheckpoint>
    ) {
        updateTaskProgress(taskId, downloadedBytes, speed)
        for (seg in segments) {
            updateSegmentProgress(seg.segmentId, seg.currentByte, seg.endByte, seg.state)
        }
    }

    /**
     * Atomically shrinks the victim segment's endByte and inserts the newly stolen tail slice
     * in a single SQLite transaction so pause/crash can never create overlapping ranges.
     */
    @Transaction
    suspend fun persistWorkSteal(
        victimId: Long,
        victimCurrentByte: Long,
        victimNewEndByte: Long,
        victimState: SegmentState,
        stolenSegment: DownloadSegmentEntity
    ): Long {
        updateSegmentProgress(victimId, victimCurrentByte, victimNewEndByte, victimState)
        return insertSegment(stolenSegment)
    }

    @Query("UPDATE download_tasks SET status = :status, errorMessage = :errorMessage WHERE id = :taskId")
    suspend fun updateTaskStatus(taskId: Long, status: DownloadStatus, errorMessage: String = "")

    @Query("UPDATE download_tasks SET url = :newUrl, finalUrl = :newUrl, errorMessage = '' WHERE id = :taskId")
    suspend fun updateTaskUrl(taskId: Long, newUrl: String)

    @Query("UPDATE download_tasks SET fileName = :fileName, savePath = :savePath, category = :category WHERE id = :taskId")
    suspend fun updateTaskFileName(
        taskId: Long,
        fileName: String,
        savePath: String,
        category: DownloadCategory
    )

    @Query(
        "UPDATE download_tasks SET status = 'COMPLETED', downloadedBytes = :finalBytes, totalBytes = :finalBytes, savePath = :savePath, mediaStoreUri = :mediaStoreUri, completedAt = :completedAt, errorMessage = '' WHERE id = :taskId"
    )
    suspend fun markTaskCompleted(
        taskId: Long,
        finalBytes: Long,
        savePath: String,
        mediaStoreUri: String,
        completedAt: Long
    )

    @Query("UPDATE download_tasks SET computedSha256 = :sha256 WHERE id = :taskId")
    suspend fun updateComputedSha256(taskId: Long, sha256: String)

    @Query("DELETE FROM download_tasks WHERE id = :taskId")
    suspend fun deleteTaskById(taskId: Long)

    @Query("DELETE FROM download_tasks WHERE status = 'COMPLETED'")
    suspend fun deleteCompletedTasks()

    @Query("UPDATE download_tasks SET priority = :priority, status = CASE WHEN status = 'PAUSED' OR status = 'FAILED' THEN 'QUEUED' ELSE status END, errorMessage = '' WHERE id = :taskId")
    suspend fun updateTaskPriorityAndQueue(taskId: Long, priority: Int)

    @Query("UPDATE download_tasks SET priority = :priority WHERE id = :taskId")
    suspend fun updateTaskPriority(taskId: Long, priority: Int)

    @Query("UPDATE download_tasks SET mirrorUrlsJson = :mirrorUrlsJson WHERE id = :taskId")
    suspend fun updateTaskMirrorUrls(taskId: Long, mirrorUrlsJson: String)

    @Query("UPDATE download_tasks SET expectedChecksum = :expectedChecksum WHERE id = :taskId")
    suspend fun updateExpectedChecksum(taskId: Long, expectedChecksum: String)

    @Query("UPDATE download_tasks SET status = 'PAUSED', errorMessage = :reason WHERE status IN ('DOWNLOADING', 'PROBING', 'MUXING', 'QUEUED')")
    suspend fun pauseAllActiveTasksInDb(reason: String = "")

    // Browser History with automatic oldest-entry deletion
    @Query("SELECT * FROM browser_history ORDER BY visitedAt DESC LIMIT :limit")
    fun observeBrowserHistory(limit: Int = MAX_BROWSER_HISTORY_ENTRIES): Flow<List<BrowserHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBrowserHistory(entry: BrowserHistoryEntity)

    @Query(
        "DELETE FROM browser_history WHERE id NOT IN (SELECT id FROM browser_history ORDER BY visitedAt DESC LIMIT :maxEntries)"
    )
    suspend fun pruneOldestBrowserHistory(maxEntries: Int = MAX_BROWSER_HISTORY_ENTRIES)

    @Transaction
    suspend fun recordBrowserVisitAndPrune(
        entry: BrowserHistoryEntity,
        maxEntries: Int = MAX_BROWSER_HISTORY_ENTRIES
    ) {
        upsertBrowserHistory(entry)
        pruneOldestBrowserHistory(maxEntries)
    }

    @Query("DELETE FROM browser_history WHERE id = :id")
    suspend fun deleteBrowserHistoryEntry(id: Long)

    @Query("DELETE FROM browser_history")
    suspend fun clearAllBrowserHistory()

    // Multi-Source Custom Models (AI Analyzers & Custom Site Extractors)
    @Query("SELECT * FROM custom_models ORDER BY isDefault DESC, isBuiltIn DESC, createdAt DESC")
    fun observeAllCustomModels(): Flow<List<CustomModelEntity>>

    @Query("SELECT * FROM custom_models ORDER BY isDefault DESC, isBuiltIn DESC, createdAt DESC")
    suspend fun getCustomModelsSnapshot(): List<CustomModelEntity>

    @Query("SELECT * FROM custom_models WHERE id = :id")
    suspend fun getCustomModelById(id: Long): CustomModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomModel(model: CustomModelEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomModels(models: List<CustomModelEntity>)

    @Update
    suspend fun updateCustomModel(model: CustomModelEntity)

    @Query("DELETE FROM custom_models WHERE id = :id")
    suspend fun deleteCustomModel(id: Long)

    @Query("UPDATE custom_models SET isDefault = 0 WHERE role = :role")
    suspend fun clearDefaultModelForRole(role: ModelRole)

    @Query("UPDATE custom_models SET isDefault = 1, isEnabled = 1 WHERE id = :id")
    suspend fun setDefaultModel(id: Long)

    @Transaction
    suspend fun setExclusiveDefaultModel(id: Long, role: ModelRole) {
        clearDefaultModelForRole(role)
        setDefaultModel(id)
    }

    companion object {
        const val MAX_BROWSER_HISTORY_ENTRIES = 250
    }
}
