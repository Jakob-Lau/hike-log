package io.github.jakoblau.hikelog

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlin.concurrent.thread

/** Uploads finished and edited hikes as soon as there is a connection, even if the app is closed or the phone restarts. */
class UploadJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread {
            val store = HikeStore.get(this)
            val api = GoogleAccess.api(this, store)
            val retry = uploadPending(store, api::save) or uploadEdits(store, api::save)
            // The new hikes are part of the list from the spreadsheet from now on. If this fails, the next start catches up.
            if (!retry && store.isConnected) runCatching { store.replaceSheetHikes(Layout.hikes(api.read())) }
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
        fun uploadPending(store: HikeStore, save: (Hike) -> Unit): Boolean {
            if (!store.isConnected) return false
            var retry = false
            // Oldest first, so that the spreadsheet keeps the order of the hikes.
            store.all().filter { it.status == Status.PENDING }.reversed().forEach { hike ->
                try {
                    save(hike)
                    store.update(hike.id) { it.copy(status = Status.UPLOADED, message = "") }
                } catch (e: SheetsException) {
                    retry = retry || e.retry
                    store.update(hike.id) { it.copy(status = if (e.retry) Status.PENDING else Status.FAILED, message = e.message ?: "") }
                }
            }
            return retry
        }

        /** Returns true if something has to be tried again later. */
        @Synchronized
        fun uploadEdits(store: HikeStore, save: (SheetEdit) -> Unit): Boolean {
            if (!store.isConnected) return false
            var retry = false
            store.pendingEdits().forEach { edit ->
                try {
                    save(edit)
                    store.finishEdit(edit)
                } catch (e: SheetsException) {
                    retry = retry || e.retry
                    store.failEdit(edit, e.message ?: "", e.retry)
                }
            }
            return retry
        }
    }
}
