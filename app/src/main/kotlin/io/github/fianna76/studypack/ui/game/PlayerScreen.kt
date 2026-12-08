package io.github.fianna76.studypack.ui.game

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.ui.components.BackButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Someone else's group game, played inside the app: the host's player page (local network or online room) in a
 * WebView, rather than handing the address to the browser. Leave takes the player out of the game (the page tells the
 * host) and comes back here, ready to join the next one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PlayerScreen(url: String, onLeave: () -> Unit) {
    var leaving by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf<String?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val scope = rememberCoroutineScope()
    // Everyone is watching the questions: the screen stays on while playing.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val leave: () -> Unit = {
        leaving = false
        // The page tells the host this player left; the app goes back as soon as it has (or after a second).
        val web = webView
        if (web == null) {
            onLeave()
        } else {
            var done = false
            val finish = {
                if (!done) {
                    done = true
                    onLeave()
                }
            }
            web.evaluateJavascript("(window.studypackLeave ? window.studypackLeave() : Promise.resolve()).then(() => 'left')") { finish() }
            scope.launch {
                delay(LEAVE_TIMEOUT_MS)
                finish()
            }
        }
    }
    BackHandler { leaving = true }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { BackButton { leaving = true } },
                title = {
                    Column {
                        Text(stringResource(R.string.game_join_a_game))
                        Text(
                            url.removePrefix("https://").removePrefix("http://"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = { TextButton(onClick = { leaving = true }) { Text(stringResource(R.string.game_leave)) } },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        settings.javaScriptEnabled = true
                        // The player's ID and name are kept in localStorage, so a reload rejoins as the same player.
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        // confirm() ("End the game for everyone?") needs a chrome client to show its dialog.
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                loading = true
                                failed = null
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                loading = false
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) {
                                    loading = false
                                    failed = error.description?.toString()
                                }
                            }

                            // The game stays in the app; links elsewhere (none on the player page) open in the browser.
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val target = request.url
                                val start = android.net.Uri.parse(url)
                                if (target.host == start.host && target.port == start.port) return false
                                runCatching { view.context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, target)) }
                                return true
                            }
                        }
                        loadUrl(url)
                        webView = this
                    }
                },
                onRelease = { it.destroy() },
            )
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            failed?.let { message ->
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text(stringResource(R.string.game_player_failed), style = MaterialTheme.typography.titleMedium)
                    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { webView?.reload() }) { Text(stringResource(R.string.game_player_retry)) }
                }
            }
        }
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(R.string.game_leave_title)) },
            text = { Text(stringResource(R.string.game_leave_body)) },
            confirmButton = { TextButton(onClick = leave) { Text(stringResource(R.string.game_leave)) } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.game_keep_playing)) } },
        )
    }
}

private const val LEAVE_TIMEOUT_MS = 1_000L
