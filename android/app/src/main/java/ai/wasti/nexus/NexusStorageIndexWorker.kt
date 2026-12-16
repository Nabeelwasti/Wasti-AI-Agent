package ai.wasti.nexus

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Schedules one bounded, encrypted-index page at a time as user-initiated background work. */
internal object NexusStorageIndexWork {
    internal const val UNIQUE_WORK_NAME = "nexus-shared-storage-index-v1"
    private const val PREFS = "nexus-storage-index-work"
    private const val CANCEL_REQUESTED = "cancel_requested"

    internal fun constraints(): Constraints = Constraints.Builder()
        .setRequiresBatteryNotLow(true)
        .setRequiresStorageNotLow(true)
        .build()

    fun enqueue(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(CANCEL_REQUESTED, false).commit()
        val request = OneTimeWorkRequestBuilder<NexusStorageIndexWorker>()
            .setInputData(Data.Builder().putLong(NexusStorageIndexWorker.KEY_START_OFFSET, 0L).build())
            .setConstraints(constraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(UNIQUE_WORK_NAME)
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /** Graceful cancellation: let the current page commit its encrypted index/checkpoint. */
    fun cancel(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(CANCEL_REQUESTED, true).commit()
    }

    internal fun isCancellationRequested(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(CANCEL_REQUESTED, false)
}

internal class NexusStorageIndexWorker(
    appContext: Context,
    parameters: WorkerParameters
) : CoroutineWorker(appContext, parameters) {
    companion object {
        const val KEY_START_OFFSET = "start_offset"
        private const val KEY_NEXT_OFFSET = "next_offset"
        private const val KEY_VISITED = "entries_visited"
        private const val KEY_EXTRACTED = "files_extracted"
        private const val NOTIFICATION_CHANNEL = "nexus-storage-index"
        private const val NOTIFICATION_ID = 7302
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo("Preparing a local encrypted storage index…")

    override suspend fun doWork(): Result {
        if (!NexusFileSearch.hasAccess()) {
            return Result.failure(Data.Builder()
                .putString("error", "All files access is required. Grant it in NEXUS Settings and start indexing again.")
                .build())
        }
        if (NexusStorageIndexWork.isCancellationRequested(applicationContext)) return Result.success()
        return try {
            setForeground(createForegroundInfo("Indexing accessible shared storage locally…"))
            val requestedOffset = inputData.getLong(KEY_START_OFFSET, 0L)
            val page = withContext(Dispatchers.IO) {
                NexusStorageKnowledgeScanner.scan(
                    applicationContext,
                    startOffset = requestedOffset,
                    budget = NexusStorageKnowledgeScanner.BACKGROUND_BUDGET,
                    onProgress = { visited, extracted ->
                        if (visited % 25 == 0) {
                            setProgressAsync(Data.Builder()
                                .putInt(KEY_VISITED, visited)
                                .putInt(KEY_EXTRACTED, extracted)
                                .build())
                        }
                    },
                    shouldCancel = {
                        isStopped || NexusStorageIndexWork.isCancellationRequested(applicationContext)
                    }
                )
            }
            setProgress(Data.Builder()
                .putLong(KEY_NEXT_OFFSET, page.nextOffset)
                .putInt(KEY_VISITED, page.entriesVisited)
                .putInt(KEY_EXTRACTED, page.filesExtracted)
                .putInt("index_updated", page.filesAddedOrUpdatedInIndex)
                .putBoolean("has_more", page.hasMore)
                .build())
            setForeground(createForegroundInfo(
                "Indexed ${page.filesExtracted} files from ${page.entriesVisited} entries."
            ))
            if (NexusStorageKnowledgeScanner.shouldScheduleNextPage(
                    hasMore = page.hasMore,
                    workerStopped = isStopped,
                    cancellationRequested = NexusStorageIndexWork.isCancellationRequested(applicationContext)
                )
            ) {
                val next = OneTimeWorkRequestBuilder<NexusStorageIndexWorker>()
                    .setInputData(Data.Builder().putLong(KEY_START_OFFSET, page.nextOffset).build())
                    .setConstraints(NexusStorageIndexWork.constraints())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .addTag(NexusStorageIndexWork.UNIQUE_WORK_NAME)
                    .build()
                WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                    NexusStorageIndexWork.UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.APPEND_OR_REPLACE,
                    next
                )
            }
            Result.success(Data.Builder()
                .putLong(KEY_NEXT_OFFSET, page.nextOffset)
                .putInt(KEY_VISITED, page.entriesVisited)
                .putInt(KEY_EXTRACTED, page.filesExtracted)
                .putBoolean("has_more", page.hasMore)
                .build())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NexusStorageKnowledgeScanner.resetActiveSessionAfterFailure()
            if (runAttemptCount < 2 && !NexusStorageIndexWork.isCancellationRequested(applicationContext)) {
                Result.retry()
            } else {
                Result.failure(Data.Builder().putString("error", error.message.orEmpty().take(500)).build())
            }
        }
    }

    private fun createForegroundInfo(message: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(
                NOTIFICATION_CHANNEL, "NEXUS storage indexing", NotificationManager.IMPORTANCE_LOW
            ))
        }
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("WASTI NEXUS · Local storage index")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(NOTIFICATION_ID, notification)
    }
}
