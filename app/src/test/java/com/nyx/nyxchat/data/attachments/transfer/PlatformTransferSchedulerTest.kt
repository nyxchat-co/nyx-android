package com.nyx.nyxchat.data.attachments.transfer

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [PlatformTransferScheduler] (`docs/protocols/attachments.md`, "On the device"): one fixed
 * user-initiated job id per direction on API 34+, one fixed unique work name below, and nothing a
 * message, an attachment or a blob could be found by: no input data, no tag of our own, no extras.
 * WorkManager's job ids stay clear of the fixed ones.
 *
 * API 26–33 and API 34 are modelled through the scheduler's SDK seam; Robolectric runs the cached
 * levels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class PlatformTransferSchedulerTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val enqueued = mutableListOf<Triple<String, ExistingWorkPolicy, OneTimeWorkRequest>>()
    private val cancelledWork = mutableListOf<String>()
    private var preparationsStarted = 0
    private var preparationsStopped = 0
    private var preparationAllowed = true

    private fun scheduler(sdkInt: Int) = PlatformTransferScheduler(
        context = context,
        sdkInt = sdkInt,
        enqueueWork = { name, policy, request -> enqueued += Triple(name, policy, request) },
        cancelWork = { cancelledWork += it },
        startPreparation = {
            preparationsStarted++
            preparationAllowed
        },
        stopPreparation = { preparationsStopped++ },
    )

    private fun pendingJobs(): List<JobInfo> = context.getSystemService(JobScheduler::class.java).allPendingJobs

    @Test
    @Config(sdk = [35])
    fun `should start the preparation and schedule the upload as a user-initiated job with the fixed id and no extras on API 34+`() {
        // When
        val result = scheduler(sdkInt = 34).schedule(prepare = true, upload = true, estimatedUploadBytes = 483_528)

        // Then
        assertEquals(ScheduleResult.SCHEDULED, result)
        assertEquals(1, preparationsStarted)
        val job = pendingJobs().single()
        assertEquals(PlatformTransferScheduler.UPLOAD_JOB_ID, job.id)
        assertEquals(ComponentName(context, UserTransferJobService::class.java), job.service)
        assertTrue(job.isUserInitiated)
        assertTrue("extras name nothing", job.extras.isEmpty)
        assertTrue("transient extras name nothing", job.transientExtras.isEmpty)
        assertEquals(483_528L, job.estimatedNetworkUploadBytes)
        assertTrue("a data transfer job needs a network", job.requiredNetwork != null)
        assertEquals(emptyList<Triple<String, ExistingWorkPolicy, OneTimeWorkRequest>>(), enqueued)
    }

    @Test
    @Config(sdk = [35])
    fun `should leave the preparation alone when nothing is left to prepare`() {
        // When
        scheduler(sdkInt = 35).schedule(prepare = false, upload = true, estimatedUploadBytes = 1_000)

        // Then
        assertEquals(0, preparationsStarted)
        assertEquals(listOf(PlatformTransferScheduler.UPLOAD_JOB_ID), pendingJobs().map { it.id })
    }

    @Test
    @Config(sdk = [35])
    fun `should report a refused preparation, so the next foregrounding starts it`() {
        // Given - the app is no longer in the foreground
        preparationAllowed = false

        // When / Then
        assertEquals(ScheduleResult.NOT_ALLOWED, scheduler(sdkInt = 34).schedule(prepare = true, upload = true, estimatedUploadBytes = 1_000))
    }

    @Test
    @Config(sdk = [35])
    fun `should leave the upload job alone when only the preparation is asked for on API 34+`() {
        // Given - an upload job pending or running under the fixed id
        val scheduler = scheduler(sdkInt = 35)
        scheduler.schedule(prepare = false, upload = true, estimatedUploadBytes = 1_000)
        val pending = pendingJobs().single()

        // When - a send while its pass runs: the pass takes the upload
        val result = scheduler.schedule(prepare = true, upload = false, estimatedUploadBytes = 2_000)

        // Then - scheduling the id again would stop the pass in flight
        assertEquals(ScheduleResult.SCHEDULED, result)
        assertEquals(1, preparationsStarted)
        assertEquals(1_000L, pendingJobs().single().estimatedNetworkUploadBytes)
        assertEquals(pending.id, pendingJobs().single().id)
    }

    @Test
    @Config(sdk = [30])
    fun `should enqueue one expedited work under the fixed name with no data and no tag of its own below API 34`() {
        // When
        val result = scheduler(sdkInt = 30).schedule(prepare = true, upload = true, estimatedUploadBytes = 1_000)

        // Then
        assertEquals(ScheduleResult.SCHEDULED, result)
        val (name, _, request) = enqueued.single()
        assertEquals(PlatformTransferScheduler.UNIQUE_WORK_NAME, name)
        assertEquals("WorkManager's own class-name tag only", setOf(TransferWorker::class.java.name), request.tags)
        assertEquals(Data.EMPTY, workSpecField(request, "input"))
        assertEquals(true, workSpecField(request, "expedited"))
        assertEquals("the preparation is the service's, which needs no network", 1, preparationsStarted)
        assertEquals(emptyList<JobInfo>(), pendingJobs())
    }

    @Test
    @Config(sdk = [30])
    fun `should read a pick with no work enqueued when there is nothing to upload yet, below API 34`() {
        val result = scheduler(sdkInt = 30).schedule(prepare = true, upload = false, estimatedUploadBytes = 1_000)

        assertEquals(ScheduleResult.SCHEDULED, result)
        assertEquals(1, preparationsStarted)
        assertEquals("a running upload is not replaced for a new pick", emptyList<Triple<String, ExistingWorkPolicy, OneTimeWorkRequest>>(), enqueued)
    }

    @Test
    @Config(sdk = [30])
    fun `should still hand over what is ready when the preparation is refused below API 34`() {
        preparationAllowed = false

        val result = scheduler(sdkInt = 30).schedule(prepare = true, upload = true, estimatedUploadBytes = 1_000)

        assertEquals(ScheduleResult.NOT_ALLOWED, result)
        assertEquals(1, enqueued.size)
    }

    @Test
    @Config(sdk = [30])
    fun `should put a new request in place of the work waiting under the name below API 34`() {
        // When - a send while the last job waits out its back-off; the manager asks only when no
        // pass of this process runs
        scheduler(sdkInt = 30).schedule(prepare = true, upload = true, estimatedUploadBytes = 1_000)

        // Then - replaced and run now; appended, it would wait for the back-off and for its parent
        // to succeed. The queue is in SQLCipher, so the replaced request takes nothing with it.
        assertEquals(ExistingWorkPolicy.REPLACE, enqueued.single().second)
    }

    @Test
    @Config(sdk = [35])
    fun `should start the preparation service for a local pass on API 34+, with no job and no work`() {
        // When
        val result = scheduler(sdkInt = 35).scheduleLocal()

        // Then - the service needs no network, and nothing is uploaded
        assertEquals(ScheduleResult.SCHEDULED, result)
        assertEquals(1, preparationsStarted)
        assertEquals(emptyList<JobInfo>(), pendingJobs())
        assertEquals(emptyList<Triple<String, ExistingWorkPolicy, OneTimeWorkRequest>>(), enqueued)
    }

    @Test
    @Config(sdk = [35])
    fun `should refuse a local pass the platform refuses to start on API 34+`() {
        // Given
        preparationAllowed = false

        // When / Then
        assertEquals(ScheduleResult.NOT_ALLOWED, scheduler(sdkInt = 35).scheduleLocal())
    }

    @Test
    @Config(sdk = [30])
    fun `should enqueue the local work under its own name with no network constraint below API 34`() {
        // When
        val result = scheduler(sdkInt = 30).scheduleLocal()

        // Then - it replaces nothing of the network job, and waits for no connection
        assertEquals(ScheduleResult.SCHEDULED, result)
        val (name, policy, request) = enqueued.single()
        assertEquals(PlatformTransferScheduler.LOCAL_UNIQUE_WORK_NAME, name)
        assertTrue(PlatformTransferScheduler.LOCAL_UNIQUE_WORK_NAME != PlatformTransferScheduler.UNIQUE_WORK_NAME)
        assertEquals(ExistingWorkPolicy.REPLACE, policy)
        assertEquals(setOf(LocalTransferWorker::class.java.name), request.tags)
        assertEquals(Data.EMPTY, workSpecField(request, "input"))
        assertEquals(true, workSpecField(request, "expedited"))
        assertEquals(NetworkType.NOT_REQUIRED, requiredNetwork(request))
        assertEquals(0, preparationsStarted)
    }

    @Test
    @Config(sdk = [30])
    fun `should still require a connection for the network work below API 34`() {
        // When
        scheduler(sdkInt = 30).schedule(prepare = true, upload = true, estimatedUploadBytes = 1_000)

        // Then
        assertEquals(NetworkType.CONNECTED, requiredNetwork(enqueued.single().third))
    }

    @Test
    @Config(sdk = [35])
    fun `should schedule a tapped download as a user-initiated job with the fixed download id and no extras on API 34+`() {
        // Given - an upload job pending under its own id
        val scheduler = scheduler(sdkInt = 35)
        scheduler.schedule(prepare = false, upload = true, estimatedUploadBytes = 1_000)

        // When
        val result = scheduler.scheduleDownload(estimatedDownloadBytes = 483_528)

        // Then - a second job beside it, the preparation untouched
        assertEquals(ScheduleResult.SCHEDULED, result)
        val job = pendingJobs().single { it.id == PlatformTransferScheduler.DOWNLOAD_JOB_ID }
        assertEquals(ComponentName(context, UserTransferJobService::class.java), job.service)
        assertTrue(job.isUserInitiated)
        assertTrue("extras name nothing", job.extras.isEmpty)
        assertTrue("transient extras name nothing", job.transientExtras.isEmpty)
        assertEquals(483_528L, job.estimatedNetworkDownloadBytes)
        assertTrue("a data transfer job needs a network", job.requiredNetwork != null)
        assertEquals(listOf(PlatformTransferScheduler.UPLOAD_JOB_ID, PlatformTransferScheduler.DOWNLOAD_JOB_ID), pendingJobs().map { it.id }.sorted())
        assertEquals(0, preparationsStarted)
        assertEquals(emptyList<Triple<String, ExistingWorkPolicy, OneTimeWorkRequest>>(), enqueued)
    }

    @Test
    @Config(sdk = [30])
    fun `should run a tapped download in the one expedited work under the fixed name below API 34`() {
        // When
        val result = scheduler(sdkInt = 30).scheduleDownload(estimatedDownloadBytes = 1_000)

        // Then - the worker downloads as well as it prepares and uploads
        assertEquals(ScheduleResult.SCHEDULED, result)
        val (name, policy, request) = enqueued.single()
        assertEquals(PlatformTransferScheduler.UNIQUE_WORK_NAME, name)
        assertEquals(ExistingWorkPolicy.REPLACE, policy)
        assertEquals(Data.EMPTY, workSpecField(request, "input"))
        assertEquals(emptyList<JobInfo>(), pendingJobs())
    }

    @Test
    fun `should keep WorkManager's job ids clear of the fixed ones`() {
        val range = PlatformTransferScheduler.WORK_MANAGER_JOB_ID_MIN..PlatformTransferScheduler.WORK_MANAGER_JOB_ID_MAX
        assertTrue(PlatformTransferScheduler.UPLOAD_JOB_ID !in range)
        assertTrue(PlatformTransferScheduler.DOWNLOAD_JOB_ID !in range)
        assertTrue(PlatformTransferScheduler.UPLOAD_JOB_ID != PlatformTransferScheduler.DOWNLOAD_JOB_ID)
    }

    @Test
    @Config(sdk = [35])
    fun `should cancel both directions and stop the preparation on API 34+`() {
        // Given
        val scheduler = scheduler(sdkInt = 35)
        scheduler.schedule(prepare = true, upload = true, estimatedUploadBytes = 1_000)

        // When
        scheduler.cancelAll()

        // Then - WorkManager is not started just to cancel nothing
        assertEquals(emptyList<JobInfo>(), pendingJobs())
        assertEquals(1, preparationsStopped)
        assertEquals(emptyList<String>(), cancelledWork)
    }

    @Test
    @Config(sdk = [30])
    fun `should cancel the unique work below API 34`() {
        // When
        scheduler(sdkInt = 30).cancelAll()

        // Then
        assertEquals(listOf(PlatformTransferScheduler.UNIQUE_WORK_NAME, PlatformTransferScheduler.LOCAL_UNIQUE_WORK_NAME), cancelledWork)
        assertEquals("the preparation service is stopped too", 1, preparationsStopped)
    }

    private fun requiredNetwork(request: OneTimeWorkRequest): NetworkType = (workSpecField(request, "constraints") as Constraints).requiredNetworkType

    /** A member of the request's work spec, read by reflection: `WorkRequest.workSpec` is library-internal. */
    private fun workSpecField(request: OneTimeWorkRequest, name: String): Any? {
        val spec = request.javaClass.getMethod("getWorkSpec").invoke(request)
        return spec.javaClass.getField(name).get(spec)
    }
}
