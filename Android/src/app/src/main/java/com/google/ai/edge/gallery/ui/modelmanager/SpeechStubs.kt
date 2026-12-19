package com.google.ai.edge.gallery.ui.modelmanager

import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadStatus

// N3.11: no-op replacements for the removed speech/audio extensions (ModelManagerAudioSettings.kt).
// Kept so the remaining download/plumbing code compiles without the speech stack.

internal fun ModelManagerViewModel.observeTtsSettingsUiState() {}

internal fun ModelManagerViewModel.cleanupDeletedSpeechModel(model: Model) {}

internal fun ModelManagerViewModel.refreshTtsSettingsUiState() {}

internal fun ModelManagerViewModel.registerAllowlistSpeechModels(models: List<Model>) {}

internal fun ModelManagerViewModel.publishSupplementaryDownloadStatus(
  model: Model,
  status: ModelDownloadStatus,
) {}

internal fun ModelManagerViewModel.shouldIncludeSupplementaryAllowlistModel(model: Model): Boolean =
  false

internal fun ModelManagerViewModel.refreshSupplementaryStatuses() {}
