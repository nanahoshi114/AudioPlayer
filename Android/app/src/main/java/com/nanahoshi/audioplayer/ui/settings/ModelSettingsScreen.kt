package com.nanahoshi.audioplayer.ui.settings

import com.nanahoshi.audioplayer.text.asString
import com.nanahoshi.audioplayer.data.whisperModelLabelRes
import com.nanahoshi.audioplayer.R
import androidx.compose.ui.res.stringResource
import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Router
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import com.nanahoshi.audioplayer.ui.components.AppOutlinedButton
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import com.nanahoshi.audioplayer.ui.components.SecretTextField
import com.nanahoshi.audioplayer.ui.components.StatusBadge
import com.nanahoshi.audioplayer.ui.components.StatusTone
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.data.GEMINI_DEFAULT_MODEL
import com.nanahoshi.audioplayer.data.SENSE_VOICE_MODEL
import com.nanahoshi.audioplayer.data.ModelDownloadSource
import com.nanahoshi.audioplayer.data.OfflineModelDownloadService
import com.nanahoshi.audioplayer.data.OfflineWhisperModel
import com.nanahoshi.audioplayer.data.OfflineWhisperModelState
import com.nanahoshi.audioplayer.data.PARAKEET_MODEL
import com.nanahoshi.audioplayer.data.TranslateEffort
import com.nanahoshi.audioplayer.data.TranslatePlatform
import com.nanahoshi.audioplayer.data.WHISPER_MODEL_GEMINI
import com.nanahoshi.audioplayer.data.WHISPER_MODEL_QWEN
import com.nanahoshi.audioplayer.data.WHISPER_MODEL_QWEN3
import com.nanahoshi.audioplayer.data.geminiWhisperEndpoint
import com.nanahoshi.audioplayer.data.isCloudWhisperModel
import com.nanahoshi.audioplayer.data.isOnDeviceWhisperModel
import com.nanahoshi.audioplayer.data.normalizeGeminiModel
import com.nanahoshi.audioplayer.data.whisperModelLabel
import com.nanahoshi.audioplayer.graph
import com.nanahoshi.audioplayer.ui.rememberNotificationPermissionRequester

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelSettingsScreen(
    onBack: () -> Unit,
    viewModel: ModelSettingsViewModel = viewModel(),
) {
    val notificationPermission = rememberNotificationPermissionRequester()
    var activeHelp by remember { mutableStateOf<ModelHelpTopic?>(null) }
    var confirmClearWhisper by remember { mutableStateOf(false) }
    var confirmClearTranslate by remember { mutableStateOf(false) }
    var showWhisperToken by rememberSaveable { mutableStateOf(false) }
    var showTranslateToken by rememberSaveable { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    val selectedPath = whisperSetupPath(viewModel.whisperModel)
    val reduceMotion = LocalReduceMotion.current
    val advancedEnter = if (reduceMotion) EnterTransition.None else fadeIn() + expandVertically()
    val advancedExit = if (reduceMotion) ExitTransition.None else fadeOut() + shrinkVertically()
    // 切换模型或平台后重新隐藏口令，避免复用上一项的可视状态。
    LaunchedEffect(viewModel.whisperModel) { showWhisperToken = false }
    LaunchedEffect(viewModel.translatePlatform) { showTranslateToken = false }
    activeHelp?.let { topic ->
        ModelHelpDialog(topic = topic, onDismiss = { activeHelp = null })
    }
    Column(Modifier.fillMaxSize()) {
        AppTopBar(title = stringResource(R.string.settings_whisper_translate_title), onBack = onBack)
        LazyColumn(
            Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "whisper-setup-paths") {
                WhisperSetupPathSelector(
                    selectedPath = selectedPath,
                    onSelectPath = { path ->
                        if (path != selectedPath) {
                            val defaultModel = when (path) {
                                WhisperSetupPath.ON_DEVICE -> SENSE_VOICE_MODEL
                                WhisperSetupPath.CLOUD -> WHISPER_MODEL_QWEN
                                WhisperSetupPath.SELF_HOSTED_LAN -> WHISPER_MODEL_QWEN3
                            }
                            viewModel.selectWhisperModel(defaultModel)
                        }
                    },
                )
            }
            item(key = "whisper") {
                SettingsCard(
                    title = stringResource(R.string.settings_whisper_card_title),
                    helpDescription = stringResource(R.string.a11y_whisper_config_help),
                    onHelp = { activeHelp = ModelHelpTopic.WHISPER_CONFIG },
                ) {
                    WhisperModelField(
                        path = selectedPath,
                        model = viewModel.whisperModel,
                        onModel = viewModel::selectWhisperModel,
                    )
                    val offlineModel = OfflineWhisperModel.fromId(viewModel.whisperModel)
                    if (offlineModel != null) {
                        val manager = viewModel.offlineModel(offlineModel)
                        val state by manager.state.collectAsStateWithLifecycle()
                        OfflineModelPanel(
                            model = offlineModel,
                            state = state,
                            onDownload = { source -> notificationPermission.run { viewModel.downloadOfflineModel(offlineModel, source) } },
                            onCancel = manager::cancelDownload,
                            onDelete = { viewModel.deleteOfflineModel(offlineModel) },
                        )
                        AppPrimaryButton(
                            text = stringResource(R.string.common_save),
                            onClick = viewModel::saveWhisper,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        SaveStatus(viewModel.whisperModified, state == OfflineWhisperModelState.Ready)
                    } else {
                        if (!isCloudWhisperModel(viewModel.whisperModel)) {
                            OutlinedTextField(
                                value = viewModel.whisperBase,
                                onValueChange = { viewModel.whisperBase = it },
                                label = { Text(stringResource(R.string.settings_address_label)) },
                                singleLine = true,
                                supportingText = whisperAddressHint(viewModel.whisperModel),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        SecretTextField(
                            value = viewModel.whisperToken,
                            onValueChange = { viewModel.whisperToken = it },
                            label = stringResource(R.string.settings_api_key_label),
                            visible = showWhisperToken,
                            onToggleVisible = { showWhisperToken = !showWhisperToken },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        )
                        if (viewModel.whisperModel == WHISPER_MODEL_GEMINI) {
                            OutlinedTextField(
                                value = viewModel.whisperModelName,
                                onValueChange = { viewModel.whisperModelName = it },
                                label = { Text(stringResource(R.string.settings_model_name_optional)) },
                                supportingText = {
                                    Text(stringResource(R.string.settings_model_default_hint, GEMINI_DEFAULT_MODEL))
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            )
                        }
                        FlowRow(
                            Modifier.fillMaxWidth().padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AppPrimaryButton(text = stringResource(R.string.common_save), onClick = viewModel::saveWhisper)
                            if (viewModel.canFillTranslateGoogleKey) {
                                AppOutlinedButton(
                                    text = stringResource(R.string.settings_fill_translate_api_key),
                                    onClick = {
                                        showWhisperToken = false
                                        viewModel.fillWhisperTokenFromTranslate()
                                    },
                                )
                            }
                            AppOutlinedButton(
                                text = stringResource(R.string.settings_clear),
                                onClick = { confirmClearWhisper = true },
                                destructive = true,
                            )
                        }
                        SaveStatus(viewModel.whisperModified, viewModel.whisperSaved)
                    }
                }
            }
            item(key = "translate-config") {
                SettingsCard(
                    title = stringResource(R.string.settings_translate_card_title),
                    helpDescription = stringResource(R.string.a11y_translate_config_help),
                    onHelp = { activeHelp = ModelHelpTopic.TRANSLATE_CONFIG },
                ) {
                    TranslatePlatformField(
                        platform = viewModel.translatePlatform,
                        onPlatform = viewModel::selectTranslatePlatform,
                    )
                    SecretTextField(
                        value = viewModel.translateToken,
                        onValueChange = { viewModel.translateToken = it },
                        label = stringResource(R.string.settings_api_key_label),
                        visible = showTranslateToken,
                        onToggleVisible = { showTranslateToken = !showTranslateToken },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    OutlinedTextField(
                        value = viewModel.translateModel,
                        onValueChange = { viewModel.translateModel = it },
                        label = { Text(stringResource(R.string.settings_model_name_optional)) },
                        supportingText = { Text(stringResource(R.string.settings_model_default_hint, viewModel.translatePlatform.defaultModel)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AppPrimaryButton(text = stringResource(R.string.common_save), onClick = viewModel::saveTranslate)
                        AppOutlinedButton(
                            text = stringResource(R.string.settings_clear),
                            onClick = { confirmClearTranslate = true },
                            destructive = true,
                        )
                    }
                    SaveStatus(viewModel.translateModified, viewModel.translateSaved)
                }
            }
            item(key = "advanced-parameters") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { advancedExpanded = !advancedExpanded }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_model_advanced_title),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = stringResource(R.string.settings_model_advanced_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                imageVector = if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = stringResource(
                                    if (advancedExpanded) R.string.a11y_collapse_advanced_settings
                                    else R.string.a11y_expand_advanced_settings,
                                ),
                            )
                        }
                    }
                    AnimatedVisibility(
                        visible = advancedExpanded,
                        enter = advancedEnter,
                        exit = advancedExit,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (viewModel.whisperModel == WHISPER_MODEL_GEMINI) {
                                SettingsCard(
                                    title = stringResource(R.string.settings_whisper_behavior_title),
                                    helpDescription = stringResource(R.string.a11y_whisper_behavior_help),
                                    onHelp = { activeHelp = ModelHelpTopic.WHISPER_BEHAVIOR },
                                ) {
                                    SettingsInlineSwitchRow(
                                        title = stringResource(R.string.settings_whisper_gemini_bilingual),
                                        checked = viewModel.whisperGeminiBilingual,
                                        onCheckedChange = viewModel::setWhisperGeminiBilingual,
                                    )
                                    SettingsInlineSwitchRow(
                                        title = stringResource(R.string.settings_deep_thinking),
                                        checked = viewModel.whisperGeminiThinking,
                                        onCheckedChange = viewModel::setWhisperGeminiThinking,
                                    )
                                    if (viewModel.whisperGeminiThinking) {
                                        ThinkingEffortOptions(
                                            efforts = TranslatePlatform.GOOGLE_AI_STUDIO.efforts,
                                            selectedEffort = viewModel.whisperGeminiEffort,
                                            onSelect = viewModel::setWhisperGeminiEffort,
                                        )
                                    }
                                    SettingsInlineSwitchRow(
                                        title = stringResource(R.string.settings_google_relax_safety),
                                        checked = viewModel.whisperGeminiRelaxSafety,
                                        onCheckedChange = viewModel::setWhisperGeminiRelaxSafety,
                                    )
                                    SettingsInlineSwitchRow(
                                        title = stringResource(R.string.settings_simplify_fillers),
                                        checked = viewModel.whisperGeminiSimplifyFillers,
                                        onCheckedChange = viewModel::setWhisperGeminiSimplifyFillers,
                                    )
                                }
                            }
                            SettingsCard(
                                title = stringResource(R.string.settings_translate_behavior_title),
                                helpDescription = stringResource(R.string.a11y_translate_behavior_help),
                                onHelp = { activeHelp = ModelHelpTopic.TRANSLATE_BEHAVIOR },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.settings_translate_behavior_platform,
                                        stringResource(viewModel.activeTranslatePlatform.labelRes),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                SettingsInlineSwitchRow(
                                    title = stringResource(R.string.settings_deep_thinking),
                                    checked = viewModel.translateThinking,
                                    onCheckedChange = viewModel::setThinking,
                                )
                                if (viewModel.translateThinking) {
                                    ThinkingEffortOptions(
                                        efforts = viewModel.activeTranslatePlatform.efforts,
                                        selectedEffort = viewModel.translateEffort,
                                        onSelect = viewModel::setEffort,
                                    )
                                }
                                if (viewModel.activeTranslatePlatform == TranslatePlatform.GOOGLE_AI_STUDIO) {
                                    SettingsInlineSwitchRow(
                                        title = stringResource(R.string.settings_google_relax_safety),
                                        checked = viewModel.translateGoogleRelaxSafety,
                                        onCheckedChange = viewModel::setGoogleRelaxSafety,
                                    )
                                }
                                SettingsInlineSwitchRow(
                                    title = stringResource(R.string.settings_auto_polish),
                                    checked = viewModel.translateAutoPolish,
                                    onCheckedChange = viewModel::setAutoPolish,
                                )
                                SettingsInlineSwitchRow(
                                    title = stringResource(R.string.settings_simplify_fillers),
                                    checked = viewModel.translateSimplifyFillers,
                                    onCheckedChange = viewModel::setSimplifyFillers,
                                )
                                SettingsInlineSwitchRow(
                                    title = stringResource(R.string.settings_japanese_proofread),
                                    checked = viewModel.translateJapaneseProofread,
                                    onCheckedChange = viewModel::setJapaneseProofread,
                                )
                                SettingsInlineSwitchRow(
                                    title = stringResource(R.string.settings_japanese_merge),
                                    checked = viewModel.translateJapaneseMerge,
                                    onCheckedChange = viewModel::setJapaneseMerge,
                                )
                                if (viewModel.translateJapaneseMerge) {
                                    SettingsInlineSwitchRow(
                                        title = stringResource(R.string.settings_translate_tuning),
                                        checked = viewModel.translateAutoCorrect,
                                        onCheckedChange = viewModel::setAutoCorrect,
                                        modifier = Modifier.padding(start = 16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirmClearWhisper) {
        val model = stringResource(whisperModelLabelRes(viewModel.whisperModel) ?: R.string.settings_model_sensevoice)
        val address = viewModel.savedWhisperBase()
        val savedGeminiModel = viewModel.savedWhisperModelName()
        ConfirmActionDialog(
            title = stringResource(R.string.settings_clear_title),
            message = when {
                viewModel.whisperModel == WHISPER_MODEL_GEMINI && savedGeminiModel != null -> stringResource(
                    R.string.settings_clear_whisper_message_with_model,
                    model,
                    savedGeminiModel,
                )
                viewModel.whisperModel == WHISPER_MODEL_GEMINI ->
                    stringResource(R.string.settings_clear_whisper_message_no_address, model)
                address.isBlank() -> stringResource(R.string.settings_clear_whisper_message_no_address, model)
                else -> stringResource(R.string.settings_clear_whisper_message, model, address)
            },
            confirmLabel = stringResource(R.string.settings_clear),
            onConfirm = {
                confirmClearWhisper = false
                viewModel.clearWhisper()
            },
            onDismiss = { confirmClearWhisper = false },
        )
    }
    if (confirmClearTranslate) {
        ConfirmActionDialog(
            title = stringResource(R.string.settings_clear_title),
            message = stringResource(
                R.string.settings_clear_translate_message,
                stringResource(viewModel.translatePlatform.labelRes),
                viewModel.savedTranslateModel(),
            ),
            confirmLabel = stringResource(R.string.settings_clear),
            onConfirm = {
                confirmClearTranslate = false
                viewModel.clearTranslate()
            },
            onDismiss = { confirmClearTranslate = false },
        )
    }
}

@Composable
private fun SaveStatus(modified: Boolean, configured: Boolean) {
    Text(
        when {
            modified -> stringResource(R.string.settings_unsaved)
            configured -> stringResource(R.string.settings_saved)
            else -> stringResource(R.string.settings_unconfigured)
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (modified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
}

class ModelSettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph()
    private val credentials = graph.credentials
    internal fun offlineModel(model: OfflineWhisperModel) = graph.offlineWhisperModels.getValue(model)
    var whisperModel by mutableStateOf(credentials.resolvedWhisperModel())
    var whisperBase by mutableStateOf(storedWhisperBase(whisperModel))
    var whisperToken by mutableStateOf(storedWhisperToken(whisperModel))
    var whisperModelName by mutableStateOf(storedWhisperModelName(whisperModel))
    var whisperSaved by mutableStateOf(credentials.hasWhisper(whisperModel))
        private set
    private val _whisperGeminiBilingual = mutableStateOf(credentials.whisperGeminiBilingual())
    val whisperGeminiBilingual: Boolean by _whisperGeminiBilingual
    private val _whisperGeminiThinking = mutableStateOf(credentials.whisperGeminiThinking())
    val whisperGeminiThinking: Boolean by _whisperGeminiThinking
    private val _whisperGeminiEffort = mutableStateOf(credentials.whisperGeminiEffort())
    val whisperGeminiEffort: String by _whisperGeminiEffort
    private val _whisperGeminiRelaxSafety = mutableStateOf(credentials.whisperGeminiRelaxSafety())
    val whisperGeminiRelaxSafety: Boolean by _whisperGeminiRelaxSafety
    private val _whisperGeminiSimplifyFillers = mutableStateOf(credentials.whisperGeminiSimplifyFillers())
    val whisperGeminiSimplifyFillers: Boolean by _whisperGeminiSimplifyFillers
    var translatePlatform by mutableStateOf(credentials.translatePlatform())
    var activeTranslatePlatform by mutableStateOf(credentials.translatePlatform())
        private set
    var translateToken by mutableStateOf(credentials.translateToken(translatePlatform).orEmpty())
    var translateModel by mutableStateOf(credentials.translateModelInput(translatePlatform))
    var translateSaved by mutableStateOf(credentials.hasTranslate())
        private set
    private var translateGoogleTokenVersion by mutableIntStateOf(0)
    var translateThinking by mutableStateOf(graph.credentials.translateThinking())
        private set
    var translateEffort by mutableStateOf(graph.credentials.translateEffort(credentials.translatePlatform()))
        private set
    var translateGoogleRelaxSafety by mutableStateOf(graph.credentials.translateGoogleRelaxSafety())
        private set
    var translateAutoPolish by mutableStateOf(graph.credentials.translateAutoPolish())
        private set
    var translateSimplifyFillers by mutableStateOf(graph.credentials.translateSimplifyFillers())
        private set
    var translateJapaneseProofread by mutableStateOf(graph.credentials.translateJapaneseProofread())
        private set
    var translateJapaneseMerge by mutableStateOf(graph.credentials.translateJapaneseMerge())
        private set
    var translateAutoCorrect by mutableStateOf(graph.credentials.translateAutoCorrect())
        private set

    private var whisperBaseline by mutableStateOf(persistedWhisperBaseline())
    private var translateBaseline by mutableStateOf(persistedTranslateBaseline())
    private data class WhisperDraft(val base: String, val token: String, val modelName: String)
    private data class TranslateDraft(val token: String, val model: String)
    // 切换模型/平台但尚未保存时保留各自的编辑内容，避免下一次切换丢失输入。
    private val whisperDrafts = KeyedDraft<String, WhisperDraft>()
    private val translateDrafts = KeyedDraft<TranslatePlatform, TranslateDraft>()
    val whisperModified: Boolean
        get() = whisperBaseline.isModified(whisperModel, whisperBase, whisperToken, whisperModelName)
    val translateModified: Boolean
        get() = translateBaseline.isModified(translatePlatform.name, translateToken, translateModel)
    val canFillTranslateGoogleKey: Boolean
        get() {
            translateGoogleTokenVersion
            if (whisperModel != WHISPER_MODEL_GEMINI) return false
            val translateKey = credentials.translateToken(TranslatePlatform.GOOGLE_AI_STUDIO)
                ?.takeIf { it.isNotBlank() } ?: return false
            return translateKey != whisperToken.trim()
        }

    private fun storedWhisperBase(model: String) =
        if (isOnDeviceWhisperModel(model)) "" else credentials.whisperBaseUrl(model).orEmpty()

    private fun storedWhisperToken(model: String) =
        if (isOnDeviceWhisperModel(model)) "" else credentials.whisperToken(model).orEmpty()

    private fun storedWhisperModelName(model: String) =
        if (model == WHISPER_MODEL_GEMINI) credentials.whisperModelNameInput(model) else ""

    private fun persistedWhisperBaseline(): SettingsInputBaseline {
        val model = credentials.resolvedWhisperModel()
        return SettingsInputBaseline(
            model, storedWhisperBase(model), storedWhisperToken(model), storedWhisperModelName(model),
        )
    }

    private fun persistedTranslateBaseline(): SettingsInputBaseline {
        val platform = credentials.translatePlatform()
        return SettingsInputBaseline(platform.name, credentials.translateToken(platform).orEmpty(), credentials.translateModelInput(platform))
    }

    fun selectWhisperModel(id: String) {
        if (id == whisperModel) return
        whisperDrafts.stash(whisperModel, WhisperDraft(whisperBase, whisperToken, whisperModelName))
        applyWhisperModel(id)
    }

    private fun applyWhisperModel(id: String) {
        whisperModel = id
        val draft = whisperDrafts.restoreOr(id) {
            WhisperDraft(storedWhisperBase(id), storedWhisperToken(id), storedWhisperModelName(id))
        }
        whisperBase = draft.base
        whisperToken = draft.token
        whisperModelName = draft.modelName
        whisperSaved = credentials.hasWhisper(id)
        whisperBaseline = persistedWhisperBaseline()
    }

    fun saveWhisper() {
        if (whisperModel == WHISPER_MODEL_GEMINI &&
            geminiWhisperEndpoint(whisperModelName) == null
        ) {
            graph.show(R.string.whisper_error_invalid_model)
            return
        }
        credentials.saveWhisper(whisperBase, whisperToken, whisperModel, whisperModelName)
        whisperDrafts.clear(whisperModel)
        applyWhisperModel(credentials.resolvedWhisperModel())
    }

    fun fillWhisperTokenFromTranslate() {
        val key = credentials.translateToken(TranslatePlatform.GOOGLE_AI_STUDIO)
            ?.takeIf { it.isNotBlank() } ?: return
        whisperToken = key
    }

    fun setWhisperGeminiBilingual(enabled: Boolean) {
        credentials.saveWhisperGeminiBilingual(enabled)
        _whisperGeminiBilingual.value = credentials.whisperGeminiBilingual()
    }

    fun setWhisperGeminiThinking(enabled: Boolean) {
        credentials.saveWhisperGeminiThinking(enabled)
        _whisperGeminiThinking.value = credentials.whisperGeminiThinking()
    }

    fun setWhisperGeminiEffort(value: String) {
        credentials.saveWhisperGeminiEffort(value)
        _whisperGeminiEffort.value = credentials.whisperGeminiEffort()
    }

    fun setWhisperGeminiRelaxSafety(enabled: Boolean) {
        credentials.saveWhisperGeminiRelaxSafety(enabled)
        _whisperGeminiRelaxSafety.value = credentials.whisperGeminiRelaxSafety()
    }

    fun setWhisperGeminiSimplifyFillers(enabled: Boolean) {
        credentials.saveWhisperGeminiSimplifyFillers(enabled)
        _whisperGeminiSimplifyFillers.value = credentials.whisperGeminiSimplifyFillers()
    }

    internal fun deleteOfflineModel(model: OfflineWhisperModel) {
        graph.launchGuarded(viewModelScope, R.string.settings_model_error_delete) {
            if (!graph.whisper.deleteOfflineModel(model)) {
                graph.show(R.string.settings_model_in_use, whisperModelLabel(getApplication<Application>(), model.id))
            }
        }
    }

    internal fun downloadOfflineModel(model: OfflineWhisperModel, source: ModelDownloadSource) {
        if (!OfflineModelDownloadService.start(getApplication(), model, source)) {
            graph.show(R.string.settings_model_start_failed)
        }
    }

    fun clearWhisper() {
        credentials.clearWhisper(whisperModel)
        whisperDrafts.clear(whisperModel)
        applyWhisperModel(whisperModel)
    }

    fun selectTranslatePlatform(platform: TranslatePlatform) {
        if (platform == translatePlatform) return
        translateDrafts.stash(translatePlatform, TranslateDraft(translateToken, translateModel))
        applyTranslatePlatform(platform)
    }

    private fun applyTranslatePlatform(platform: TranslatePlatform) {
        translatePlatform = platform
        val draft = translateDrafts.restoreOr(platform) {
            TranslateDraft(credentials.translateToken(platform).orEmpty(), credentials.translateModelInput(platform))
        }
        translateToken = draft.token
        translateModel = draft.model
        translateSaved = credentials.translateToken(platform).orEmpty().isNotEmpty()
        translateBaseline = persistedTranslateBaseline()
    }

    /** 清除确认里明确列出会清掉的自定义地址与模型名。 */
    fun savedWhisperBase(): String =
        if (isOnDeviceWhisperModel(whisperModel)) "" else credentials.whisperBaseUrl(whisperModel).orEmpty()

    fun savedWhisperModelName(): String? = if (whisperModel == WHISPER_MODEL_GEMINI) {
        val raw = credentials.whisperModelNameInput(whisperModel)
        if (raw.isEmpty()) GEMINI_DEFAULT_MODEL else normalizeGeminiModel(raw) ?: raw
    } else null

    fun savedTranslateModel(): String = credentials.translateModel(translatePlatform)

    fun saveTranslate() {
        credentials.saveTranslate(translatePlatform, translateToken, translateModel)
        translateDrafts.clear(translatePlatform)
        applyTranslatePlatform(credentials.translatePlatform())
        activeTranslatePlatform = credentials.translatePlatform()
        translateEffort = credentials.translateEffort(activeTranslatePlatform)
        translateGoogleTokenVersion++
    }

    fun clearTranslate() {
        credentials.clearTranslate(translatePlatform)
        translateDrafts.clear(translatePlatform)
        applyTranslatePlatform(translatePlatform)
        translateGoogleTokenVersion++
    }

    fun setThinking(enabled: Boolean) {
        graph.credentials.saveTranslateThinking(enabled)
        translateThinking = graph.credentials.translateThinking()
    }

    fun setEffort(value: String) {
        graph.credentials.saveTranslateEffort(activeTranslatePlatform, value)
        translateEffort = graph.credentials.translateEffort(activeTranslatePlatform)
    }

    fun setGoogleRelaxSafety(enabled: Boolean) {
        graph.credentials.saveTranslateGoogleRelaxSafety(enabled)
        translateGoogleRelaxSafety = graph.credentials.translateGoogleRelaxSafety()
    }

    fun setAutoPolish(enabled: Boolean) {
        graph.credentials.saveTranslateAutoPolish(enabled)
        translateAutoPolish = graph.credentials.translateAutoPolish()
    }

    fun setSimplifyFillers(enabled: Boolean) {
        graph.credentials.saveTranslateSimplifyFillers(enabled)
        translateSimplifyFillers = graph.credentials.translateSimplifyFillers()
    }

    fun setAutoCorrect(enabled: Boolean) {
        graph.credentials.saveTranslateAutoCorrect(enabled)
        translateAutoCorrect = graph.credentials.translateAutoCorrect()
    }

    fun setJapaneseProofread(enabled: Boolean) {
        graph.credentials.saveTranslateJapaneseProofread(enabled)
        translateJapaneseProofread = graph.credentials.translateJapaneseProofread()
    }

    fun setJapaneseMerge(enabled: Boolean) {
        graph.credentials.saveTranslateJapaneseMerge(enabled)
        translateJapaneseMerge = graph.credentials.translateJapaneseMerge()
    }
}

@Composable
private fun WhisperSetupPathSelector(
    selectedPath: WhisperSetupPath,
    onSelectPath: (WhisperSetupPath) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.settings_whisper_path_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
        WhisperSetupPath.entries.forEach { path ->
            val selected = path == selectedPath
            val (titleRes, descRes, icon) = when (path) {
                WhisperSetupPath.ON_DEVICE -> Triple(
                    R.string.settings_whisper_path_on_device_title,
                    R.string.settings_whisper_path_on_device_desc,
                    Icons.Default.PhoneAndroid,
                )
                WhisperSetupPath.CLOUD -> Triple(
                    R.string.settings_whisper_path_cloud_title,
                    R.string.settings_whisper_path_cloud_desc,
                    Icons.Default.Cloud,
                )
                WhisperSetupPath.SELF_HOSTED_LAN -> Triple(
                    R.string.settings_whisper_path_lan_title,
                    R.string.settings_whisper_path_lan_desc,
                    Icons.Default.Router,
                )
            }
            Surface(
                shape = MaterialTheme.shapes.large,
                color = if (selected) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                contentColor = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = { onSelectPath(path) },
                    ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, contentDescription = null)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(titleRes),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (selected) {
                                StatusBadge(
                                    text = stringResource(R.string.settings_whisper_path_selected),
                                    tone = StatusTone.Active,
                                )
                            }
                        }
                        Text(
                            text = stringResource(descRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WhisperModelField(path: WhisperSetupPath, model: String, onModel: (String) -> Unit) {
    val options = when (path) {
        WhisperSetupPath.ON_DEVICE -> listOf(SENSE_VOICE_MODEL, PARAKEET_MODEL)
        WhisperSetupPath.CLOUD -> listOf(WHISPER_MODEL_QWEN, WHISPER_MODEL_GEMINI)
        WhisperSetupPath.SELF_HOSTED_LAN -> listOf(WHISPER_MODEL_QWEN3)
    }
    SettingsOptionDropdown(
        label = stringResource(R.string.settings_model_label),
        valueText = stringResource(whisperModelLabelRes(model) ?: R.string.settings_model_sensevoice),
        options = options,
        optionText = { id -> stringResource(whisperModelLabelRes(id) ?: R.string.settings_model_sensevoice) },
        onSelect = onModel,
    )
}

@Composable
private fun TranslatePlatformField(platform: TranslatePlatform, onPlatform: (TranslatePlatform) -> Unit) {
    SettingsOptionDropdown(
        label = stringResource(R.string.settings_platform_label),
        valueText = stringResource(platform.labelRes),
        options = TranslatePlatform.entries,
        optionText = { item -> stringResource(item.labelRes) },
        onSelect = onPlatform,
    )
}

private fun whisperAddressHint(model: String): (@Composable () -> Unit)? = when (model) {
    WHISPER_MODEL_QWEN3 -> {
        { Text(stringResource(R.string.settings_base_required)) }
    }
    else -> null
}

@Composable
private fun OfflineModelPanel(
    model: OfflineWhisperModel,
    state: OfflineWhisperModelState,
    onDownload: (ModelDownloadSource) -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    var sourceDialog by rememberSaveable(model.id) { mutableStateOf(false) }
    if (sourceDialog) {
        ModelDownloadDialog(
            model = model,
            onDismiss = { sourceDialog = false },
            onDownload = {
                sourceDialog = false
                onDownload(it)
            },
        )
    }
    when (state) {
        OfflineWhisperModelState.NotDownloaded -> Column {
            Text(
                stringResource(R.string.settings_model_not_downloaded, model.installedMiB),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AppPrimaryButton(
                text = stringResource(R.string.settings_download_model),
                onClick = { sourceDialog = true },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        is OfflineWhisperModelState.Downloading -> Column {
            val fraction = if (state.bytesTotal > 0L) {
                (state.bytesDone.toFloat() / state.bytesTotal).coerceIn(0f, 1f)
            } else {
                0f
            }
            RoundedProgress(
                progress = fraction,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                "${state.source.label} · ${(fraction * 100).toInt()}% · ${state.bytesDone / 1024 / 1024} / ${state.bytesTotal / 1024 / 1024} MiB",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            AppOutlinedButton(
                text = stringResource(R.string.settings_cancel_download),
                onClick = onCancel,
                compact = true,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        OfflineWhisperModelState.Ready -> {
            var confirmDelete by rememberSaveable(model.id) { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.settings_model_downloaded),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                AppOutlinedButton(
                    text = stringResource(R.string.settings_delete_model),
                    onClick = { confirmDelete = true },
                    destructive = true,
                    compact = true,
                )
            }
            if (confirmDelete) {
                ConfirmActionDialog(
                    title = stringResource(R.string.settings_delete_model_title),
                    message = stringResource(R.string.settings_delete_model_message, stringResource(whisperModelLabelRes(model.id) ?: R.string.settings_model_sensevoice)),
                    confirmLabel = stringResource(R.string.common_delete),
                    onConfirm = { confirmDelete = false; onDelete() },
                    onDismiss = { confirmDelete = false },
                )
            }
        }
        is OfflineWhisperModelState.Failed -> Column {
            Text(
                stringResource(R.string.settings_download_failed, state.message.asString()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            AppPrimaryButton(
                text = stringResource(R.string.common_retry),
                onClick = { sourceDialog = true },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun ModelDownloadDialog(
    model: OfflineWhisperModel,
    onDismiss: () -> Unit,
    onDownload: (ModelDownloadSource) -> Unit,
) {
    var source by rememberSaveable(model.id) { mutableStateOf(ModelDownloadSource.GitHub) }
    SettingsRadioDialog(
        title = stringResource(R.string.settings_choose_model_source),
        options = ModelDownloadSource.entries,
        selected = source,
        optionTitle = { it.label },
        optionSummary = { option ->
            stringResource(R.string.settings_model_size_summary, model.downloadMiB(option), model.installedMiB)
        },
        onSelect = { source = it },
        onDismiss = onDismiss,
        confirmLabel = stringResource(R.string.common_download),
        onConfirm = { onDownload(source) },
    )
}

@Composable
private fun ThinkingEffortOptions(
    efforts: List<TranslateEffort>,
    selectedEffort: String,
    onSelect: (String) -> Unit,
) {
    Text(stringResource(R.string.settings_thinking_effort), modifier = Modifier.padding(top = 4.dp))
    efforts.forEach { effort ->
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = effort.value == selectedEffort,
                    onClick = { onSelect(effort.value) },
                    role = Role.RadioButton,
                )
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = effort.value == selectedEffort,
                onClick = null,
            )
            Text(stringResource(effort.labelRes), modifier = Modifier.padding(start = 8.dp))
        }
    }
}

private enum class ModelHelpTopic {
    WHISPER_CONFIG,
    WHISPER_BEHAVIOR,
    TRANSLATE_CONFIG,
    TRANSLATE_BEHAVIOR,
}

@Composable
private fun ModelHelpDialog(topic: ModelHelpTopic, onDismiss: () -> Unit) {
    val (titleRes, paragraphRes) = when (topic) {
        ModelHelpTopic.WHISPER_CONFIG -> R.string.settings_whisper_config_help_title to listOf(
            R.string.settings_whisper_help_intro,
            R.string.settings_whisper_help_qwen_audio,
            R.string.settings_whisper_help_google_ai_studio,
            R.string.settings_whisper_help_qwen3,
            R.string.settings_whisper_help_offline,
        )
        ModelHelpTopic.WHISPER_BEHAVIOR -> R.string.settings_whisper_behavior_help_title to listOf(
            R.string.settings_whisper_help_gemini_bilingual,
            R.string.settings_whisper_help_gemini_thinking,
            R.string.settings_whisper_help_gemini_relax_safety,
            R.string.settings_whisper_help_gemini_simplify_fillers,
        )
        ModelHelpTopic.TRANSLATE_CONFIG -> R.string.settings_translate_config_help_title to listOf(
            R.string.settings_translate_help_intro,
            R.string.settings_translate_help_default_models,
        )
        ModelHelpTopic.TRANSLATE_BEHAVIOR -> R.string.settings_translate_behavior_help_title to listOf(
            R.string.settings_translate_help_thinking,
            R.string.settings_translate_help_relax_safety,
            R.string.settings_translate_help_polish,
            R.string.settings_translate_help_simplify_fillers,
            R.string.settings_translate_help_proofread,
            R.string.settings_translate_help_merge,
            R.string.settings_translate_help_tuning,
        )
    }
    SettingsHelpDialog(
        title = stringResource(titleRes),
        paragraphs = paragraphRes.map { stringResource(it) },
        onDismiss = onDismiss,
    )
}
