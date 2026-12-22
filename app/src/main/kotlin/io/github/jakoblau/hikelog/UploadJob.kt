package io.github.jakoblau.hikelog

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlin.concurrent.thread

/** Uploads finished hikes as soon as there is a connection, even if the app is closed or the phone restarts. */
class UploadJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread {
            val retry = uploadPending(HikeStore.get(this))
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    companion object {
        private const val JOB_ID = 1

        fun schedule(context: Context) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, UploadJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
                .build()
            context.getSystemService(JobScheduler::class.java).schedule(job)
        }

        /** Returns true if something has to be tried again later. */
        @Synchronized
        fun uploadPending(
            store: HikeStore,
            send: (Hike) -> Result = { SheetClient.send(store.url, HikeJson.uploadRequest(it, store.key)) },
        ): Boolean {
            if (!store.isConnected) return false
            var retry = false
            // Oldest first, so that the spreadsheet keeps the order of the hikes.
            store.all().filter { it.status == Status.PENDING }.reversed().forEach { hike ->
                when (val result = send(hike)) {
                    is Result.Success -> store.update(hike.id) {
                        it.copy(status = Status.UPLOADED, message = result.answer.optString("warning"))
                    }
                    is Result.Retry -> {
                        retry = true
                        store.update(hike.id) { it.copy(message = result.reason) }
                    }
                    is Result.Rejected -> store.update(hike.id) { it.copy(status = Status.FAILED, message = result.reason) }
                }
            }
            return retry
        }
    }
}
