package com.nanahoshi.audioplayer.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nanahoshi.audioplayer.R

@Composable
fun BookmarkEditDialog(
    initialNote: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.bookmark_edit_title),
) {
    var note by remember(initialNote) { mutableStateOf(initialNote.take(120)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(120) },
                label = { Text(stringResource(R.string.player_bookmark_note_label)) },
                placeholder = { Text(stringResource(R.string.player_bookmark_note_placeholder)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            AppPrimaryButton(
                text = stringResource(R.string.common_save),
                onClick = { onSave(note.trim()) },
            )
        },
        dismissButton = {
            AppTextButton(
                text = stringResource(R.string.common_cancel),
                onClick = onDismiss,
            )
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BookmarkExportDialog(
    text: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val exportTitle = stringResource(R.string.bookmark_export_title)
    val copiedMessage = stringResource(R.string.bookmark_export_copied)
    val hasContent = text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(exportTitle) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!hasContent) {
                    Text(
                        text = stringResource(R.string.bookmark_export_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                    ) {
                        SelectionContainer {
                            Text(
                                text = text,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                            )
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AppTonalButton(
                            text = stringResource(R.string.bookmark_export_copy),
                            leadingIcon = Icons.Default.ContentCopy,
                            onClick = {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                val copied = clipboard != null && runCatching {
                                    clipboard.setPrimaryClip(ClipData.newPlainText(exportTitle, text))
                                }.isSuccess
                                if (copied) {
                                    Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                        AppOutlinedButton(
                            text = stringResource(R.string.bookmark_export_share),
                            leadingIcon = Icons.Default.Share,
                            onClick = {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, text)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(intent, exportTitle))
                                }
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            AppTextButton(
                text = stringResource(R.string.common_close),
                onClick = onDismiss,
            )
        },
    )
}
