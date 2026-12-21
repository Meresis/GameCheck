package com.gamecheck.app

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.gamecheck.app.data.GameDatabaseHelper
import com.gamecheck.app.model.APP_VERSION
import com.gamecheck.app.model.DEFAULT_CATEGORIES
import com.gamecheck.app.model.DEFAULT_STATUSES
import com.gamecheck.app.model.GameItem
import com.gamecheck.app.network.GameMetadataService
import com.gamecheck.app.network.GoogleSheetSyncService
import com.gamecheck.app.sync.PeriodicSyncJobService
import com.gamecheck.app.update.AppUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class MainActivity : ComponentActivity() {

  private lateinit var rootLayout: FrameLayout
  private lateinit var webView: WebView
  private var isFirstResume = true
  private var pageLoaded = false
  private var pendingSharedSyncUrl: String? = null
  private var awaitingExecFromBrowser = false
  private var clipboardSnapshotBeforeBrowser: String = ""
  private var filePathCallback: ValueCallback<Array<Uri>>? = null

  private val openFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    val cb = filePathCallback
    filePathCallback = null
    if (cb != null) {
      if (uri != null) cb.onReceiveValue(arrayOf(uri)) else cb.onReceiveValue(null)
    }
  }

  private val openSyncFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri == null) return@registerForActivityResult
    lifecycleScope.launch(Dispatchers.IO) {
      val fileName = resolveDocumentDisplayName(uri)
      val payload = try {
        val rawText = readTextFromUriCapped(uri, maxBytes = 512 * 1024)
        val extracted = extractSyncUrlFromText(rawText)
        if (extracted != null) {
          JSONObject().apply {
            put("ok", true)
            put("url", extracted)
            put("fileName", fileName)
          }
        } else {
          JSONObject().apply {
            put("ok", false)
            put("fileName", fileName)
            put("error", "Aucun lien /exec ou Google Sheets trouvé dans « $fileName ».")
          }
        }
      } catch (e: Exception) {
        JSONObject().apply {
          put("ok", false)
          put("fileName", fileName)
          put("error", "Impossible de lire « $fileName » : ${e.message ?: "fichier illisible"}")
        }
      }
      val jsArg = payload.toString()
      withContext(Dispatchers.Main) {
        if (::webView.isInitialized) {
          webView.evaluateJavascript(
            "if(typeof window.onAndroidSyncFilePicked === 'function'){ window.onAndroidSyncFilePicked($jsArg); }",
            null
          )
        }
      }
    }
  }

  private fun resolveDocumentDisplayName(uri: Uri): String {
    try {
      contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
          val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (idx >= 0) {
            val name = cursor.getString(idx)?.trim()
            if (!name.isNullOrEmpty()) return name
          }
        }
      }
    } catch (_: Exception) {}
    return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "fichier" } ?: "fichier"
  }

  private fun readTextFromUriCapped(uri: Uri, maxBytes: Int): String {
    val stream = contentResolver.openInputStream(uri)
      ?: throw IllegalStateException("Flux de lecture indisponible")
    stream.use { input ->
      val buf = ByteArray(8192)
      val out = java.io.ByteArrayOutputStream()
      var total = 0
      while (total < maxBytes) {
        val toRead = minOf(buf.size, maxBytes - total)
        val read = input.read(buf, 0, toRead)
        if (read <= 0) break
        out.write(buf, 0, read)
        total += read
      }
      return out.toString(Charsets.UTF_8.name())
    }
  }

  private fun extractSyncUrlFromText(raw: String): String? {
    if (raw.isBlank()) return null
    val normalized = raw.replace("\\/", "/")
    val execRegex = Regex("""https://script\.google\.com/macros/s/[A-Za-z0-9_-]+/exec(?:\?[^\s"'<>)\]]*)?""", RegexOption.IGNORE_CASE)
    val sheetRegex = Regex("""https://docs\.google\.com/spreadsheets/d/[A-Za-z0-9_-]{10,}[^\s"'<>)\]]*""", RegexOption.IGNORE_CASE)
    val match = execRegex.find(normalized) ?: sheetRegex.find(normalized) ?: return null
    return match.value.trimEnd('.', ',', ';', ')', ']', '"', '\'', '>')
  }

  private fun handleIncomingIntent(intent: Intent?) {
    if (intent == null) return
    val rawText = when (intent.action) {
      Intent.ACTION_SEND -> if (intent.type?.startsWith("text/") == true) intent.getStringExtra(Intent.EXTRA_TEXT) else null
      Intent.ACTION_VIEW -> intent.dataString
      else -> null
    } ?: return
    val extracted = extractSyncUrlFromText(rawText) ?: return
    if (pageLoaded && ::webView.isInitialized) {
      val safeUrl = JSONObject.quote(extracted)
      runOnUiThread {
        webView.evaluateJavascript(
          "if(typeof window.onAndroidSharedSyncUrl === 'function'){ window.onAndroidSharedSyncUrl($safeUrl); }",
          null
        )
      }
    } else {
      pendingSharedSyncUrl = extracted
    }
  }

  private fun readClipboardSafe(): String {
    return try {
      val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
      val clip = cm?.primaryClip
      if (clip != null && clip.itemCount > 0) {
        clip.getItemAt(0).coerceToText(this)?.toString()?.trim() ?: ""
      } else {
        ""
      }
    } catch (_: Exception) {
      ""
    }
  }

  private fun openUrlInCustomTabOrBrowser(url: String) {
    val uri = Uri.parse(url)
    try {
      val customTabIntent = Intent(Intent.ACTION_VIEW, uri).apply {
        val extras = Bundle().apply {
          putBinder("android.support.customtabs.extra.SESSION", null)
        }
        putExtras(extras)
        putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", Color.parseColor("#0f1424"))
        putExtra("android.support.customtabs.extra.SHOW_TITLE", true)
        putExtra("android.support.customtabs.extra.SHARE_STATE", 1)
      }
      startActivity(customTabIntent)
    } catch (_: Exception) {
      try {
        startActivity(Intent(Intent.ACTION_VIEW, uri))
      } catch (_: Exception) {}
    }
  }

  private fun isSystemNightMode(config: Configuration = resources.configuration): Boolean {
    return (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
  }

  private fun applySystemBarAppearance(isDark: Boolean) {
    val bgColor = if (isDark) Color.parseColor("#060913") else Color.parseColor("#F1F5F9")
    if (::rootLayout.isInitialized) rootLayout.setBackgroundColor(bgColor)
    if (::webView.isInitialized) webView.setBackgroundColor(bgColor)
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    controller.isAppearanceLightStatusBars = !isDark
    controller.isAppearanceLightNavigationBars = !isDark
  }

  private fun applyFontScale(config: Configuration = resources.configuration) {
    if (!::webView.isInitialized) return
    val zoom = (config.fontScale * 100f).toInt().coerceIn(85, 200)
    webView.settings.textZoom = zoom
  }

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)

    // Nettoyer d'éventuels anciens APK OTA en cache
    lifecycleScope.launch(Dispatchers.IO) {
      AppUpdateManager.cleanupOldApks(this@MainActivity)
    }

    // Planifier la synchronisation périodique 24h en tâche de fond si une URL est configurée
    val hasUrl = GoogleSheetSyncService.getSavedUrl(this).isNotBlank()
    PeriodicSyncJobService.scheduleOrCancel24hSync(this, hasUrl)

    rootLayout = FrameLayout(this).apply {
      setBackgroundColor(Color.parseColor("#060913"))
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
      )
    }

    ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { view, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
      view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
      WindowInsetsCompat.CONSUMED
    }

    webView = WebView(this).apply {
      setBackgroundColor(Color.parseColor("#060913"))
      isVerticalScrollBarEnabled = false
      isHorizontalScrollBarEnabled = false
      overScrollMode = WebView.OVER_SCROLL_NEVER
      layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT
      )

      settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = true
        allowContentAccess = true
        @Suppress("DEPRECATION")
        allowUniversalAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        allowFileAccessFromFileURLs = false
        useWideViewPort = true
        loadWithOverviewMode = true
        builtInZoomControls = false
        displayZoomControls = false
        setSupportZoom(true)
        textZoom = (resources.configuration.fontScale * 100f).toInt().coerceIn(85, 200)
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        cacheMode = WebSettings.LOAD_DEFAULT
      }

      val cookieManager = CookieManager.getInstance()
      cookieManager.setAcceptCookie(true)
      cookieManager.setAcceptThirdPartyCookies(this, true)

      addJavascriptInterface(AndroidWebBridge(this@MainActivity), "AndroidBridge")

      webChromeClient = object : WebChromeClient() {
        override fun onShowFileChooser(
          webView: WebView?,
          filePathCallback: ValueCallback<Array<Uri>>?,
          fileChooserParams: FileChooserParams?
        ): Boolean {
          this@MainActivity.filePathCallback?.onReceiveValue(null)
          this@MainActivity.filePathCallback = filePathCallback
          return try {
            openFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            true
          } catch (_: Exception) {
            this@MainActivity.filePathCallback = null
            false
          }
        }
      }

      webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
          super.onPageFinished(view, url)
          pageLoaded = true
          val pending = pendingSharedSyncUrl
          if (!pending.isNullOrBlank()) {
            pendingSharedSyncUrl = null
            val safeUrl = JSONObject.quote(pending)
            view?.evaluateJavascript(
              "if(typeof window.onAndroidSharedSyncUrl === 'function'){ window.onAndroidSharedSyncUrl($safeUrl); }",
              null
            )
          }
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
          val targetUrl = request?.url?.toString() ?: return false
          if (targetUrl.startsWith("file://")) return false
          return try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
            true
          } catch (_: Exception) {
            false
          }
        }
      }
    }

    rootLayout.addView(webView)
    setContentView(rootLayout)
    applySystemBarAppearance(isSystemNightMode())
    handleIncomingIntent(intent)

    // Charger l'application Web exacte (Index.html) embarquée dans l'APK
    webView.loadUrl("file:///android_asset/index.html")

    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        webView.evaluateJavascript("(typeof window.handleAndroidBack === 'function') ? window.handleAndroidBack() : false") { result ->
          if (result == "true") return@evaluateJavascript
          if (webView.canGoBack()) {
            webView.goBack()
          } else {
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
          }
        }
      }
    })
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIncomingIntent(intent)
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    applyFontScale(newConfig)
    val dark = isSystemNightMode(newConfig)
    if (::webView.isInitialized) {
      webView.evaluateJavascript(
        "if(typeof window.onAndroidSystemThemeChanged === 'function'){ window.onAndroidSystemThemeChanged(${if (dark) "true" else "false"}); }",
        null
      )
    }
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus && awaitingExecFromBrowser && ::webView.isInitialized) {
      awaitingExecFromBrowser = false
      val previousClip = clipboardSnapshotBeforeBrowser
      webView.postDelayed({
        val currentClip = readClipboardSafe()
        val extracted = extractSyncUrlFromText(currentClip)
        if (extracted != null) {
          val activeUrl = GoogleSheetSyncService.getSavedUrl(this@MainActivity).trim()
          val clipChanged = currentClip != previousClip
          if (clipChanged || !extracted.equals(activeUrl, ignoreCase = true)) {
            val safeUrl = JSONObject.quote(extracted)
            webView.evaluateJavascript(
              "if(typeof window.onAndroidExecAutoCaptured === 'function'){ window.onAndroidExecAutoCaptured($safeUrl); }",
              null
            )
          }
        }
      }, 220L)
    }
  }

  override fun onResume() {
    super.onResume()
    if (isFirstResume) {
      isFirstResume = false
    } else if (::webView.isInitialized) {
      webView.evaluateJavascript("if(typeof window.onAndroidAppResume === 'function'){ window.onAndroidAppResume(); }", null)
    }
  }

  private fun gamesListToJsonArray(games: List<GameItem>): JSONArray {
    val arr = JSONArray()
    for (g in games) {
      arr.put(gameToJsonObject(g))
    }
    return arr
  }

  private fun gameToJsonObject(g: GameItem): JSONObject {
    return JSONObject().apply {
      put("id", g.id)
      put("title", g.title)
      put("category", g.category)
      put("status", g.status)
      put("coverUrl", g.coverUrl)
      put("synopsis", g.synopsis)
      put("releaseYear", g.releaseYear)
      put("platforms", g.platforms)
      put("rating", g.rating)
      put("notes", g.notes)
      put("createdAt", g.createdAt)
      put("updatedAt", g.updatedAt)
      put("completedAt", g.completedAt)
    }
  }

  private fun notifyWebOtaState(stateObj: JSONObject) {
    val jsArg = stateObj.toString()
    runOnUiThread {
      if (::webView.isInitialized) {
        webView.evaluateJavascript(
          "if(typeof window.onAndroidOtaStateChanged === 'function'){ window.onAndroidOtaStateChanged($jsArg); }",
          null
        )
      }
    }
  }

  private fun notifyWebSyncCompleted(
    success: Boolean,
    message: String,
    hasChanges: Boolean,
    mode: String
  ) {
    val db = GameDatabaseHelper.getInstance(this)
    val games = db.getAllGames()
    val categories = GoogleSheetSyncService.getCategories(this)

    val resultObj = JSONObject().apply {
      put("success", success)
      put("message", message)
      put("hasChanges", hasChanges)
      put("mode", mode)
      put("games", gamesListToJsonArray(games))
      val catArr = JSONArray()
      categories.forEach { catArr.put(it) }
      put("categories", catArr)
    }

    val jsArg = resultObj.toString()
    runOnUiThread {
      webView.evaluateJavascript(
        "if(typeof window.onAndroidSyncCompleted === 'function'){ window.onAndroidSyncCompleted($jsArg); }",
        null
      )
    }
  }

  inner class AndroidWebBridge(private val context: Context) {

    private val db = GameDatabaseHelper.getInstance(context)

    @JavascriptInterface
    fun getInitialLocalPayloadJson(): String {
      val games = db.getAllGames()
      val categories = GoogleSheetSyncService.getCategories(context)
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)

      return JSONObject().apply {
        put("games", gamesListToJsonArray(games))
        val catArr = JSONArray()
        categories.forEach { catArr.put(it) }
        put("categories", catArr)
        put("savedUrl", savedUrl)
      }.toString()
    }

    @JavascriptInterface
    fun getClipboardText(): String {
      return try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cm?.primaryClip
        if (clip != null && clip.itemCount > 0) {
          clip.getItemAt(0).coerceToText(context)?.toString()?.trim() ?: ""
        } else {
          ""
        }
      } catch (_: Exception) {
        ""
      }
    }

    @JavascriptInterface
    fun pickSyncUrlFile() {
      runOnUiThread {
        try {
          openSyncFileLauncher.launch(arrayOf("*/*"))
        } catch (e: Exception) {
          val errPayload = JSONObject().apply {
            put("ok", false)
            put("error", "Impossible d'ouvrir le sélecteur de fichiers : ${e.message ?: "indisponible"}")
          }.toString()
          if (::webView.isInitialized) {
            webView.evaluateJavascript(
              "if(typeof window.onAndroidSyncFilePicked === 'function'){ window.onAndroidSyncFilePicked($errPayload); }",
              null
            )
          }
        }
      }
    }

    @JavascriptInterface
    fun consumePendingSharedSyncUrl(): String {
      val url = pendingSharedSyncUrl ?: ""
      pendingSharedSyncUrl = null
      return url
    }

    @JavascriptInterface
    fun openAppsScriptProjectsInBrowser() {
      runOnUiThread {
        clipboardSnapshotBeforeBrowser = readClipboardSafe()
        awaitingExecFromBrowser = true
        openUrlInCustomTabOrBrowser("https://script.google.com/home/my")
      }
    }

    @JavascriptInterface
    fun getSavedExecProfilesJson(): String {
      return GoogleSheetSyncService.getSavedExecProfilesJson(context)
    }

    @JavascriptInterface
    fun saveExecProfile(url: String, label: String): String {
      return GoogleSheetSyncService.upsertSavedExecProfile(context, url, label)
    }

    @JavascriptInterface
    fun deleteExecProfile(url: String): String {
      return GoogleSheetSyncService.deleteSavedExecProfile(context, url)
    }

    @JavascriptInterface
    fun isSystemDarkMode(): Boolean {
      return isSystemNightMode()
    }

    @JavascriptInterface
    fun setNativeSystemBarTheme(isDark: Boolean) {
      runOnUiThread {
        applySystemBarAppearance(isDark)
      }
    }

    @JavascriptInterface
    fun updateRatingAndSync(gameId: String, newRating: Int) {
      val clamped = newRating.coerceIn(0, 5)
      val existing = db.getAllGames().find { it.id == gameId } ?: return
      db.upsertGame(existing.copy(rating = clamped, updatedAt = GameDatabaseHelper.nowIso()), markDirty = true)
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
      if (savedUrl.isNotBlank()) {
        lifecycleScope.launch {
          val res = GoogleSheetSyncService.performSync(context, savedUrl, mode = "PUSH_CHANGE")
          notifyWebSyncCompleted(res.success, res.message, res.hasChanges, "PUSH_CHANGE")
        }
      } else {
        notifyWebSyncCompleted(true, "", false, "LOCAL_ONLY")
      }
    }

    @JavascriptInterface
    fun getAppUpdateMetaJson(): String {
      return JSONObject().apply {
        put("currentVersion", APP_VERSION)
        put("availableVersion", AppUpdateManager.getSavedAvailableVersion(context))
      }.toString()
    }

    @JavascriptInterface
    fun checkForAppUpdate(isManual: Boolean) {
      if (isManual) {
        notifyWebOtaState(JSONObject().put("status", "checking"))
      }
      lifecycleScope.launch {
        val result = AppUpdateManager.checkForUpdates(context, isManual)
        if (result.optString("status") != "skipped") {
          notifyWebOtaState(result)
        }
      }
    }

    @JavascriptInterface
    fun openUpdateInBrowser(downloadUrl: String): Boolean {
      val ok = AppUpdateManager.openReleaseInBrowser(context, downloadUrl)
      if (!ok) {
        notifyWebOtaState(
          JSONObject()
            .put("status", "error")
            .put("message", "Lien de téléchargement GitHub non autorisé ou navigateur indisponible.")
        )
      }
      return ok
    }

    @JavascriptInterface
    fun postponeAppUpdate(version: String) {
      AppUpdateManager.postponeUpdate(context, version)
      notifyWebOtaState(JSONObject().put("status", "idle"))
    }

    @JavascriptInterface
    fun getSyncMetaJson(): String {
      return JSONObject().apply {
        put("savedUrl", GoogleSheetSyncService.getSavedUrl(context))
        put("lastSyncFormatted", GoogleSheetSyncService.getLastSyncFormatted(context))
        put("lastSyncStatus", GoogleSheetSyncService.getLastSyncStatus(context))
      }.toString()
    }

    @JavascriptInterface
    fun renameCategoryAndSync(oldName: String, newName: String) {
      val cleanOld = oldName.trim()
      val cleanNew = newName.trim()
      if (cleanOld.isEmpty() || cleanNew.isEmpty() || cleanOld == cleanNew) return

      db.renameCategory(cleanOld, cleanNew)
      val cats = GoogleSheetSyncService.getCategories(context).map {
        if (it.equals(cleanOld, ignoreCase = true)) cleanNew else it
      }.distinct()
      GoogleSheetSyncService.saveCategories(context, cats)

      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
      if (savedUrl.isNotBlank()) {
        lifecycleScope.launch {
          GoogleSheetSyncService.pushCategoriesToRemote(context, cats)
          val res = GoogleSheetSyncService.pushRenameCategoryToRemote(context, cleanOld, cleanNew)
          notifyWebSyncCompleted(res.success, res.message, res.hasChanges, res.mode)
        }
      } else {
        notifyWebSyncCompleted(true, "", false, "LOCAL_ONLY")
      }
    }

    @JavascriptInterface
    fun saveCategories(categoriesJson: String) {
      try {
        val arr = JSONArray(categoriesJson)
        val list = mutableListOf<String>()
        for (i in 0 until arr.length()) {
          val cat = arr.optString(i, "").trim()
          if (cat.isNotEmpty()) list.add(cat)
        }
        if (list.isNotEmpty()) {
          GoogleSheetSyncService.saveCategories(context, list)
          if (GoogleSheetSyncService.getSavedUrl(context).isNotBlank()) {
            lifecycleScope.launch {
              GoogleSheetSyncService.pushCategoriesToRemote(context, list)
            }
          }
        }
      } catch (_: Exception) {}
    }

    /**
     * Exporte un fichier (JSON ou CSV) directement dans le dossier Téléchargements (Downloads)
     * via MediaStore (API 29+) ou stockage public (API 24-28), avec option de partage Android.
     */
    @JavascriptInterface
    fun exportFileToDownloads(filename: String, mimeType: String, content: String, openShare: Boolean): String {
      return try {
        val safeName = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        var savedUri: Uri? = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          val resolver = context.contentResolver
          val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
          }
          val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Impossible de créer le fichier dans Téléchargements.")
          resolver.openOutputStream(uri)?.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
          } ?: throw IllegalStateException("Flux d'écriture indisponible.")
          values.clear()
          values.put(MediaStore.Downloads.IS_PENDING, 0)
          resolver.update(uri, values, null, null)
          savedUri = uri
        } else {
          @Suppress("DEPRECATION")
          val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
          if (!dir.exists()) dir.mkdirs()
          val outFile = File(dir, safeName)
          FileOutputStream(outFile).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
          }
          savedUri = Uri.fromFile(outFile)
        }

        if (openShare && savedUri != null) {
          runOnUiThread {
            try {
              val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, savedUri)
                putExtra(Intent.EXTRA_SUBJECT, safeName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
              }
              startActivity(Intent.createChooser(shareIntent, "Partager $safeName"))
            } catch (_: Exception) {}
          }
        }

        JSONObject().apply {
          put("ok", true)
          put("filename", safeName)
          put("uri", savedUri?.toString() ?: "")
        }.toString()
      } catch (e: Exception) {
        JSONObject().apply {
          put("ok", false)
          put("error", e.message ?: "Échec de l'export.")
        }.toString()
      }
    }

    @JavascriptInterface
    fun triggerAutoSyncOnOpen() {
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
      if (savedUrl.isBlank()) {
        notifyWebSyncCompleted(false, "", false, "LOCAL_ONLY")
        return
      }
      lifecycleScope.launch {
        val res = GoogleSheetSyncService.performSync(context, savedUrl, mode = "AUTO_OPEN")
        notifyWebSyncCompleted(res.success, res.message, res.hasChanges, "AUTO_OPEN")
      }
    }

    @JavascriptInterface
    fun saveUrlAndRunSync(url: String, mode: String) {
      val cleanUrl = url.trim()
      val err = GoogleSheetSyncService.validateSyncUrl(cleanUrl)
      if (err != null) {
        notifyWebSyncCompleted(false, err, false, mode)
        return
      }
      GoogleSheetSyncService.saveUrl(context, cleanUrl)
      PeriodicSyncJobService.scheduleOrCancel24hSync(context, cleanUrl.isNotBlank())

      lifecycleScope.launch {
        val res = GoogleSheetSyncService.performSync(context, cleanUrl, mode = mode)
        notifyWebSyncCompleted(res.success, res.message, res.hasChanges, mode)
      }
    }

    /**
     * Enregistrement NON-BLOQUANT (sans runBlocking) :
     * 1. Enregistre immédiatement dans SQLite avec le titre exact saisi par l'utilisateur.
     * 2. Enrichit les métadonnées manquantes en tâche de fond (sans écraser le titre si pertinence < 85).
     * 3. Synchronise ensuite avec Google Sheets si une URL est configurée.
     */
    @JavascriptInterface
    fun upsertGameAndSync(payloadJson: String): String {
      val obj = JSONObject(payloadJson)
      val rawId = obj.optString("id", "").trim()
      val userTitle = obj.optString("title", "").trim()
      val category = obj.optString("category", DEFAULT_CATEGORIES[0]).ifBlank { DEFAULT_CATEGORIES[0] }
      val status = obj.optString("status", DEFAULT_STATUSES[0]).ifBlank { DEFAULT_STATUSES[0] }
      val coverUrl = obj.optString("coverUrl", "").trim()
      val synopsis = obj.optString("synopsis", "").trim()
      val releaseYear = obj.optString("releaseYear", "").trim().ifBlank { "N/A" }
      val platforms = obj.optString("platforms", "").trim().ifBlank { "Non spécifié" }
      val rating = obj.optInt("rating", 0).coerceIn(0, 5)
      val notes = obj.optString("notes", "").trim()

      val now = GameDatabaseHelper.nowIso()
      val existing = if (rawId.isNotEmpty()) db.getAllGames().find { it.id == rawId } else null
      val incomingCompletedAt = obj.optString("completedAt", "").trim()
      val finalCompletedAt = if (status == "Terminé") {
        incomingCompletedAt.ifBlank { existing?.completedAt?.ifBlank { now } ?: now }
      } else {
        ""
      }
      val finalGame = GameItem(
        id = rawId.ifBlank { UUID.randomUUID().toString() },
        title = userTitle,
        category = category,
        status = status,
        coverUrl = coverUrl,
        synopsis = synopsis,
        releaseYear = releaseYear,
        platforms = platforms,
        rating = rating,
        notes = notes,
        createdAt = existing?.createdAt?.ifBlank { now } ?: now,
        updatedAt = now,
        completedAt = finalCompletedAt,
        dirty = true
      )

      db.upsertGame(finalGame, markDirty = true)

      // Persister localement toute nouvelle catégorie immédiatement
      val cats = GoogleSheetSyncService.getCategories(context).toMutableList()
      if (category.isNotBlank() && cats.none { it.equals(category, ignoreCase = true) }) {
        cats.add(category)
        GoogleSheetSyncService.saveCategories(context, cats)
      }

      val needsEnrich = coverUrl.isEmpty() || coverUrl.contains("placehold.co") || synopsis.isEmpty()
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)

      lifecycleScope.launch {
        var current = finalGame
        if (needsEnrich && userTitle.isNotBlank()) {
          try {
            val best = withContext(Dispatchers.IO) {
              GameMetadataService.searchCandidates(userTitle).firstOrNull()
            }
            if (best != null) {
              val sim = GameMetadataService.computeTitleSimilarity(userTitle, best.title)
              if (sim >= 55) {
                val safeTitle = if (sim >= 85 && best.title.isNotBlank()) best.title else current.title
                val enrichedGame = current.copy(
                  title = safeTitle,
                  coverUrl = if (current.coverUrl.isEmpty() || current.coverUrl.contains("placehold.co")) best.coverUrl else current.coverUrl,
                  synopsis = if (current.synopsis.isEmpty()) best.synopsis else current.synopsis,
                  releaseYear = if (current.releaseYear == "N/A" && best.releaseYear.isNotBlank()) best.releaseYear else current.releaseYear,
                  platforms = if (current.platforms == "Non spécifié" && best.platforms.isNotBlank()) best.platforms else current.platforms,
                  updatedAt = GameDatabaseHelper.nowIso()
                )
                db.upsertGame(enrichedGame, markDirty = true)
                current = enrichedGame
              }
            }
          } catch (_: Exception) {}
        }

        if (savedUrl.isNotBlank()) {
          val res = GoogleSheetSyncService.performSync(context, savedUrl, mode = "PUSH_CHANGE")
          notifyWebSyncCompleted(res.success, res.message, res.hasChanges, "PUSH_CHANGE")
        } else if (current != finalGame) {
          notifyWebSyncCompleted(true, "", true, "LOCAL_ENRICHED")
        } else {
          notifyWebSyncCompleted(true, "", false, "LOCAL_ONLY")
        }
      }

      return gameToJsonObject(finalGame).toString()
    }

    @JavascriptInterface
    fun updateStatusAndSync(gameId: String, newStatus: String) {
      db.updateStatus(gameId, newStatus)
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
      if (savedUrl.isNotBlank()) {
        lifecycleScope.launch {
          val res = GoogleSheetSyncService.performSync(context, savedUrl, mode = "PUSH_CHANGE")
          notifyWebSyncCompleted(res.success, res.message, res.hasChanges, "PUSH_CHANGE")
        }
      } else {
        notifyWebSyncCompleted(true, "", false, "LOCAL_ONLY")
      }
    }

    @JavascriptInterface
    fun deleteGameAndSync(gameId: String) {
      db.deleteGame(gameId, recordDeletionForSync = true)
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
      if (savedUrl.isNotBlank()) {
        lifecycleScope.launch {
          val res = GoogleSheetSyncService.performSync(context, savedUrl, mode = "PUSH_CHANGE")
          notifyWebSyncCompleted(res.success, res.message, res.hasChanges, "PUSH_CHANGE")
        }
      } else {
        notifyWebSyncCompleted(true, "", false, "LOCAL_ONLY")
      }
    }

    @JavascriptInterface
    fun batchUpdateAndSync(payloadJson: String) {
      try {
        val obj = JSONObject(payloadJson)
        val mode = obj.optString("mode", "")
        val idsArr = obj.optJSONArray("ids") ?: return
        val ids = mutableListOf<String>()
        for (i in 0 until idsArr.length()) {
          val id = idsArr.optString(i, "").trim()
          if (id.isNotEmpty()) ids.add(id)
        }
        if (ids.isEmpty()) return

        val targetStatus = obj.optString("status", "").trim()
        val targetCategory = obj.optString("category", "").trim()

        if (mode == "delete") {
          ids.forEach { db.deleteGame(it, recordDeletionForSync = true) }
        } else if (mode == "status" && targetStatus.isNotEmpty()) {
          ids.forEach { db.updateStatus(it, targetStatus) }
        } else if (mode == "category" && targetCategory.isNotEmpty()) {
          val all = db.getAllGames().associateBy { it.id }
          ids.forEach { id ->
            all[id]?.let { db.upsertGame(it.copy(category = targetCategory, updatedAt = GameDatabaseHelper.nowIso()), markDirty = true) }
          }
        }

        val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
        if (savedUrl.isNotBlank()) {
          lifecycleScope.launch {
            val res = GoogleSheetSyncService.pushBatchToRemote(
              context,
              mode,
              ids,
              status = targetStatus.ifEmpty { null },
              category = targetCategory.ifEmpty { null }
            )
            notifyWebSyncCompleted(res.success, res.message, res.hasChanges, res.mode)
          }
        } else {
          notifyWebSyncCompleted(true, "", false, "LOCAL_ONLY")
        }
      } catch (_: Exception) {}
    }

    @JavascriptInterface
    fun searchCandidatesAsync(query: String) {
      lifecycleScope.launch {
        val candidates = withContext(Dispatchers.IO) {
          GameMetadataService.searchCandidates(query)
        }
        val arr = JSONArray()
        for (c in candidates) {
          arr.put(
            JSONObject().apply {
              put("matchedTitle", c.title)
              put("coverUrl", c.coverUrl)
              put("synopsis", c.synopsis)
              put("releaseYear", c.releaseYear)
              put("platforms", c.platforms)
              put("source", c.source)
            }
          )
        }
        val arrStr = arr.toString()
        val qSafe = JSONObject.quote(query)
        runOnUiThread {
          webView.evaluateJavascript(
            "if(typeof window.onAndroidCandidatesFound === 'function'){ window.onAndroidCandidatesFound($arrStr, $qSafe); }",
            null
          )
        }
      }
    }
  }
}
