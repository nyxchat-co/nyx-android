package com.nyx.nyxchat.desktop.designexport

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.R
import com.nyx.nyxchat.desktop.SETTINGS_PANE
import com.nyx.nyxchat.desktop.paneDestinations
import com.nyx.nyxchat.desktop.shell.TwoPaneShell
import com.nyx.nyxchat.desktop.shell.openInPane
import com.nyx.nyxchat.ui.chats.ChatsScreen
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.nyx.nyxchat.desktop.paneDestinations
import androidx.compose.foundation.layout.padding
import com.nyx.nyxchat.ui.settings.SettingsScreen
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.components.BottomNavigation
import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.desktop.di.ComponentViewModelFactory
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.di.LocalAssistedFactories
import com.nyx.nyxchat.di.LocalViewModelFactory
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.resources.LocalResourceLocale
import com.nyx.nyxchat.ui.appearance.AppearanceViewModel
import com.nyx.nyxchat.ui.call.LocalCallDeviceSelector
import com.nyx.nyxchat.ui.call.LocalScreenShare
import com.nyx.nyxchat.ui.chat.components.LocalAttachmentDragSource
import com.nyx.nyxchat.ui.chat.components.LocalPictures
import com.nyx.nyxchat.ui.platform.LocalChatListSearches
import com.nyx.nyxchat.ui.platform.LocalChatSearches
import com.nyx.nyxchat.ui.platform.LocalVisibleChats
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext

internal data class Shot(
    val flow: String,
    val screen: String,
    val state: String,
    val source: String,
    val description: String,
)

/** Where the renders go, and the manifest that describes them; rewritten after every shot so a crash keeps what was done. */
internal object Export {
    val dir: File = File(System.getProperty("nyx.designExport.dir") ?: "build/design-export")
    val enabled: Boolean = System.getProperty("nyx.designExport.dir") != null
    private val counters = HashMap<String, Int>()
    private val entries = JSONArray()

    private val keep = System.getProperty("nyx.designExport.keep") != null

    @Synchronized
    fun reset() {
        counters.clear()
        if (keep) {
            val file = File(dir, "screens/manifest.json")
            if (file.exists()) {
                val old = JSONArray(file.readText())
                for (i in 0 until old.length()) entries.put(old.get(i))
            }
            for (i in 0 until entries.length()) {
                val e = entries.getJSONObject(i)
                val number = e.optString("file").substringAfter('/').substringBefore('-').toIntOrNull() ?: continue
                counters[e.getString("flow")] = maxOf(counters[e.getString("flow")] ?: 0, number)
            }
        } else {
            File(dir, "screens").deleteRecursively()
        }
    }

    private fun existing(shot: Shot): JSONObject? {
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            if (e.getString("flow") == shot.flow && e.getString("screen") == shot.screen && e.getString("state") == shot.state) return e
        }
        return null
    }

    private fun drop(shot: Shot): Int? {
        var number: Int? = null
        var i = 0
        while (i < entries.length()) {
            val e = entries.getJSONObject(i)
            if (e.getString("flow") == shot.flow && e.getString("screen") == shot.screen && e.getString("state") == shot.state) {
                number = e.optString("file").substringAfter('/').substringBefore('-').toIntOrNull() ?: number
                entries.remove(i)
            } else {
                i++
            }
        }
        return number
    }

    @Synchronized
    fun saved(shot: Shot, pngs: Map<ThemeMode, ByteArray>) {
        val number = (if (keep) drop(shot) else null) ?: ((counters[shot.flow] ?: 0) + 1).also { counters[shot.flow] = it }
        for ((mode, bytes) in pngs) {
            val theme = if (mode == ThemeMode.DARK) "dark" else "light"
            val name = "%02d-%s-%s-%s.png".format(number, shot.screen, shot.state, theme)
            val file = File(dir, "screens/${shot.flow}/$name")
            file.parentFile.mkdirs()
            file.writeBytes(bytes)
            entries.put(entry(shot).put("file", "${shot.flow}/$name").put("theme", theme).put("skipped", false))
        }
        flush()
    }

    @Synchronized
    fun skipped(shot: Shot, reason: String) {
        if (keep) drop(shot)
        entries.put(entry(shot).put("file", JSONObject.NULL).put("theme", JSONObject.NULL).put("skipped", true).put("reason", reason))
        flush()
    }

    private val phoneWording = listOf(
        "com.nyx.nyxchat.desktop.DesktopRoot" to "com.nyx.nyxchat.ui.chats.ChatsScreen",
        "Two-pane window: the chat list" to "The chat list",
        ", and nothing open on the right." to ".",
        "The signed-in window with no conversations yet: the list on the left, an empty pane on the right." to "The chat list with no conversations yet.",
        "The signed-in window with no conversations yet" to "The chat list with no conversations yet",
        "Settings opened in the right pane of the two-pane window." to "The Settings tab: profile, privacy, security, notifications, appearance, chat options and about.",
        "The chat list in search mode, opened by the quick switcher shortcut." to "The chat list in search mode, opened from the search field.",
        "this computer" to "this phone",
        "the computer's clock" to "the phone's clock",
        "floating at the top of the window" to "floating at the top of the screen",
        "opened with a right click" to "opened with a long press",
        "(the in-chat search shortcut)" to "(from the chat menu)",
    )

    private fun phone(text: String) = if (PHONE) phoneWording.fold(text) { acc, (from, to) -> acc.replace(from, to) } else text

    private fun entry(shot: Shot) = JSONObject()
        .put("flow", shot.flow)
        .put("screen", shot.screen)
        .put("state", shot.state)
        .put("source", phone(shot.source))
        .put("description", phone(shot.description))

    private fun flush() {
        val file = File(dir, "screens/manifest.json")
        file.parentFile.mkdirs()
        file.writeText(entries.toString(2))
    }
}

internal val PHONE = System.getProperty("nyx.designExport.phone") != null
private val WIDTH_DP = if (PHONE) 412 else 1280
private val HEIGHT_DP = if (PHONE) 915 else 800
private val DENSITY = if (PHONE) 3 else 2
private val THEMES = listOf(ThemeMode.LIGHT, ThemeMode.DARK)

/**
 * Renders [content] in the light and the dark palette at density 2 and files both under [shot]; a render that throws is listed
 * as skipped with the reason, so one screen that needs more plumbing never stops the run.
 */
@OptIn(ExperimentalTestApi::class)
internal fun capture(
    shot: Shot,
    heightDp: Int = HEIGHT_DP,
    widthDp: Int = WIDTH_DP,
    beforeTheme: (ThemeMode) -> Unit = {},
    manualClock: Boolean = false,
    act: SkikoComposeUiTest.() -> Unit = {},
    content: @Composable (ThemeMode) -> Unit,
) {
    val pngs = LinkedHashMap<ThemeMode, ByteArray>()
    try {
        for (mode in THEMES) {
            beforeTheme(mode)
            val scene = SkikoComposeUiTest(widthDp * DENSITY, heightDp * DENSITY, EmptyCoroutineContext, Density(DENSITY.toFloat()))
            run {
                var original: Throwable? = null
                try {
                    scene.runTest {
                        try {
                            setContent { content(mode) }
                            if (manualClock) mainClock.autoAdvance = false
                            settle()
                            act()
                            settle()
                            pngs[mode] = Image.makeFromBitmap(captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes
                        } catch (t: Throwable) {
                            original = t
                            throw t
                        }
                    }
                } catch (t: Throwable) {
                    val first = original
                    if (pngs[mode] == null) throw if (first != null && first !== t) IllegalStateException("render failed: ${frames(first)} | then ${t.javaClass.simpleName}", first) else t
                }
            }
        }
        Export.saved(shot, pngs)
    } catch (t: Throwable) {
        Export.skipped(shot, "${t.javaClass.simpleName}: ${t.message.orEmpty().lineSequence().first().take(200)} at ${frames(t)}")
    }
}

/** Lets what loads on other threads (the database, the flows) arrive, and the frames that follow it draw. */
@OptIn(ExperimentalTestApi::class)
internal fun SkikoComposeUiTest.settle(rounds: Int = 4) {
    if (!mainClock.autoAdvance) {
        repeat(rounds) {
            Thread.sleep(250)
            mainClock.advanceTimeBy(300)
        }
        return
    }
    repeat(rounds) {
        waitForIdle()
        Thread.sleep(250)
    }
    waitForIdle()
}

/** The wrapper a screen lives in outside [com.nyx.nyxchat.desktop.DesktopRoot]: the theme, the glass and the locals the window provides. */
@Composable
internal fun Stage(component: DesktopComponent, mode: ThemeMode, content: @Composable () -> Unit) {
    val factory = remember(component) { ComponentViewModelFactory(component.viewModelComponentFactory()) }
    val assisted = remember(component) { component.viewModelComponentFactory().create(SavedStateHandle()).assistedFactories }
    val locale by component.languages.locale.collectAsState()
    CompositionLocalProvider(
        LocalViewModelFactory provides factory,
        LocalAssistedFactories provides assisted,
        LocalResourceLocale provides locale,
        LocalPictures provides { model: Any -> component.pictures.load(model) },
        LocalCallDeviceSelector provides component.callDevices,
        LocalScreenShare provides component.screenShare,
        LocalInAppNotifier provides component.inApp,
        LocalChatListSearches provides component.shellCommands.chatListSearches,
        LocalChatSearches provides component.shellCommands.chatSearches,
        LocalVisibleChats provides component.chatOrder,
        LocalAttachmentDragSource provides component.attachmentDrag,
    ) {
        MyApplicationTheme(themeMode = mode) {
            GlassScene {
                androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = NyxTheme.colors.background) { content() }
            }
        }
    }
}

internal fun DesktopComponent.useTheme(mode: ThemeMode) {
    val model = viewModelComponentFactory().create(SavedStateHandle()).viewModels.getValue(AppearanceViewModel::class.java).get() as AppearanceViewModel
    model.select(mode)
}

internal fun <T : Any> DesktopComponent.viewModel(type: Class<T>): T =
    type.cast(viewModelComponentFactory().create(SavedStateHandle()).viewModels.getValue(type).get())!!

/** The first object of [type] reachable from [root] through its fields, looking through Dagger and `javax.inject` wrappers. */
internal fun <T : Any> findDependency(root: Any, type: Class<T>, depth: Int = 8): T? {
    val seen = java.util.IdentityHashMap<Any, Boolean>()
    var level = listOf(root)
    repeat(depth) {
        val next = ArrayList<Any>()
        for (candidate in level) {
            if (seen.put(candidate, true) != null) continue
            if (type.isInstance(candidate)) return type.cast(candidate)
            var cls: Class<*>? = candidate.javaClass
            while (cls != null && cls != Any::class.java) {
                for (field in cls.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
                    val value = runCatching { field.isAccessible = true; field.get(candidate) }.getOrNull() ?: continue
                    val name = value.javaClass.name
                    when {
                        value is javax.inject.Provider<*> -> runCatching { value.get() }.getOrNull()?.let { next += it }
                        name.startsWith("com.nyx") || name.startsWith("dagger.internal") -> next += value
                    }
                }
                cls = cls.superclass
            }
        }
        level = next
    }
    return null
}

/** The window's two panes without its navigation: the chat list and the right pane, opened on [open] when given. */
@Composable
internal fun ShellStage(component: DesktopComponent, mode: ThemeMode, open: String?) {
    if (PHONE) {
        PhoneShell(component, mode, BottomNavItem.CHATS)
        return
    }
    Stage(component, mode) {
        val navigation = remember { NavigationHandlerImpl() }
        val pane = rememberNavController()
        TwoPaneShell(
            list = { openPane ->
                Column {
                    Box(Modifier.weight(1f)) { ChatsScreen(navigation) }
                    SettingsRow(
                        label = stringResource(R.string.settings_title),
                        onClick = { openPane(SETTINGS_PANE) },
                        onClickLabel = stringResource(R.string.settings_title),
                    )
                }
            },
            pane = { paneDestinations(navigation, pane, component.shellCommands::requestList) },
            paneNavigation = pane,
            showList = component.shellCommands.showList,
        )
        LaunchedEffect(open) {
            if (open == null) return@LaunchedEffect
            var waited = 0
            while (pane.currentDestination == null && waited < 50) {
                kotlinx.coroutines.delay(100)
                waited++
            }
            kotlinx.coroutines.delay(500)
            pane.openInPane(open)
        }
    }
}

private fun frames(t: Throwable): String {
    fun top(x: Throwable) = x.stackTrace.take(14).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" }
    val chain = generateSequence<Throwable>(t) { it.cause }.toList() + t.suppressed.toList() + t.suppressed.flatMap { s -> generateSequence<Throwable>(s) { it.cause }.toList() }
    return chain.distinct().joinToString(" || ") { "${it.javaClass.simpleName}: ${it.message.orEmpty().take(120)} @ ${top(it)}" }
}

/** The phone's tab screen: system bars, the content under the glass tab bar, the tab bar itself. */
@Composable
internal fun PhoneShell(component: DesktopComponent, mode: ThemeMode, tab: BottomNavItem) {
    Stage(component, mode) {
        val navigation = remember { NavigationHandlerImpl() }
        val bar = 24.dp
        androidx.compose.material3.Scaffold(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            bottomBar = { BottomNavigation(currentScreen = tab, onNavigate = {}, badgeCount = 5, systemBarInset = bar) },
        ) { inner ->
            Box(Modifier.fillMaxSize().padding(top = bar)) {
                when (tab) {
                    BottomNavItem.SETTINGS -> SettingsScreen(navigation)
                    else -> ChatsScreen(navigation, bottomContentPadding = inner.calculateBottomPadding())
                }
            }
        }
    }
}

/** The chat at [route] as the phone shows it, for sheets, banners and the composer to sit over. */
@Composable
internal fun PaneHost(route: String) {
    val controller = rememberNavController()
    val navigation = remember { NavigationHandlerImpl() }
    NavHost(controller, startDestination = "stage-start") {
        composable("stage-start") {}
        paneDestinations(navigation, controller) {}
    }
    LaunchedEffect(route) { controller.navigate(route) }
}
