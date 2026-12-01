package dev.velox.downloader.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadSegmentEntity
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.SegmentState
import dev.velox.downloader.data.model.TaskWithSegments
import kotlinx.coroutines.flow.Flow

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

    @Query("SELECT * FROM download_tasks WHERE status = :status ORDER BY createdAt ASC")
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

    @Query("UPDATE download_tasks SET createdAt = :priorityTimestamp, status = 'QUEUED', errorMessage = '' WHERE id = :taskId")
    suspend fun prioritizeQueuedTask(taskId: Long, priorityTimestamp: Long)

    @Query("UPDATE download_tasks SET status = 'PAUSED', errorMessage = :reason WHERE status IN ('DOWNLOADING', 'PROBING', 'MUXING', 'QUEUED')")
    suspend fun pauseAllActiveTasksInDb(reason: String = "")
}
