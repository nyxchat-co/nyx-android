package com.nyx.nyxchat.ui.chat

import androidx.activity.result.contract.ActivityResultContract
import com.nyx.nyxchat.domain.attachment.model.ExportHandover

/**
 * The activity result contract a screen starts a hand-off with, as `di/AttachmentExportModule`
 * provides it over the data layer's intents: typed by the domain's [ExportHandover] alone, so `ui/`
 * names no data type, and held in a plain type the ViewModels inject.
 */
class ExportHandoverContracts(val handover: ActivityResultContract<ExportHandover, Unit>)
