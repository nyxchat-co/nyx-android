package com.nyx.nyxchat.designexport

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.modal.GlobalModalManagerProvider
import com.nyx.nyxchat.ui.qrscan.QrScanViewModel
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.mockito.Mockito
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration

/** One screen, as it is filed: where, under what name and what the manifest says of it. */
internal class Shot(
    val flow: String,
    val screen: String,
    val state: String,
    val composable: String,
    val description: String,
    /** The view models the screen reads, by class, handed out wherever it asks for one. */
    val viewModels: Map<Class<out ViewModel>, ViewModel> = emptyMap(),
    /** The number the file already has, for a render that replaces one. */
    val number: Int? = null,
    /** The screen is drawn in the dark palette only, as the group call is in the app. */
    val darkOnly: Boolean = false,
    val content: @Composable () -> Unit,
)

/** Where the renders go: the folder named by NYX_EXPORT_DIR, numbered on from what NYX_EXPORT_BASE already holds. */
internal object Out {
    private val dir = File(System.getenv("NYX_EXPORT_DIR") ?: "build/design-export")
    private val base = System.getenv("NYX_EXPORT_BASE")?.let(::File)

    fun numberOf(flow: String, index: Int): Int {
        val existing = base?.resolve(flow)?.list().orEmpty().mapNotNull { it.substringBefore('-').toIntOrNull() }
        return (existing.maxOrNull() ?: 0) + index + 1
    }

    fun save(shot: Shot, number: Int, dark: Boolean, png: ByteArray) {
        val theme = if (dark) "dark" else "light"
        val name = "%02d-%s-%s-%s.png".format(number, shot.screen, shot.state, theme)
        val file = dir.resolve("${shot.flow}/$name")
        file.parentFile.mkdirs()
        file.writeBytes(png)
        synchronized(this) {
            val log = dir.resolve("manifest-$theme.json")
            val entries = if (log.exists()) JSONArray(log.readText()) else JSONArray()
            entries.put(
                JSONObject().put("file", "${shot.flow}/$name").put("screen", shot.screen).put("description", shot.description)
                    .put("theme", theme).put("state", shot.state).put("source", shot.composable).put("flow", shot.flow).put("skipped", false),
            )
            log.writeText(entries.toString(2))
        }
    }

    fun note(text: String) {
        dir.mkdirs()
        dir.resolve("failures.txt").appendText(text + "\n")
    }
}

/** A view model store that already holds the given instances, so `hiltViewModel()` finds them and builds nothing. */
internal class FakeStore(models: Map<Class<out ViewModel>, ViewModel>) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()

    init {
        for ((type, model) in models) {
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T = model as T
            }
            @Suppress("UNCHECKED_CAST")
            ViewModelProvider.create(viewModelStore, factory)[type as Class<ViewModel>]
        }
    }
}

/** An activity that is a store owner and nothing more, which `hiltViewModel(viewModelStoreOwner = activity)` takes as it is. */
internal class StoreActivity(private val store: ViewModelStoreOwner) :
    Activity(),
    ViewModelStoreOwner {
    override val viewModelStore get() = store.viewModelStore
}

/** The application, answering the one Hilt entry point a screen asks it for. */
class ExportApplication :
    Application(),
    GeneratedComponentManager<Any> {
    override fun generatedComponent(): Any = provider

    companion object {
        val manager: GlobalModalManager = mock<GlobalModalManager>().also {
            whenever(it.inviteModalState).thenReturn(MutableStateFlow(com.nyx.nyxchat.ui.modal.InviteModalState()))
            whenever(it.acceptInvitationModalState).thenReturn(MutableStateFlow(com.nyx.nyxchat.ui.modal.AcceptInvitationModalState()))
            whenever(it.contactExistsModalState).thenReturn(MutableStateFlow(com.nyx.nyxchat.ui.modal.ContactExistsModalState()))
        }
        val provider: Any = Mockito.mock(GlobalModalManagerProvider::class.java, Mockito.withSettings().extraInterfaces(GeneratedComponent::class.java)).also {
            whenever((it as GlobalModalManagerProvider).globalModalManager()).thenReturn(manager)
        }
    }
}

/** The wrapper the app puts around its screens: the theme, the glass and the surface. */
@Composable
internal fun Stage(dark: Boolean, store: ViewModelStoreOwner, activity: Activity, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalViewModelStoreOwner provides store, LocalActivity provides activity) {
        MyApplicationTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) {
            Surface(Modifier.fillMaxSize(), color = NyxTheme.colors.background) {
                GlassScene { GlassBackdrop(Modifier.fillMaxSize()) { content() } }
            }
        }
    }
}

/** Renders every shot in one palette; a shot that fails is noted and the rest go on. Returns how many were saved. */
internal fun renderAll(shots: List<Shot>, dark: Boolean): Int {
    val perFlow = HashMap<String, Int>()
    var saved = 0
    for (shot in shots) {
        val index = if (shot.number == null) perFlow.merge(shot.flow, 1, Int::plus)!! - 1 else 0
        if (shot.darkOnly && !dark) continue
        try {
            val png = renderOne(shot, dark)
            Out.save(shot, shot.number ?: Out.numberOf(shot.flow, index), dark, png)
            saved++
        } catch (t: Throwable) {
            val chain = generateSequence(t) { it.cause }.joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message.orEmpty().take(160)}" }
            Out.note("${if (dark) "dark" else "light"} ${shot.flow}/${shot.screen}-${shot.state}: $chain @ ${t.stackTrace.take(6).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }}")
        }
    }
    return saved
}

private fun renderOne(shot: Shot, dark: Boolean): ByteArray {
    val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    val activity = controller.get()
    val clock = BroadcastFrameClock()
    val scope = CoroutineScope(Dispatchers.Main + clock + Job())
    val recomposer = Recomposer(scope.coroutineContext)
    val composeView = ComposeView(activity)
    try {
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        composeView.setParentCompositionContext(recomposer)
        val store = FakeStore(shot.viewModels)
        // The scan flow takes its view model from the activity itself, so that one gets a store-only activity
        val shown = if (QrScanViewModel::class.java in shot.viewModels) StoreActivity(store) else activity
        composeView.setContent { Stage(dark, store, shown, shot.content) }
        activity.setContentView(composeView)
        var frameNanos = 0L
        repeat(45) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            frameNanos += 16_000_000L
            clock.sendFrame(frameNanos)
            shadowOf(Looper.getMainLooper()).idle()
            (composeView.getChildAt(0) as? RootForTest)?.measureAndLayoutForTest()
        }
        val width = activity.resources.displayMetrics.widthPixels
        val height = activity.resources.displayMetrics.heightPixels
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var copied: Int? = null
        PixelCopy.request(activity.window, bitmap, { copied = it }, Handler(Looper.getMainLooper()))
        shadowOf(Looper.getMainLooper()).idle()
        check(copied == PixelCopy.SUCCESS) { "PixelCopy gave $copied" }
        // A sheet is a dialog window of its own: copy it over the screen the way the display stacks it
        val dialog = ShadowDialog.getLatestDialog()
        if (dialog != null && dialog.isShowing) {
            val dialogBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            var dialogCopied: Int? = null
            PixelCopy.request(dialog.window!!, dialogBitmap, { dialogCopied = it }, Handler(Looper.getMainLooper()))
            shadowOf(Looper.getMainLooper()).idle()
            check(dialogCopied == PixelCopy.SUCCESS) { "PixelCopy of the dialog gave $dialogCopied" }
            android.graphics.Canvas(bitmap).drawBitmap(dialogBitmap, 0f, 0f, null)
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    } finally {
        composeView.disposeComposition()
        recomposer.cancel()
        scope.cancel()
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }
}
