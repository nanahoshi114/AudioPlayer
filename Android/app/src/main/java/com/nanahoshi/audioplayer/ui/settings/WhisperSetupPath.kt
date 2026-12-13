package com.nanahoshi.audioplayer.ui.settings

import com.nanahoshi.audioplayer.data.WHISPER_MODEL_QWEN3
import com.nanahoshi.audioplayer.data.isOnDeviceWhisperModel

enum class WhisperSetupPath { ON_DEVICE, CLOUD, SELF_HOSTED_LAN }

// Setup classification is not an upload authorization or LAN permission check.
fun whisperSetupPath(model: String): WhisperSetupPath = when {
    isOnDeviceWhisperModel(model) -> WhisperSetupPath.ON_DEVICE
    model == WHISPER_MODEL_QWEN3 -> WhisperSetupPath.SELF_HOSTED_LAN
    else -> WhisperSetupPath.CLOUD
}
