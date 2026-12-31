package com.nyx.nyxchat.desktop.update

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.attachments.media.VoiceRecorder
import com.nyx.nyxchat.desktop.systemName
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.version.model.UpdateLevel
import com.nyx.nyxchat.domain.version.model.listedVersionCode
import com.nyx.nyxchat.domain.version.model.onBanner
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateDismissals
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.websocket.usecase.ObserveSoftUpdateUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.asKotlinRandom

/**
 * The desktop's updates, from what the mediator announces to the banner. A newer build is fetched in the background after a
 * random wait, so the request does not follow a sign-in at once, and a try that failed is made again for the same build no
 * sooner than [RETRY_MS] later. Nothing is requested while this build pins no update key, on Linux, which gets the download
 * page, or while nothing newer is announced. It reads no key and no database.
 *
 * @param canRestart whether a finished download can be installed by a restart; until then the banner keeps offering the
 * download page
 * @param busy whether a call or a recording holds the session: no restart is offered then
 */
@Singleton
class DesktopUpdateController internal constructor(
    private val soft: StateFlow<SoftUpdate?>,
    private val required: StateFlow<UpdateRequired?>,
    busy: Flow<Boolean>,
    private val dismissals: FlexibleUpdateDismissals,
    private val fetches: Boolean,
    canRestart: Boolean,
    private val fetch: suspend (announced: Long, onDownload: () -> Unit) -> Unit,
    private val runningBuild: Long,
    private val scope: CoroutineScope,
    private val monotonicMs: () -> Long,
    private val startDelayMs: () -> Long,
) {
    @Inject
    constructor(
        observeSoftUpdate: ObserveSoftUpdateUseCase,
        observeUpdateRequired: ObserveUpdateRequiredUseCase,
        calls: CallController,
        groupCalls: GroupCallController,
        recorder: VoiceRecorder,
        dismissals: FlexibleUpdateDismissals,
        anchors: UpdateTrustAnchors,
        downloader: UpdateDownloader,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        soft = observeSoftUpdate(),
        required = observeUpdateRequired(),
        busy = combine(calls.state, groupCalls.state, recorder.state) { call, group, voice -> call.holdsSession || group.isEngaged || voice.holdsSession },
        dismissals = dismissals,
        fetches = !anchors.isEmpty && !systemName(System.getProperty("os.name"), System.getProperty("os.arch")).startsWith("linux"),
        canRestart = false,
        fetch = { announced, onDownload -> downloader.fetch(announced, onDownload) },
        runningBuild = BuildConfig.VERSION_CODE.toLong(),
        scope = scope,
        monotonicMs = { System.nanoTime() / 1_000_000 },
        startDelayMs = { SecureRandom().asKotlinRandom().nextLong(MIN_START_DELAY_MS, MAX_START_DELAY_MS) },
    )

    private val progress = MutableStateFlow<FlexibleUpdate>(FlexibleUpdate.None)
    private val dismissed = MutableStateFlow(dismissals.dismissedVersionCode())

    /** When each build's first try may start. Drawn once, so that the end of a session does not put it off again. */
    private val startsAt = mutableMapOf<Long, Long>()

    /** When each build was last asked for in a try that failed or is under way. */
    private val triedAt = mutableMapOf<Long, Long>()

    /** What the banner above the signed-in app shows. */
    val banner: StateFlow<FlexibleUpdate> = combine(soft, required, dismissed, progress, busy) { soft, required, dismissed, progress, busy ->
        if (soft == null) return@combine FlexibleUpdate.None
        val code = soft.versionCode.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val offered = progress.takeIf { canRestart && it.listedVersionCode == code } ?: FlexibleUpdate.Available(code)
        if (busy && offered is FlexibleUpdate.Downloaded) {
            FlexibleUpdate.None
        } else {
            offered.onBanner(required != null, dismissed, soft.level == UpdateLevel.URGENT)
        }
    }.stateIn(scope, SharingStarted.Eagerly, FlexibleUpdate.None)

    /** Whether the banner is a security update, which has no close. */
    val urgent: StateFlow<Boolean> = combine(soft, required) { soft, required -> required == null && soft?.level == UpdateLevel.URGENT }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** Starts fetching what is announced, for as long as the process runs. */
    fun start() {
        if (!fetches) return
        scope.launch {
            combine(soft, required) { soft, required -> maxOf(soft?.versionCode ?: 0, required?.minClient ?: 0).takeIf { it > runningBuild } }
                .distinctUntilChanged()
                .collectLatest { announced ->
                    progress.value = FlexibleUpdate.None
                    if (announced != null) fetchUntilDone(announced)
                }
        }
    }

    /** The banner's close: this version, and every older one, stays hidden. */
    fun dismiss() {
        if (urgent.value) return
        val code = banner.value.listedVersionCode ?: return
        dismissals.dismiss(code)
        dismissed.value = code
    }

    private suspend fun fetchUntilDone(build: Long) {
        delay(startsAt.getOrPut(build) { monotonicMs() + startDelayMs() } - monotonicMs())
        val code = build.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        while (true) {
            triedAt[build]?.let { delay(it + RETRY_MS - monotonicMs()) }
            triedAt[build] = monotonicMs()
            try {
                fetch(build) { progress.value = FlexibleUpdate.Downloading(code) }
                triedAt.remove(build)
                progress.value = FlexibleUpdate.Downloaded(code)
                return
            } catch (e: CancellationException) {
                // The session ended under the try: it did not fail
                triedAt.remove(build)
                throw e
            } catch (e: Exception) {
                progress.value = FlexibleUpdate.None
                Logger.w(TAG, "The update was not fetched (${e.javaClass.simpleName})")
            }
        }
    }

    internal companion object {
        const val RETRY_MS = 6L * 60 * 60 * 1000
        private const val MIN_START_DELAY_MS = 60_000L
        private const val MAX_START_DELAY_MS = 30L * 60_000
        private const val TAG = "DesktopUpdate"
    }
}
