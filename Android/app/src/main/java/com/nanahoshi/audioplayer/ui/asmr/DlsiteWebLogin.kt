package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.R
import androidx.compose.ui.res.stringResource

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.nanahoshi.audioplayer.ui.components.RoundedProgress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nanahoshi.audioplayer.dlsite.DLSITE_PLAY_SIGN_URL
import com.nanahoshi.audioplayer.dlsite.mergeDlsiteCookies
import com.nanahoshi.audioplayer.ui.components.AppPrimaryButton
import com.nanahoshi.audioplayer.ui.components.AppTopBar

private const val LOGIN_URL = "https://login.dlsite.com/login?user=self"

private val COOKIE_URLS = listOf(
    "https://login.dlsite.com/",
    "https://www.dlsite.com/",
    "https://www.dlsite.com/maniax/",
    "https://play.dlsite.com/",
    DLSITE_PLAY_SIGN_URL,
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun DlsiteWebLoginDialog(
    loading: Boolean,
    error: String?,
    onComplete: (Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var pageLoading by remember { mutableStateOf(true) }
    var localError by remember { mutableStateOf<String?>(null) }
    val webView = remember(context, resources) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportMultipleWindows(false)
            settings.javaScriptCanOpenWindowsAutomatically = false
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    pageLoading = true
                    localError = null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    pageLoading = false
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        pageLoading = false
                        localError = resources.getString(R.string.dlsite_web_load_failed)
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    if (request?.isForMainFrame != true || errorResponse == null) return
                    val statusCode = errorResponse.statusCode
                    val host = request.url?.host
                    if (shouldIgnoreDlsiteWebHttpError(statusCode, host, errorResponse.responseHeaders)) {
                        return
                    }
                    pageLoading = false
                    localError = resources.getString(R.string.dlsite_web_http_error, statusCode)
                }
            }
            webChromeClient = WebChromeClient()
            loadUrl(LOGIN_URL)
        }
    }
    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
    }
    Dialog(
        onDismissRequest = {
            if (webView.canGoBack()) webView.goBack() else onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                AppTopBar(
                    title = stringResource(R.string.dlsite_web_login_title),
                    onBack = onDismiss,
                    navigationIcon = Icons.Default.Close,
                    navigationContentDescription = stringResource(R.string.a11y_close),
                    actions = {
                        IconButton(onClick = { webView.reload() }) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.a11y_refresh))
                        }
                    },
                )
                if (pageLoading || loading) {
                    RoundedProgress(progress = null)
                }
                AndroidView(
                    factory = { webView },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.dlsite_web_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        (error ?: localError)?.let { message ->
                            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        AppPrimaryButton(
                            stringResource(if (loading) R.string.dlsite_web_verifying else R.string.dlsite_web_done),
                            onClick = {
                                localError = null
                                val cookiesByUrl = readDlsiteWebCookies()
                                if (!cookiesByUrl.values.any { mergeDlsiteCookies(it).isNotBlank() }) {
                                    localError = resources.getString(R.string.dlsite_web_not_read)
                                } else {
                                    onComplete(cookiesByUrl)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !loading,
                        )
                    }
                }
            }
        }
    }
}

private fun readDlsiteWebCookies(): Map<String, String> {
    val manager = CookieManager.getInstance()
    return buildMap {
        COOKIE_URLS.forEach { url ->
            val raw = manager.getCookie(url)?.trim()
            if (!raw.isNullOrBlank()) put(url, raw)
        }
    }
}

internal fun clearDlsiteWebCookies() {
    val manager = CookieManager.getInstance()
    manager.removeAllCookies(null)
    manager.flush()
}

internal fun shouldIgnoreDlsiteWebHttpError(
    statusCode: Int,
    host: String?,
    responseHeaders: Map<String, String>?,
): Boolean {
    if (statusCode < 400) return true
    if (statusCode != 403) return false
    val cfMitigated = responseHeaders?.entries
        ?.firstOrNull { it.key.equals("Cf-Mitigated", ignoreCase = true) }
        ?.value
    return cfMitigated.equals("challenge", ignoreCase = true) ||
        host.equals("login.dlsite.com", ignoreCase = true)
}
