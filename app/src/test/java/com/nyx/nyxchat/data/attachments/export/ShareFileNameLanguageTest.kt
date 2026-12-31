package com.nyx.nyxchat.data.attachments.export

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, sdk = [32])
class ShareFileNameLanguageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun tearDown() = AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())

    @Test
    fun `below API 33 a shared or saved file is named in the app's language, not the phone's`() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("de"))

        val name = ShareFileName.inAppLanguage(AppLanguageStrings(context), null, AttachmentKind.IMAGE, "jpg", Instant.parse("2026-12-31T19:58:00Z"), ZoneOffset.UTC)

        val saved = SavedDocuments.of("image/jpeg", SniffedType.JPEG, null, AppLanguageStrings(context).getString(SavedDocuments.wordOf(AttachmentKind.IMAGE)))

        assertEquals("Nyx Foto 31.12.2026 19.58.jpg", name)
        assertEquals("Nyx Foto.jpg", saved.fileName)
    }
}
