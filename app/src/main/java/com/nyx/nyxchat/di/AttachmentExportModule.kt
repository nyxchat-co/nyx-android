package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.attachments.export.AttachmentExportRepositoryImpl
import com.nyx.nyxchat.data.attachments.export.ExportHandoverContract
import com.nyx.nyxchat.domain.attachment.repository.AttachmentExportRepository
import com.nyx.nyxchat.ui.chat.ExportHandoverContracts
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Bindings of attachment export (`docs/protocols/attachments.md`, "On the device"): the repository `ExportAttachmentUseCase`
 * reads, and the contract the UI starts a hand-off with, typed by the domain model alone, so `ui/`
 * names no data type; it comes in [ExportHandoverContracts], a plain type the ViewModels inject.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AttachmentExportModule {
    @Binds
    abstract fun bindAttachmentExportRepository(repository: AttachmentExportRepositoryImpl): AttachmentExportRepository

    companion object {
        @Provides
        fun provideExportHandoverContracts(): ExportHandoverContracts = ExportHandoverContracts(handover = ExportHandoverContract)
    }
}
