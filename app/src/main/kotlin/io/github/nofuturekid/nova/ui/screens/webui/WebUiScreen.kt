package io.github.nofuturekid.nova.ui.screens.webui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.net.http.SslError
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.nofuturekid.nova.data.api.TrustDecision
import io.github.nofuturekid.nova.data.api.decidePinnedTrust
import io.github.nofuturekid.nova.data.api.sha256Hex
import io.github.nofuturekid.nova.ui.components.ConfirmDialog
import io.github.nofuturekid.nova.ui.components.ConfirmRequest
import io.github.nofuturekid.nova.ui.components.Tone
import io.github.nofuturekid.nova.ui.components.UC
import io.github.nofuturekid.nova.ui.components.UnraidIconButton
import io.github.nofuturekid.nova.ui.theme.UnraidTheme

/** A certificate error waiting for the user's answer; [previous] is the trusted fingerprint when it changed. */
private class SslPrompt(val handler: SslErrorHandler, val hostPort: String, val sha256: String, val previous: String?)

/** A container's web UI inside the app. */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WebUiScreen(
    title: String,
    url: String,
    onClose: () -> Unit,
    vm: WebUiViewModel = hiltViewModel(),
) {
    val t = UnraidTheme.colors
    val context = LocalContext.current
    val pins by vm.pins.collectAsStateWithLifecycle()
    val close by rememberUpdatedState(onClose)
    var webView by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var sslPrompt by remember { mutableStateOf<SslPrompt?>(null) }
    var fileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

    // Every certificate error gets exactly one answer, whichever of confirm, cancel or leaving comes first.
    fun answer(prompt: SslPrompt, trust: Boolean) {
        if (sslPrompt !== prompt) return
        sslPrompt = null
        if (trust) {
            vm.pin(prompt.hostPort, prompt.sha256)
            prompt.handler.proceed()
        } else {
            prompt.handler.cancel()
        }
    }

    // The page's file input stays dead until its callback is called, so it is called on every path.
    val fileChooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uris = if (result.resultCode != Activity.RESULT_OK || data == null) null else
            data.clipData?.let { clip -> Array(clip.itemCount) { clip.getItemAt(it).uri } } ?: data.data?.let { arrayOf(it) }
        fileCallback?.onReceiveValue(uris)
        fileCallback = null
    }

    DisposableEffect(Unit) {
        onDispose {
            sslPrompt?.let { answer(it, trust = false) }
            fileCallback?.onReceiveValue(null)
            fileCallback = null
            CookieManager.getInstance().flush()
        }
    }

    // WebView writes cookies to disk late; without this, a login is lost when the app is closed soon after it.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { CookieManager.getInstance().flush() }

    BackHandler(enabled = canGoBack) { webView?.goBack() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bg)
            // The keyboard's final height, not the animated one: a WebView scrolls the focused input into
            // view on the first resize only, so an animated height leaves the input behind the keyboard.
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.imeAnimationTarget)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UnraidIconButton(icon = { UC.X(20.dp, t.text) }, onClick = onClose, contentDescription = "Close")
            Text(
                title,
                color = t.text,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            UnraidIconButton(icon = { UC.Refresh(20.dp, t.text) }, onClick = { webView?.reload() }, contentDescription = "Reload")
            UnraidIconButton(
                icon = { UC.Link(20.dp, t.text) },
                onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, (webView?.url ?: url).toUri())) } },
                contentDescription = "Open in browser",
            )
        }
        if (progress < 100) {
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth().height(2.dp))
        } else {
            Spacer(Modifier.height(2.dp))
        }

        // The page starts only once the stored pins are read, so its first certificate check sees them.
        if (pins != null) AndroidView(
            // Unclipped, a WebView paints over the whole window, toolbar included.
            modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds(),
            // The composition's context is the activity, which JavaScript alert and confirm dialogs need.
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    webViewClient = object : WebViewClient() {
                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                            canGoBack = view.canGoBack()
                        }

                        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                            val cert = error.certificate.x509Certificate
                            val hostPort = pinKey(error.url)
                            if (cert == null || hostPort == null) {
                                handler.cancel()
                                return
                            }
                            val presented = sha256Hex(cert)
                            val pinned = vm.pins.value.orEmpty()[hostPort]
                            val d = decidePinnedTrust(defaultTrusts = false, pinned = pinned, presented = presented)
                            when {
                                d == TrustDecision.Accept -> handler.proceed()
                                sslPrompt != null -> handler.cancel() // one question at a time
                                else -> sslPrompt = SslPrompt(handler, hostPort, presented, previous = (d as? TrustDecision.Changed)?.pinned)
                            }
                        }

                        // A crashed page must not take the app with it.
                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            close()
                            return true
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) {
                            progress = newProgress
                        }

                        override fun onShowFileChooser(
                            view: WebView,
                            callback: ValueCallback<Array<Uri>>,
                            params: FileChooserParams,
                        ): Boolean {
                            fileCallback?.onReceiveValue(null)
                            fileCallback = callback
                            runCatching { fileChooser.launch(params.createIntent()) }.onFailure {
                                fileCallback = null
                                callback.onReceiveValue(null)
                            }
                            return true
                        }
                    }
                    setDownloadListener { dlUrl, userAgent, contentDisposition, mimeType, _ ->
                        // shortcut: DownloadManager rejects self-signed certificates, so such downloads fail; fetch through the page if that matters.
                        runCatching {
                            // guessFileName would rename report.zip to report.bin for the generic type.
                            val nameType = mimeType.takeUnless { it == "application/octet-stream" }
                            val request = DownloadManager.Request(dlUrl.toUri())
                                .setMimeType(mimeType)
                                .addRequestHeader("User-Agent", userAgent)
                                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                .setDestinationInExternalPublicDir(
                                    Environment.DIRECTORY_DOWNLOADS,
                                    URLUtil.guessFileName(dlUrl, contentDisposition, nameType),
                                )
                            CookieManager.getInstance().getCookie(dlUrl)?.let { request.addRequestHeader("Cookie", it) }
                            ctx.getSystemService(DownloadManager::class.java).enqueue(request)
                        }.onFailure {
                            Toast.makeText(ctx, "Can't download this here. Open the page in the browser.", Toast.LENGTH_SHORT).show()
                        }
                    }
                    loadUrl(url)
                    webView = this
                }
            },
            onRelease = { it.destroy() },
        )
    }

    sslPrompt?.let { p ->
        ConfirmDialog(
            request = ConfirmRequest(
                title = if (p.previous == null) "Trust this certificate?" else "Certificate changed",
                body = if (p.previous == null) {
                    "${p.hostPort} presented a self-signed certificate. Trust it for this address?\n\nSHA-256: ${p.sha256}"
                } else {
                    "${p.hostPort} presented a different certificate from the one you trusted. " +
                        "Only trust it if you changed it yourself.\n\nWas: ${p.previous}\n\nSHA-256: ${p.sha256}"
                },
                confirmLabel = if (p.previous == null) "Trust" else "Trust new",
                tone = if (p.previous == null) Tone.Accent else Tone.Danger,
                icon = if (p.previous == null) null else { { UC.Alert(22.dp, t.danger) } },
                onConfirm = { answer(p, trust = true) },
            ),
            onDismiss = { answer(p, trust = false) },
        )
    }
}
