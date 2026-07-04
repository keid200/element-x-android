/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.call.impl.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.viewinterop.AndroidView
import io.element.android.features.call.impl.R
import io.element.android.features.call.impl.pip.PictureInPictureEvent
import io.element.android.features.call.impl.pip.PictureInPictureState
import io.element.android.features.call.impl.pip.aPictureInPictureState
import io.element.android.features.call.impl.utils.InvalidAudioDeviceReason
import io.element.android.features.call.impl.utils.WebViewAudioManager
import io.element.android.features.call.impl.utils.WebViewPipController
import io.element.android.features.call.impl.utils.WebViewWidgetMessageInterceptor
import io.element.android.libraries.architecture.AsyncData
import io.element.android.libraries.designsystem.components.ProgressDialog
import io.element.android.libraries.designsystem.components.dialogs.ErrorDialog
import io.element.android.libraries.designsystem.preview.ElementPreview
import io.element.android.libraries.designsystem.preview.PreviewsDayNight
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.ui.strings.CommonStrings
import org.json.JSONObject
import timber.log.Timber

typealias RequestPermissionCallback = (Array<String>) -> Unit

interface CallScreenNavigator {
    fun close()
}

@Composable
internal fun CallScreenView(
    state: CallScreenState,
    pipState: PictureInPictureState,
    onConsoleMessage: (ConsoleMessage) -> Unit,
    requestPermissions: (Array<String>, RequestPermissionCallback) -> Unit,
    modifier: Modifier = Modifier,
) {
    var callWebView by remember { mutableStateOf<WebView?>(null) }

    fun handleBack(fromNative: Boolean = false) {
        when (CallScreenBackPressPolicy.resolve(supportPip = pipState.supportPip, hasWebView = callWebView != null, fromNative)) {
            CallScreenBackPressAction.EnterPictureInPicture ->
                pipState.eventSink(PictureInPictureEvent.EnterPictureInPicture)
            CallScreenBackPressAction.DispatchEscapeToWebView ->
                callWebView?.dispatchEscKeyEvent()
            null -> Timber.d("Back press with unsupported pip is a no-op")
        }
    }

    BackHandler {
        handleBack(fromNative = true)
    }
    if (state.webViewError != null) {
        ErrorDialog(
            content = buildString {
                append(stringResource(CommonStrings.error_unknown))
                state.webViewError.takeIf { it.isNotEmpty() }?.let { append("\n\n").append(it) }
            },
            onSubmit = { state.eventSink(CallScreenEvent.Hangup) },
        )
    } else {
        var webViewAudioManager by remember { mutableStateOf<WebViewAudioManager?>(null) }
        val coroutineScope = rememberCoroutineScope()

        var invalidAudioDeviceReason by remember { mutableStateOf<InvalidAudioDeviceReason?>(null) }
        invalidAudioDeviceReason?.let {
            InvalidAudioDeviceDialog(invalidAudioDeviceReason = it) {
                invalidAudioDeviceReason = null
            }
        }

        CallWebView(
            modifier = modifier.consumeWindowInsets(WindowInsets.systemBars).fillMaxSize(),
            url = state.urlState,
            userAgent = state.userAgent,
            onPermissionsRequest = { request ->
                val androidPermissions = mapWebkitPermissions(request.resources)
                val callback: RequestPermissionCallback = { request.grant(it) }
                requestPermissions(androidPermissions.toTypedArray(), callback)
            },
            onConsoleMessage = onConsoleMessage,
            onCreateWebView = { webView ->
                callWebView = webView
                webView.addBackHandler(onBackPressed = ::handleBack)
                val interceptor = WebViewWidgetMessageInterceptor(
                    webView = webView,
                    onUrlLoaded = { url ->
                        webView.injectSilentCallUi()
                        webView.evaluateJavascript("controls.onBackButtonPressed = () => { backHandler.onBackPressed() }", null)
                        if (webViewAudioManager?.isInCallMode?.get() == false) {
                            Timber.d("URL $url is loaded, starting in-call audio mode")
                            webViewAudioManager?.onCallStarted()
                        } else {
                            Timber.d("Can't start in-call audio mode since the app is already in it.")
                        }
                    },
                    onError = { state.eventSink(CallScreenEvent.OnWebViewError(it)) },
                )
                webViewAudioManager = WebViewAudioManager(
                    webView = webView,
                    coroutineScope = coroutineScope,
                    onInvalidAudioDeviceAdded = { invalidAudioDeviceReason = it },
                )
                state.eventSink(CallScreenEvent.SetupMessageChannels(interceptor))
                val pipController = WebViewPipController(webView)
                pipState.eventSink(PictureInPictureEvent.SetPipController(pipController))
            },
            onDestroyWebView = {
                callWebView = null
                // Reset audio mode
                webViewAudioManager?.onCallStopped()
            }
        )
        when (state.urlState) {
            AsyncData.Uninitialized,
            is AsyncData.Loading ->
                ProgressDialog(text = stringResource(id = CommonStrings.common_please_wait))
            is AsyncData.Failure -> {
                Timber.e(state.urlState.error, "WebView failed to load URL: ${state.urlState.error.message}")
                ErrorDialog(
                    content = state.urlState.error.message.orEmpty(),
                    onSubmit = { state.eventSink(CallScreenEvent.Hangup) },
                )
            }
            is AsyncData.Success -> Unit
        }
    }
}

private const val SILENT_CALL_UI_CSS = """
html,
body,
#root {
  background: #062a3a !important;
}

body {
  color-scheme: dark !important;
}

.inRoom {
  background:
    linear-gradient(180deg, rgba(25, 25, 25, 0.96) 0, rgba(25, 25, 25, 0.96) 88px, rgba(25, 25, 25, 0) 122px),
    linear-gradient(180deg, #a8adb6 0%, #587f9d 36%, #00607d 100%) !important;
  overflow: hidden !important;
}

.header {
  min-height: calc(env(safe-area-inset-top) + 82px) !important;
  padding: env(safe-area-inset-top) 48px 8px !important;
  background: rgba(25, 25, 25, 0.96) !important;
  box-shadow: 0 10px 18px rgba(0, 0, 0, 0.24) !important;
}

.header .leftNav,
.header .rightNav {
  height: auto !important;
  margin: 0 !important;
  justify-content: center !important;
}

.header .rightNav {
  position: absolute !important;
  right: 12px !important;
  bottom: 12px !important;
  width: 32px !important;
  height: 32px !important;
  border-radius: 999px !important;
  background: rgba(255, 255, 255, 0.16) !important;
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.24) !important;
}

.roomHeaderInfo {
  display: flex !important;
  flex-direction: column !important;
  align-items: center !important;
  justify-content: center !important;
  gap: 4px !important;
  width: 100% !important;
  min-width: 0 !important;
}

.roomHeaderInfo::before {
  content: "Connecting";
  color: rgba(255, 255, 255, 0.82);
  font: 400 14px/18px system-ui, sans-serif;
}

.roomAvatar,
.participantsLine,
.nameLine > svg {
  display: none !important;
}

.nameLine {
  display: flex !important;
  justify-content: center !important;
  width: 100% !important;
  min-width: 0 !important;
}

[data-testid="roomHeader_roomName"] {
  color: #fff !important;
  font: 400 17px/22px system-ui, sans-serif !important;
  max-width: 100% !important;
  text-align: center !important;
  white-space: nowrap !important;
  overflow: hidden !important;
  text-overflow: ellipsis !important;
}

.fixedGrid,
.scrollingGrid {
  inset-inline: 0 !important;
}

[data-testid="footer-container"] {
  position: fixed !important;
  left: 0 !important;
  right: 0 !important;
  bottom: 0 !important;
  z-index: 100000 !important;
  display: flex !important;
  justify-content: center !important;
  align-items: center !important;
  min-height: calc(env(safe-area-inset-bottom) + 74px) !important;
  padding: 12px 16px calc(env(safe-area-inset-bottom) + 10px) !important;
  border-radius: 6px 6px 0 0 !important;
  background: #06131c !important;
  box-shadow: 0 -10px 20px rgba(0, 0, 0, 0.22) !important;
}

[data-testid="footer-container"] .settingsLogoContainer,
[data-testid="footer-container"] .layout,
[data-testid="footer-container"] fieldset,
[data-testid="footer-container"] .logo,
[data-testid="incall_screenshare"],
[data-testid="footer-container"] .shareScreen,
[data-testid="footer-container"] .raiseHand {
  display: none !important;
}

[data-testid="footer-container"] .buttons {
  display: flex !important;
  align-items: center !important;
  justify-content: space-between !important;
  gap: 18px !important;
  width: min(100%, 360px) !important;
}

[data-testid="footer-container"] button {
  width: 44px !important;
  height: 44px !important;
  min-width: 44px !important;
  min-height: 44px !important;
  border-radius: 999px !important;
  padding: 0 !important;
  color: #fff !important;
  background: rgba(255, 255, 255, 0.13) !important;
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.18) !important;
}

[data-testid="footer-container"] button svg {
  width: 24px !important;
  height: 24px !important;
}

[data-testid="footer-container"] button[data-kind="primary"] {
  background: rgba(255, 255, 255, 0.16) !important;
}

[data-testid="incall_leave"] {
  background: #ec1238 !important;
  box-shadow: none !important;
}

[data-testid="incall_leave"] svg {
  color: #fff !important;
}

@media (max-width: 360px) {
  [data-testid="footer-container"] .buttons {
    gap: 12px !important;
  }

  [data-testid="footer-container"] button {
    width: 42px !important;
    height: 42px !important;
    min-width: 42px !important;
    min-height: 42px !important;
  }
}
"""

private fun WebView.injectSilentCallUi() {
    val css = JSONObject.quote(SILENT_CALL_UI_CSS)
    evaluateJavascript(
        """
            (function() {
                const apply = function() {
                    let style = document.getElementById('silent-call-ui');
                    if (!style) {
                        style = document.createElement('style');
                        style.id = 'silent-call-ui';
                        document.head.appendChild(style);
                    }
                    if (style.textContent !== $css) {
                        style.textContent = $css;
                    }
                    document.documentElement.classList.add('silent-call-ui');
                    document.body && document.body.classList.add('silent-call-ui-body');
                };
                apply();
                if (!window.__silentCallUiObserver) {
                    window.__silentCallUiObserver = new MutationObserver(apply);
                    window.__silentCallUiObserver.observe(document.documentElement, { childList: true, subtree: true });
                }
                setTimeout(apply, 250);
                setTimeout(apply, 1000);
            })();
        """.trimIndent(),
        null
    )
}

@Composable
private fun InvalidAudioDeviceDialog(
    invalidAudioDeviceReason: InvalidAudioDeviceReason,
    onDismiss: () -> Unit,
) {
    ErrorDialog(
        content = when (invalidAudioDeviceReason) {
            InvalidAudioDeviceReason.BT_AUDIO_DEVICE_DISABLED -> {
                stringResource(R.string.call_invalid_audio_device_bluetooth_devices_disabled)
            }
        },
        onSubmit = onDismiss,
    )
}

@Composable
private fun CallWebView(
    url: AsyncData<String>,
    userAgent: String,
    onPermissionsRequest: (PermissionRequest) -> Unit,
    onConsoleMessage: (ConsoleMessage) -> Unit,
    onCreateWebView: (WebView) -> Unit,
    onDestroyWebView: (WebView) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (LocalInspectionMode.current) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text("WebView - can't be previewed")
        }
    } else {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                WebView(context).apply {
                    onCreateWebView(this)
                    setup(
                        userAgent = userAgent,
                        onPermissionsRequested = onPermissionsRequest,
                        onConsoleMessage = onConsoleMessage,
                    )
                }
            },
            update = { webView ->
                if (url is AsyncData.Success && webView.url != url.data) {
                    webView.loadUrl(url.data)
                }
            },
            onRelease = { webView ->
                onDestroyWebView(webView)
                webView.destroy()
            }
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun WebView.setup(
    userAgent: String,
    onPermissionsRequested: (PermissionRequest) -> Unit,
    onConsoleMessage: (ConsoleMessage) -> Unit,
) {
    layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    with(settings) {
        javaScriptEnabled = true
        allowContentAccess = true
        allowFileAccess = true
        domStorageEnabled = true
        mediaPlaybackRequiresUserGesture = false
        @Suppress("DEPRECATION")
        databaseEnabled = true
        loadsImagesAutomatically = true
        userAgentString = userAgent
    }

    webChromeClient = object : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            onPermissionsRequested(request)
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            onConsoleMessage(consoleMessage)
            return true
        }
    }
}

private fun WebView.addBackHandler(onBackPressed: () -> Unit) {
    addJavascriptInterface(
        JavascriptBackHandlerBridge(callback = onBackPressed),
        "backHandler"
    )
}

private fun WebView.dispatchEscKeyEvent() {
    dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ESCAPE))
    dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ESCAPE))
}

@PreviewsDayNight
@Composable
internal fun CallScreenViewPreview(
    @PreviewParameter(CallScreenStateProvider::class) state: CallScreenState,
) = ElementPreview {
    CallScreenView(
        state = state,
        pipState = aPictureInPictureState(),
        requestPermissions = { _, _ -> },
        onConsoleMessage = {},
    )
}

@PreviewsDayNight
@Composable
internal fun InvalidAudioDeviceDialogPreview() = ElementPreview {
    InvalidAudioDeviceDialog(invalidAudioDeviceReason = InvalidAudioDeviceReason.BT_AUDIO_DEVICE_DISABLED) {}
}

internal class JavascriptBackHandlerBridge(
    private val callback: () -> Unit,
) {
    @JavascriptInterface
    fun onBackPressed() {
        callback()
    }
}
