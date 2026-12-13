package com.nanahoshi.audioplayer.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.appPreferences
import com.nanahoshi.audioplayer.ui.components.ConfirmActionDialog

private const val PREFS_NOTIFICATIONS = "notifications"
private const val KEY_POST_NOTIFICATIONS_REQUESTED = "post_notifications_requested"

/**
 * 在 Activity 重建（旋转/配置变更）期间保留待执行的任务回调与权限说明弹窗状态，
 * 确保授权、拒绝或关闭后仅消费执行一次。
 */
internal class NotificationPermissionViewModel : ViewModel() {
    var showExplanation by mutableStateOf(false)
        private set
    private var pendingAction: (() -> Unit)? = null

    fun requestWithExplanation(action: () -> Unit) {
        pendingAction = action
        showExplanation = true
    }

    fun hideExplanation() {
        showExplanation = false
    }

    fun consumePending() {
        showExplanation = false
        val next = pendingAction
        pendingAction = null
        next?.invoke()
    }
}

/**
 * 前台任务通知权限协调器。
 * 仅在 Android 13+（TIRAMISU）缺少 `POST_NOTIFICATIONS` 且本安装周期尚未引导/请求过时，
 * 展示简短说明并发起系统授权；无论允许、拒绝或取消，均继续执行用户的任务回调。
 */
internal class NotificationPermissionRequester(val run: (() -> Unit) -> Unit)

@Composable
internal fun rememberNotificationPermissionRequester(
    holder: NotificationPermissionViewModel = viewModel(),
): NotificationPermissionRequester {
    val context = LocalContext.current
    val prefs = remember(context) { appPreferences(context, PREFS_NOTIFICATIONS) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        holder.consumePending()
    }

    if (holder.showExplanation) {
        ConfirmActionDialog(
            title = stringResource(R.string.notification_permission_title),
            message = stringResource(R.string.notification_permission_message),
            confirmLabel = stringResource(R.string.notification_permission_allow),
            dismissLabel = stringResource(R.string.notification_permission_later),
            destructive = false,
            onConfirm = {
                holder.hideExplanation()
                prefs.edit().putBoolean(KEY_POST_NOTIFICATIONS_REQUESTED, true).apply()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    try {
                        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } catch (_: Exception) {
                        holder.consumePending()
                    }
                } else {
                    holder.consumePending()
                }
            },
            onDismiss = {
                prefs.edit().putBoolean(KEY_POST_NOTIFICATIONS_REQUESTED, true).apply()
                holder.consumePending()
            },
        )
    }

    return remember(context, prefs, holder) {
        NotificationPermissionRequester { action ->
            val needsRequest = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED &&
                !prefs.getBoolean(KEY_POST_NOTIFICATIONS_REQUESTED, false)
            if (!needsRequest) {
                action()
            } else if (context.findActivity() == null) {
                prefs.edit().putBoolean(KEY_POST_NOTIFICATIONS_REQUESTED, true).apply()
                action()
            } else {
                holder.requestWithExplanation(action)
            }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
