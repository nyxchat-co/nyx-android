package com.nyx.nyxchat.data.diag

import android.os.Build
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.domain.diag.model.DiagPreview
import com.nyx.nyxchat.domain.diag.model.DiagUpload
import com.nyx.nyxchat.domain.diag.repository.DiagRepository
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DiagRepositoryImpl @Inject constructor(
    private val store: DiagStore,
    private val codec: DiagCodec,
    private val uploader: DiagUploader,
    private val route: MediatorRouteRepository,
) : DiagRepository {
    override val upload: StateFlow<DiagUpload> = uploader.state

    override suspend fun preview(): DiagPreview {
        val lines = store.lines()
        return DiagPreview("""{"v":1,"platform":$PLATFORM,"build":${BuildConfig.VERSION_CODE},"os":$osMajor,"level":${route.privacyLevel.value.ordinal},"events":${lines.size}}""", lines)
    }

    override suspend fun send() {
        if (uploader.state.value is DiagUpload.Queued) return
        val sealed = codec.seal(PLATFORM, BuildConfig.VERSION_CODE, osMajor, route.privacyLevel.value.ordinal, store.lines())
        uploader.enqueue(sealed)
        store.clear()
    }

    override suspend fun clear() = store.clear()

    private val osMajor: Int get() = Build.VERSION.RELEASE.substringBefore('.').toIntOrNull() ?: 0

    private companion object {
        const val PLATFORM = 0
    }
}
