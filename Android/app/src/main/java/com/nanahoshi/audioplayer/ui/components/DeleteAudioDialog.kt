package com.nanahoshi.audioplayer.ui.components

import com.nanahoshi.audioplayer.R
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/** 删除确认框的纯逻辑决定，不依赖 Compose，便于 JVM 单测覆盖混合选择与仅字幕分支。 */
internal data class DeleteAudioDialogSpec(
    @StringRes val titleRes: Int,
    @StringRes val confirmRes: Int,
    val subtitleFilesOnly: Boolean,
    val hasGeneratedSubtitles: Boolean,
    val hasWorkOrCustomSubtitles: Boolean,
    val hasAnySubtitles: Boolean,
    val hasDeletes: Boolean,
    val mixed: Boolean,
    val handledGeneratedWithFiles: Boolean,
    val showKeepSubtitles: Boolean,
)

internal fun deleteAudioDialogSpec(
    itemCount: Int,
    subtitleCount: Int,
    associationCount: Int = 0,
    otherFileCount: Int = 0,
    workSubtitleCount: Int = 0,
    customSubtitleCount: Int = 0,
): DeleteAudioDialogSpec {
    val hasGeneratedSubtitles = subtitleCount > 0
    val hasWorkOrCustomSubtitles = workSubtitleCount > 0 || customSubtitleCount > 0
    val hasAnySubtitles = hasGeneratedSubtitles || hasWorkOrCustomSubtitles
    val hasDeletes = itemCount > 0 || otherFileCount > 0
    val mixed = associationCount > 0
    val subtitleFilesOnly = itemCount == 0 && otherFileCount == 0 && associationCount == 0 && hasWorkOrCustomSubtitles
    val handledGeneratedWithFiles = itemCount > 0 && otherFileCount == 0 && !mixed &&
        hasGeneratedSubtitles && !hasWorkOrCustomSubtitles
    val titleRes = when {
        subtitleFilesOnly -> R.string.delete_dialog_title_subtitles_only
        hasAnySubtitles && (otherFileCount > 0 || workSubtitleCount > 0) -> R.string.delete_dialog_title_files_and_subtitles
        hasAnySubtitles && mixed -> R.string.delete_dialog_title_mixed
        hasAnySubtitles -> R.string.delete_dialog_title_subtitles
        mixed && hasDeletes -> R.string.delete_dialog_title_mixed
        mixed -> R.string.delete_dialog_title_unlink
        else -> R.string.delete_dialog_title_files
    }
    val confirmRes = when {
        subtitleFilesOnly -> R.string.delete_dialog_confirm_delete
        hasAnySubtitles -> R.string.delete_dialog_confirm_all
        mixed && hasDeletes -> R.string.delete_dialog_confirm_copy
        mixed -> R.string.library_action_unlink
        else -> R.string.delete_dialog_confirm_delete
    }
    return DeleteAudioDialogSpec(
        titleRes = titleRes,
        confirmRes = confirmRes,
        subtitleFilesOnly = subtitleFilesOnly,
        hasGeneratedSubtitles = hasGeneratedSubtitles,
        hasWorkOrCustomSubtitles = hasWorkOrCustomSubtitles,
        hasAnySubtitles = hasAnySubtitles,
        hasDeletes = hasDeletes,
        mixed = mixed,
        handledGeneratedWithFiles = handledGeneratedWithFiles,
        showKeepSubtitles = !subtitleFilesOnly && hasAnySubtitles,
    )
}

/** 删除音频或附属文件前的确认；带字幕时让用户决定是否一并删除或保留。 */
@Composable
internal fun DeleteAudioDialog(
    itemCount: Int,
    subtitleCount: Int,
    onConfirm: (deleteSubtitles: Boolean) -> Unit,
    onCancel: () -> Unit,
    associationCount: Int = 0,
    otherFileCount: Int = 0,
    workSubtitleCount: Int = 0,
    customSubtitleCount: Int = 0,
) {
    val spec = deleteAudioDialogSpec(
        itemCount = itemCount,
        subtitleCount = subtitleCount,
        associationCount = associationCount,
        otherFileCount = otherFileCount,
        workSubtitleCount = workSubtitleCount,
        customSubtitleCount = customSubtitleCount,
    )
    val subtitleFilesOnly = spec.subtitleFilesOnly
    val hasGeneratedSubtitles = spec.hasGeneratedSubtitles
    val hasWorkOrCustomSubtitles = spec.hasWorkOrCustomSubtitles
    val hasAnySubtitles = spec.hasAnySubtitles
    val mixed = spec.mixed
    val handledGeneratedWithFiles = spec.handledGeneratedWithFiles

    val message = if (subtitleFilesOnly) {
        buildList {
            add(stringResource(R.string.delete_dialog_subtitles_files_confirm, workSubtitleCount + customSubtitleCount))
            if (customSubtitleCount > 0) {
                add(stringResource(R.string.delete_dialog_custom_subtitles_note, customSubtitleCount))
            }
        }.joinToString("\n\n")
    } else {
        buildList {
            val handledGeneratedWithFiles = itemCount > 0 && otherFileCount == 0 && !mixed &&
                hasGeneratedSubtitles && !hasWorkOrCustomSubtitles
            when {
                handledGeneratedWithFiles -> {
                    add(stringResource(R.string.delete_dialog_subtitles_note_with_files, itemCount, subtitleCount))
                    add(stringResource(R.string.delete_dialog_subtitles_only))
                }
                itemCount > 0 && otherFileCount > 0 && mixed ->
                    add(stringResource(R.string.delete_dialog_audio_other_assoc_line, itemCount, otherFileCount, associationCount))
                itemCount > 0 && otherFileCount > 0 ->
                    add(stringResource(R.string.delete_dialog_audio_and_other_line, itemCount, otherFileCount))
                itemCount > 0 && mixed ->
                    add(stringResource(R.string.delete_dialog_message_downloads, itemCount, associationCount))
                otherFileCount > 0 && mixed ->
                    add(stringResource(R.string.delete_dialog_other_assoc_line, otherFileCount, associationCount))
                mixed ->
                    add(stringResource(R.string.delete_dialog_assoc_only_line, associationCount))
                itemCount > 0 && !hasAnySubtitles ->
                    add(stringResource(R.string.delete_dialog_files_confirm, itemCount))
                itemCount > 0 ->
                    add(stringResource(R.string.delete_dialog_audio_downloads_line, itemCount))
                otherFileCount > 0 ->
                    add(stringResource(R.string.delete_dialog_other_files_confirm, otherFileCount))
            }
            if (!handledGeneratedWithFiles && hasGeneratedSubtitles) {
                add(stringResource(R.string.delete_dialog_subtitles_note, subtitleCount))
                if (!hasWorkOrCustomSubtitles) {
                    add(stringResource(R.string.delete_dialog_subtitles_only))
                }
            }
            if (workSubtitleCount > 0) {
                add(stringResource(R.string.delete_dialog_work_subtitles_note, workSubtitleCount))
            }
            if (customSubtitleCount > 0) {
                add(stringResource(R.string.delete_dialog_custom_subtitles_note, customSubtitleCount))
            }
        }.joinToString("\n\n")
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(spec.titleRes)) },
        text = {
            Text(
                message,
                modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (spec.showKeepSubtitles) {
                    AppOutlinedButton(stringResource(R.string.delete_dialog_keep_subtitles), onClick = { onConfirm(false) })
                }
                AppTonalButton(stringResource(spec.confirmRes), onClick = { onConfirm(true) }, destructive = true)
            }
        },
        dismissButton = { AppTextButton(stringResource(R.string.common_cancel), onClick = onCancel) },
    )
}
