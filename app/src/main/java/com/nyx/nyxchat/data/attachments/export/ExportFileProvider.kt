package com.nyx.nyxchat.data.attachments.export

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.annotation.VisibleForTesting
import androidx.core.content.FileProvider
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.FileNotFoundException

/**
 * The `content://` provider of the copies in `cacheDir/export/` (`docs/protocols/attachments.md`, "On the device"),
 * at [authority]. The manifest declares it unexported with `grantUriPermissions`, so another app
 * reads a copy only through the grant of the one intent that names it, and `export_paths.xml` gives
 * it that directory as its only root: no other file of the app has a URI.
 *
 * It holds the copies to the attachments protocol itself, with no session and no key, since a grant outlives the
 * process that made it: an app that kept its grant cold-starts this process to read again.
 * - **At the start of a process** ([onCreate]) it empties `export/`: what an earlier process left
 *   there has no timer any more, and the lock and the PIN that would delete it may be days away.
 *   It runs before `Application.onCreate`, so before the process serves a read or makes a copy.
 * - **At each read** ([openFile]) it serves a copy only while this process's [ExportDirectory]
 *   tracks it and it is within its 10 minutes ([ExportDirectory.isServable]). A copy an earlier
 *   process handed out, one deleted at the lock or when its app returned, and one past its 10
 *   minutes are refused. Every way of opening a file (`openAssetFile`, `openTypedAssetFile`)
 *   comes here.
 *
 * A class of its own, so its manifest entry never merges with a library's `FileProvider`. It is
 * created at process start, before any PIN, and builds nothing then; the directory, which builds
 * no DAO and no Navia, is resolved on the first read.
 */
class ExportFileProvider : FileProvider() {

    /** This process's [ExportDirectory], from the application's graph; a test sets its own. */
    @VisibleForTesting
    internal var directory: () -> ExportDirectory = {
        EntryPointAccessors.fromApplication(requireNotNull(context), ExportDirectoryProvider::class.java).exportDirectory()
    }

    override fun onCreate(): Boolean {
        context?.let { ExportDirectory.emptyAtStart(it.cacheDir) }
        return super.onCreate()
    }

    /** @throws FileNotFoundException for any [uri] but a copy this process serves now */
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        // Nothing of the URI in the message: it goes back to the app that asked
        if (!directory().isServable(uri)) throw FileNotFoundException("No copy to serve")
        return super.openFile(uri, mode)
    }

    companion object {
        /** `${applicationId}.export`, as the manifest names it. */
        fun authority(context: Context): String = context.packageName + AUTHORITY_SUFFIX

        private const val AUTHORITY_SUFFIX = ".export"
    }
}

/** Lets [ExportFileProvider], which Hilt does not inject, read which copies this process handed out. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ExportDirectoryProvider {
    fun exportDirectory(): ExportDirectory
}
