package dev.velox.downloader.engine

import androidx.compose.runtime.Immutable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class LiveSegmentSnapshot(
    val segmentId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val currentByte: Long,
    val active: Boolean
) {
    val totalBytes: Long get() = if (endByte >= startByte) (endByte - startByte + 1L) else 0L
    val downloadedBytes: Long get() = (currentByte - startByte).coerceAtLeast(0L)
    val progress: Float get() = if (totalBytes <= 0L) 0f else (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

@Immutable
data class TaskLiveMetrics(
    val taskId: Long,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val activeThreads: Int,
    val speedHistory: List<Long>,
    val segments: List<LiveSegmentSnapshot>
)

@Immutable
data class EngineTelemetry(
    val aggregateSpeedBytesPerSec: Long = 0L,
    val activeTaskCount: Int = 0,
    val activeThreadCount: Int = 0,
    val aggregateSpeedHistory: List<Long> = emptyList(),
    val taskMetrics: Map<Long, TaskLiveMetrics> = emptyMap()
)

class SpeedTracker(private val historyCapacity: Int = 36) {

    private class RingBuffer(private val capacity: Int) {
        private val buffer = LongArray(capacity)
        private var size = 0
        private var head = 0

        @Synchronized
        fun push(value: Long) {
            buffer[head] = value
            head = (head + 1) % capacity
            if (size < capacity) size++
        }

        @Synchronized
        fun snapshot(): List<Long> {
            if (size == 0) return emptyList()
            val list = ArrayList<Long>(size)
            val start = if (size == capacity) head else 0
            for (i in 0 until size) {
                list.add(buffer[(start + i) % capacity])
            }
            return list
        }

        @Synchronized
        fun clear() {
            size = 0
            head = 0
        }
    }

    private val globalBytesAccumulator = AtomicLong(0L)
    private val taskBytesAccumulators = ConcurrentHashMap<Long, AtomicLong>()
    private val taskSpeedHistories = ConcurrentHashMap<Long, RingBuffer>()
    private val taskSmoothedSpeeds = ConcurrentHashMap<Long, Long>()
    private val globalHistory = RingBuffer(historyCapacity)
    @Volatile
    private var globalSmoothedSpeed: Long = 0L

    fun recordBytes(taskId: Long, deltaBytes: Long) {
        if (deltaBytes <= 0L) return
        globalBytesAccumulator.addAndGet(deltaBytes)
        taskBytesAccumulators.computeIfAbsent(taskId) { AtomicLong(0L) }.addAndGet(deltaBytes)
    }

    fun sampleInterval(
        intervalMs: Long,
        activeTaskIds: Set<Long>
    ): Pair<Long, Map<Long, Pair<Long, List<Long>>>> {
        val safeIntervalMs = intervalMs.coerceAtLeast(100L)
        val rawGlobalDelta = globalBytesAccumulator.getAndSet(0L)
        val instantGlobalSpeed = (rawGlobalDelta * 1000L) / safeIntervalMs
        globalSmoothedSpeed = if (activeTaskIds.isEmpty()) {
            0L
        } else if (globalSmoothedSpeed == 0L) {
            instantGlobalSpeed
        } else {
            ((globalSmoothedSpeed * 3L) + (instantGlobalSpeed * 7L)) / 10L
        }
        globalHistory.push(globalSmoothedSpeed)

        val perTask = HashMap<Long, Pair<Long, List<Long>>>(activeTaskIds.size)
        for (taskId in activeTaskIds) {
            val delta = taskBytesAccumulators[taskId]?.getAndSet(0L) ?: 0L
            val instant = (delta * 1000L) / safeIntervalMs
            val prev = taskSmoothedSpeeds[taskId] ?: 0L
            val smoothed = if (prev == 0L) instant else ((prev * 3L) + (instant * 7L)) / 10L
            taskSmoothedSpeeds[taskId] = smoothed
            val history = taskSpeedHistories.computeIfAbsent(taskId) { RingBuffer(historyCapacity) }
            history.push(smoothed)
            perTask[taskId] = smoothed to history.snapshot()
        }

        // Remove inactive task accumulators cleanly
        taskBytesAccumulators.keys.removeIf { it !in activeTaskIds }
        taskSmoothedSpeeds.keys.removeIf { it !in activeTaskIds }

        return globalSmoothedSpeed to perTask
    }

    fun globalHistorySnapshot(): List<Long> = globalHistory.snapshot()

    fun clearTask(taskId: Long) {
        taskBytesAccumulators.remove(taskId)
        taskSmoothedSpeeds.remove(taskId)
        taskSpeedHistories.remove(taskId)
    }
}
