package com.nyx.nyxchat.ui.mediaeditor

import android.graphics.Bitmap
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.usecase.DiscardCapturedPhotoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObservePhotoEditLocksUseCase
import com.nyx.nyxchat.domain.attachment.usecase.OpenPhotoForEditUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SaveEditedPhotoUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the media editor counts as an edit (`docs/protocols/attachments.md`), so Done and close never lose or invent one. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaEditorViewModelTest {

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `should still count as edited after undo has gone back past the oldest step it keeps`() {
        // Given - a photo opened and blurred in six strokes, one more than undo keeps
        val open: OpenPhotoForEditUseCase = mock()
        val locks: ObservePhotoEditLocksUseCase = mock { on { invoke() } doReturn emptyFlow() }
        kotlinx.coroutines.runBlocking { whenever(open.invoke(any())).thenReturn(Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)) }
        val editor = MediaEditorViewModel(open, mock<SaveEditedPhotoUseCase>(), mock<DiscardCapturedPhotoUseCase>(), locks)
        editor.start("nyx-capture://a")
        assertFalse(editor.hasEdits)
        editor.selectTool(EditorTool.BLUR)
        repeat(6) { editor.beginStroke(10f + it, 10f) }
        assertTrue(editor.hasEdits)

        // When - every step undo kept is taken back
        repeat(MediaEditorViewModel.MAX_UNDO) { editor.undo() }

        // Then - the picture is still blurred, so it is still an edit: no undo step remains, yet Done keeps it and close asks
        assertFalse(editor.canUndo)
        assertTrue(editor.hasEdits)
    }
}
