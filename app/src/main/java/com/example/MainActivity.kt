package com.example

import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.MyApplicationTheme
import org.json.JSONObject

private const val APP_BASE_URL = "file:///android_asset/index.html"
private const val PREFS_NAME = "greasesketch_webview_prefs"
private const val KEY_FORCE_2D = "force_safe_2d"
private const val KEY_NO_BLUR = "disable_blur"
private const val KEY_SOFTWARE_LAYER = "use_software_layer"

class MainActivity : AppCompatActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
    )
    setContent {
      MyApplicationTheme(darkTheme = false, dynamicColor = false) {
        GreaseSketchWebViewScreen(onExitApp = { finish() })
      }
    }
  }
}

private class AndroidBridge(
  private val onRequestExportJson: (filename: String, content: String) -> Unit,
  private val onRequestExportPng: (filename: String, dataUrl: String) -> Unit,
  private val onRequestExportBinary: (filename: String, mimeType: String, base64Data: String) -> Unit,
) {
  @JavascriptInterface
  fun exportJson(filename: String, jsonContent: String) {
    onRequestExportJson(filename, jsonContent)
  }

  @JavascriptInterface
  fun exportPng(filename: String, dataUrl: String) {
    onRequestExportPng(filename, dataUrl)
  }

  @JavascriptInterface
  fun exportBinary(filename: String, mimeType: String, base64Data: String) {
    onRequestExportBinary(filename, mimeType, base64Data)
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GreaseSketchWebViewScreen(onExitApp: () -> Unit) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val prefs = remember(context) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  }

  var forceSafe2D by remember { mutableStateOf(prefs.getBoolean(KEY_FORCE_2D, false)) }
  var disableBlur by remember { mutableStateOf(prefs.getBoolean(KEY_NO_BLUR, false)) }
  var useSoftwareLayer by remember { mutableStateOf(prefs.getBoolean(KEY_SOFTWARE_LAYER, false)) }
  var webViewGeneration by remember { mutableIntStateOf(0) }
  var webViewRef by remember { mutableStateOf<WebView?>(null) }
  var pendingExportJson by remember { mutableStateOf<String?>(null) }
  var pendingExportPngBytes by remember { mutableStateOf<ByteArray?>(null) }
  var pendingExportBinaryBytes by remember { mutableStateOf<ByteArray?>(null) }
  var pendingExportBinaryLabel by remember { mutableStateOf("File") }
  var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
  val mainHandler = remember { Handler(Looper.getMainLooper()) }

  val createJsonLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
      val content = pendingExportJson
      pendingExportJson = null
      if (uri != null && content != null) {
        val result =
          runCatching {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
              stream.write(content.toByteArray(Charsets.UTF_8))
            } ?: error("Unable to open output stream")
          }
        val ok = result.isSuccess
        val msg =
          if (ok) "Project exported as JSON"
          else (result.exceptionOrNull()?.message ?: "Export failed")
        val payload = JSONObject.quote(msg)
        webViewRef?.post {
          webViewRef?.evaluateJavascript(
            "window.onAndroidExportResult && window.onAndroidExportResult($ok, $payload);",
            null,
          )
        }
      } else {
        webViewRef?.post {
          webViewRef?.evaluateJavascript(
            "window.onAndroidExportResult && window.onAndroidExportResult(false, 'Export cancelled');",
            null,
          )
        }
      }
    }

  val createPngLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.CreateDocument("image/png")
    ) { uri ->
      val bytes = pendingExportPngBytes
      pendingExportPngBytes = null
      if (uri != null && bytes != null) {
        val result =
          runCatching {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
              stream.write(bytes)
            } ?: error("Unable to open output stream")
          }
        val ok = result.isSuccess
        val msg =
          if (ok) "Frame exported as PNG"
          else (result.exceptionOrNull()?.message ?: "PNG export failed")
        val payload = JSONObject.quote(msg)
        webViewRef?.post {
          webViewRef?.evaluateJavascript(
            "window.onAndroidExportResult && window.onAndroidExportResult($ok, $payload);",
            null,
          )
        }
      } else {
        webViewRef?.post {
          webViewRef?.evaluateJavascript(
            "window.onAndroidExportResult && window.onAndroidExportResult(false, 'Export cancelled');",
            null,
          )
        }
      }
    }

  val handleBinaryExportUri: (Uri?) -> Unit = { uri ->
    val bytes = pendingExportBinaryBytes
    val label = pendingExportBinaryLabel
    pendingExportBinaryBytes = null
    if (uri != null && bytes != null) {
      val result =
        runCatching {
          context.contentResolver.openOutputStream(uri)?.use { stream ->
            stream.write(bytes)
          } ?: error("Unable to open output stream")
        }
      val ok = result.isSuccess
      val msg =
        if (ok) "Exported $label"
        else (result.exceptionOrNull()?.message ?: "$label export failed")
      val payload = JSONObject.quote(msg)
      webViewRef?.post {
        webViewRef?.evaluateJavascript(
          "window.onAndroidExportResult && window.onAndroidExportResult($ok, $payload);",
          null,
        )
      }
    } else {
      webViewRef?.post {
        webViewRef?.evaluateJavascript(
          "window.onAndroidExportResult && window.onAndroidExportResult(false, 'Export cancelled');",
          null,
        )
      }
    }
  }

  val createWebmLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.CreateDocument("video/webm")
    ) { uri -> handleBinaryExportUri(uri) }

  val createGifLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.CreateDocument("image/gif")
    ) { uri -> handleBinaryExportUri(uri) }

  val createZipLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> handleBinaryExportUri(uri) }

  val openDocumentLauncher =
    rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocument()) { uri ->
      val callback = pendingFileCallback
      pendingFileCallback = null
      if (uri != null) {
        callback?.onReceiveValue(arrayOf(uri))
      } else {
        callback?.onReceiveValue(null)
      }
    }

  BackHandler {
    val webView = webViewRef
    if (webView != null) {
      webView.evaluateJavascript(
        "(function(){ return typeof window.handleAndroidBack === 'function' && window.handleAndroidBack(); })()"
      ) { result ->
        if (result != "true") {
          onExitApp()
        }
      }
    } else {
      onExitApp()
    }
  }

  DisposableEffect(lifecycleOwner, webViewRef, context) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> webViewRef?.onResume()
        Lifecycle.Event.ON_PAUSE -> {
          webViewRef?.evaluateJavascript(
            "window.onAndroidTrimMemory && window.onAndroidTrimMemory(20);",
            null,
          )
          webViewRef?.onPause()
        }
        else -> Unit
      }
    }
    val memCallback =
      object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
          if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            webViewRef?.post {
              webViewRef?.evaluateJavascript(
                "window.onAndroidTrimMemory && window.onAndroidTrimMemory($level);",
                null,
              )
            }
          }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
          webViewRef?.post {
            webViewRef?.evaluateJavascript(
              "window.onAndroidTrimMemory && window.onAndroidTrimMemory(80);",
              null,
            )
          }
        }
      }
    val appCtx = context.applicationContext
    lifecycleOwner.lifecycle.addObserver(observer)
    appCtx.registerComponentCallbacks(memCallback)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      appCtx.unregisterComponentCallbacks(memCallback)
    }
  }

  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(Color.White)
        .windowInsetsPadding(WindowInsets.safeDrawing)
  ) {
    key(webViewGeneration) {
      AndroidView(
        modifier = Modifier.fillMaxSize().testTag("grease_sketch_webview"),
        factory = { ctx ->
          val queryParams = buildList {
            if (forceSafe2D) add("render=2d")
            if (disableBlur) add("noblur=1")
          }
          val entryUrl =
            if (queryParams.isEmpty()) APP_BASE_URL
            else "$APP_BASE_URL?${queryParams.joinToString("&")}"

          var renderCrashHandled = false
          WebView(ctx).apply {
            layoutParams =
              ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
              )
            if (useSoftwareLayer) {
              setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            }
            setBackgroundColor(AndroidColor.WHITE)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            isHapticFeedbackEnabled = false

            settings.apply {
              javaScriptEnabled = true
              domStorageEnabled = true
              allowFileAccess = true
              useWideViewPort = true
              loadWithOverviewMode = false
              setSupportZoom(false)
              builtInZoomControls = false
              displayZoomControls = false
              cacheMode = WebSettings.LOAD_DEFAULT
              mediaPlaybackRequiresUserGesture = false
            }

            addJavascriptInterface(
              AndroidBridge(
                onRequestExportJson = { filename, jsonContent ->
                  post {
                    pendingExportJson = jsonContent
                    createJsonLauncher.launch(filename.ifBlank { "greasesketch-project.json" })
                  }
                },
                onRequestExportPng = { filename, dataUrl ->
                  post {
                    val base64Part = dataUrl.substringAfter("base64,", "")
                    val decoded =
                      runCatching { Base64.decode(base64Part, Base64.DEFAULT) }.getOrNull()
                    if (decoded != null) {
                      pendingExportPngBytes = decoded
                      createPngLauncher.launch(filename.ifBlank { "greasesketch-frame.png" })
                    } else {
                      evaluateJavascript(
                        "window.onAndroidExportResult && window.onAndroidExportResult(false, 'Invalid PNG data');",
                        null,
                      )
                    }
                  }
                },
                onRequestExportBinary = { filename, mimeType, base64Data ->
                  post {
                    val clean = base64Data.substringAfter("base64,", base64Data)
                    val decoded =
                      runCatching { Base64.decode(clean, Base64.DEFAULT) }.getOrNull()
                    if (decoded != null) {
                      pendingExportBinaryBytes = decoded
                      when {
                        mimeType.contains("webm", ignoreCase = true) || filename.endsWith(".webm", true) -> {
                          pendingExportBinaryLabel = "WebM Video"
                          createWebmLauncher.launch(filename.ifBlank { "greasesketch.webm" })
                        }
                        mimeType.contains("gif", ignoreCase = true) || filename.endsWith(".gif", true) -> {
                          pendingExportBinaryLabel = "Animated GIF"
                          createGifLauncher.launch(filename.ifBlank { "greasesketch.gif" })
                        }
                        else -> {
                          pendingExportBinaryLabel = "PNG Sequence ZIP"
                          createZipLauncher.launch(filename.ifBlank { "greasesketch-frames.zip" })
                        }
                      }
                    } else {
                      evaluateJavascript(
                        "window.onAndroidExportResult && window.onAndroidExportResult(false, 'Invalid export data');",
                        null,
                      )
                    }
                  }
                },
              ),
              "AndroidBridge",
            )

            webViewClient =
              object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                  view: WebView?,
                  request: WebResourceRequest?,
                ): Boolean {
                  val url = request?.url?.toString() ?: return false
                  return !url.startsWith("file:///android_asset/")
                }

                override fun onRenderProcessGone(
                  view: WebView?,
                  detail: RenderProcessGoneDetail?,
                ): Boolean {
                  if (renderCrashHandled) return true
                  renderCrashHandled = true
                  val crashed =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                      detail?.didCrash() ?: true
                    } else {
                      true
                    }
                  Log.w("GreaseSketchWeb", "WebView render process gone (didCrash=$crashed); switching to safe fallback")
                  mainHandler.post {
                    if (!forceSafe2D) {
                      forceSafe2D = true
                      prefs.edit().putBoolean(KEY_FORCE_2D, true).apply()
                    } else if (!disableBlur) {
                      disableBlur = true
                      prefs.edit().putBoolean(KEY_NO_BLUR, true).apply()
                    } else if (!useSoftwareLayer) {
                      useSoftwareLayer = true
                      prefs.edit().putBoolean(KEY_SOFTWARE_LAYER, true).apply()
                    }
                    if (webViewGeneration < 4) {
                      webViewGeneration += 1
                    }
                  }
                  return true
                }
              }

            webChromeClient =
              object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                  consoleMessage?.let {
                    Log.d("GreaseSketchWeb", "${it.message()} (${it.sourceId()}:${it.lineNumber()})")
                  }
                  return true
                }

                override fun onShowFileChooser(
                  webView: WebView?,
                  filePathCallback: ValueCallback<Array<Uri>>?,
                  fileChooserParams: FileChooserParams?,
                ): Boolean {
                  pendingFileCallback?.onReceiveValue(null)
                  pendingFileCallback = filePathCallback
                  val accepts = fileChooserParams?.acceptTypes?.joinToString(",")?.lowercase().orEmpty()
                  val mimeTypes =
                    when {
                      accepts.contains("image/") -> arrayOf("image/*")
                      accepts.contains("video/") -> arrayOf("video/*")
                      accepts.contains("audio/") -> arrayOf("audio/*", "audio/mpeg", "audio/wav")
                      else -> arrayOf("application/json", "text/plain", "*/*")
                    }
                  openDocumentLauncher.launch(mimeTypes)
                  return true
                }
              }

            loadUrl(entryUrl)
            post { webViewRef = this }
          }
        },
        onRelease = { webView ->
          if (webViewRef === webView) webViewRef = null
          runCatching {
            webView.stopLoading()
            webView.removeJavascriptInterface("AndroidBridge")
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
          }
        },
      )
    }
  }
}
