package com.nyx.nyxchat.domain.diag.usecase

import com.nyx.nyxchat.domain.diag.model.DiagPreview
import com.nyx.nyxchat.domain.diag.model.DiagUpload
import com.nyx.nyxchat.domain.diag.repository.DiagRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

class ObserveDiagUploadUseCase @Inject constructor(private val repository: DiagRepository) {
    operator fun invoke(): StateFlow<DiagUpload> = repository.upload
}

class PreviewDiagReportUseCase @Inject constructor(private val repository: DiagRepository) {
    suspend operator fun invoke(): DiagPreview = repository.preview()
}

class SendDiagReportUseCase @Inject constructor(private val repository: DiagRepository) {
    suspend operator fun invoke() = repository.send()
}

class ClearDiagLogUseCase @Inject constructor(private val repository: DiagRepository) {
    suspend operator fun invoke() = repository.clear()
}
