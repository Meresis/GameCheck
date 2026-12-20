package com.gamecheck.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.gamecheck.app.data.GameDatabaseHelper
import com.gamecheck.app.model.DEFAULT_CATEGORIES
import com.gamecheck.app.model.DEFAULT_STATUSES
import com.gamecheck.app.model.GameItem
import com.gamecheck.app.network.GameMetadataService
import com.gamecheck.app.network.GoogleSheetSyncService
import com.gamecheck.app.sync.PeriodicSyncJobService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class MainActivity : ComponentActivity() {

  private lateinit var webView: WebView
  private var isFirstResume = true

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    @Suppress("DEPRECATION")
    window.statusBarColor = Color.parseColor("#060913")
    @Suppress("DEPRECATION")
    window.navigationBarColor = Color.parseColor("#060913")

    // Planifier la synchronisation périodique 24h en tâche de fond si une URL est configurée
    val hasUrl = GoogleSheetSyncService.getSavedUrl(this).isNotBlank()
    PeriodicSyncJobService.scheduleOrCancel24hSync(this, hasUrl)

    val rootLayout = FrameLayout(this).apply {
      setBackgroundColor(Color.parseColor("#060913"))
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
      )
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
        allowUniversalAccessFromFileURLs = true
        @Suppress("DEPRECATION")
        allowFileAccessFromFileURLs = true
        useWideViewPort = true
        loadWithOverviewMode = true
        builtInZoomControls = false
        displayZoomControls = false
        setSupportZoom(false)
        textZoom = 100
        mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        cacheMode = WebSettings.LOAD_DEFAULT
      }

      val cookieManager = CookieManager.getInstance()
      cookieManager.setAcceptCookie(true)
      cookieManager.setAcceptThirdPartyCookies(this, true)

      addJavascriptInterface(AndroidWebBridge(this@MainActivity), "AndroidBridge")

      webChromeClient = WebChromeClient()
      webViewClient = object : WebViewClient() {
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

  override fun onResume() {
    super.onResume()
    // À chaque réouverture / retour sur l'application Android, vérifier le Google Sheet et synchroniser automatiquement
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
    fun getSyncMetaJson(): String {
      return JSONObject().apply {
        put("savedUrl", GoogleSheetSyncService.getSavedUrl(context))
        put("lastSyncFormatted", GoogleSheetSyncService.getLastSyncFormatted(context))
        put("lastSyncStatus", GoogleSheetSyncService.getLastSyncStatus(context))
      }.toString()
    }

    /**
     * Déclenche une vérification et synchronisation automatique avec le Google Sheet
     * à chaque ouverture de l'application Android.
     */
    @JavascriptInterface
    fun triggerAutoSyncOnOpen() {
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
      if (savedUrl.isBlank()) {
        notifyWebSyncCompleted(false, "", false, "AUTO_OPEN")
        return
      }
      lifecycleScope.launch {
        val res = GoogleSheetSyncService.performSync(context, savedUrl, mode = "AUTO_OPEN")
        notifyWebSyncCompleted(res.success, res.message, res.hasChanges, "AUTO_OPEN")
      }
    }

    /**
     * Enregistre le lien de l'application Web (/exec) ou du Google Sheet depuis la fenêtre Paramètres
     * et lance immédiatement la synchronisation.
     */
    @JavascriptInterface
    fun saveUrlAndRunSync(url: String, mode: String) {
      val cleanUrl = url.trim()
      GoogleSheetSyncService.saveUrl(context, cleanUrl)
      PeriodicSyncJobService.scheduleOrCancel24hSync(context, cleanUrl.isNotBlank())

      lifecycleScope.launch {
        val res = GoogleSheetSyncService.performSync(context, cleanUrl, mode = mode)
        notifyWebSyncCompleted(res.success, res.message, res.hasChanges, mode)
      }
    }

    /**
     * À chaque ajout ou modification d'un jeu dans l'application Android :
     * 1. Enregistre immédiatement dans la base SQLite interne (avec enrichissement auto si besoin).
     * 2. Lance immédiatement une synchronisation avec le Google Sheet pour mettre à jour l'application Web.
     */
    @JavascriptInterface
    fun upsertGameAndSync(payloadJson: String): String {
      val obj = JSONObject(payloadJson)
      val rawId = obj.optString("id", "").trim()
      var title = obj.optString("title", "").trim()
      val category = obj.optString("category", DEFAULT_CATEGORIES[0]).ifBlank { DEFAULT_CATEGORIES[0] }
      val status = obj.optString("status", DEFAULT_STATUSES[0]).ifBlank { DEFAULT_STATUSES[0] }
      var coverUrl = obj.optString("coverUrl", "").trim()
      var synopsis = obj.optString("synopsis", "").trim()
      var releaseYear = obj.optString("releaseYear", "").trim().ifBlank { "N/A" }
      var platforms = obj.optString("platforms", "").trim().ifBlank { "Non spécifié" }
      val rating = obj.optInt("rating", 0).coerceIn(0, 5)
      val notes = obj.optString("notes", "").trim()

      // Si pas de jaquette pré-remplie, enrichir automatiquement
      if (coverUrl.isEmpty() || coverUrl.contains("placehold.co")) {
        try {
          val best = runBlocking(Dispatchers.IO) {
            GameMetadataService.searchCandidates(title).firstOrNull()
          }
          if (best != null) {
            title = best.title.ifBlank { title }
            if (coverUrl.isEmpty() || coverUrl.contains("placehold.co")) coverUrl = best.coverUrl
            if (synopsis.isEmpty()) synopsis = best.synopsis
            if (releaseYear == "N/A" && best.releaseYear.isNotBlank()) releaseYear = best.releaseYear
            if (platforms == "Non spécifié" && best.platforms.isNotBlank()) platforms = best.platforms
          }
        } catch (_: Exception) {}
      }

      val now = GameDatabaseHelper.nowIso()
      val existing = if (rawId.isNotEmpty()) db.getAllGames().find { it.id == rawId } else null
      val finalGame = GameItem(
        id = rawId.ifBlank { UUID.randomUUID().toString() },
        title = title,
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
        dirty = true
      )

      db.upsertGame(finalGame, markDirty = true)

      // Synchroniser immédiatement avec le Google Sheet en tâche de fond
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
      if (savedUrl.isNotBlank()) {
        lifecycleScope.launch {
          val res = GoogleSheetSyncService.performSync(context, savedUrl, mode = "PUSH_CHANGE")
          notifyWebSyncCompleted(res.success, res.message, res.hasChanges, "PUSH_CHANGE")
        }
      }

      return gameToJsonObject(finalGame).toString()
    }

    /**
     * À chaque changement de statut / case cochée dans l'application Android :
     * 1. Met à jour la base SQLite interne.
     * 2. Synchronise immédiatement avec le Google Sheet.
     */
    @JavascriptInterface
    fun updateStatusAndSync(gameId: String, newStatus: String) {
      db.updateStatus(gameId, newStatus)
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
      if (savedUrl.isNotBlank()) {
        lifecycleScope.launch {
          val res = GoogleSheetSyncService.performSync(context, savedUrl, mode = "PUSH_CHANGE")
          notifyWebSyncCompleted(res.success, res.message, res.hasChanges, "PUSH_CHANGE")
        }
      }
    }

    /**
     * À chaque suppression d'un jeu dans l'application Android :
     * 1. Supprime de la base SQLite interne.
     * 2. Synchronise immédiatement avec le Google Sheet.
     */
    @JavascriptInterface
    fun deleteGameAndSync(gameId: String) {
      db.deleteGame(gameId, recordDeletionForSync = true)
      val savedUrl = GoogleSheetSyncService.getSavedUrl(context)
      if (savedUrl.isNotBlank()) {
        lifecycleScope.launch {
          val res = GoogleSheetSyncService.performSync(context, savedUrl, mode = "PUSH_CHANGE")
          notifyWebSyncCompleted(res.success, res.message, res.hasChanges, "PUSH_CHANGE")
        }
      }
    }

    /**
     * Recherche approximative multi-sources (Wikipedia FR/EN + Wikidata + Steam)
     */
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
