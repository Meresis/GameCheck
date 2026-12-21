package com.gamecheck.app.network

import android.content.Context
import com.gamecheck.app.data.GameDatabaseHelper
import com.gamecheck.app.model.DEFAULT_CATEGORIES
import com.gamecheck.app.model.DEFAULT_STATUSES
import com.gamecheck.app.model.GameItem
import com.gamecheck.app.model.SyncResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Service de synchronisation temps réel & automatique entre la base SQLite interne de l'APK Android
 * et le Google Sheet de l'application Web.
 * Protégé par un Mutex contre les appels concurrents, utilise POST avec fallback GET.
 */
object GoogleSheetSyncService {

  private const val PREFS_NAME = "gamecheck_sync_prefs"
  private const val KEY_SHEET_URL = "sheet_or_script_url"
  private const val KEY_AUTO_SYNC_24H = "auto_sync_24h"
  private const val KEY_LAST_SYNC_MS = "last_sync_ms"
  private const val KEY_LAST_SYNC_STATUS = "last_sync_status"
  private const val KEY_CUSTOM_CATEGORIES = "custom_categories"
  private const val KEY_SAVED_EXEC_PROFILES = "saved_exec_profiles"

  const val INTERVAL_24H_MS = 24L * 60L * 60L * 1000L

  private val syncMutex = Mutex()

  fun getSavedUrl(context: Context): String {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getString(KEY_SHEET_URL, "") ?: ""
  }

  fun saveUrl(context: Context, url: String) {
    val clean = url.trim()
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().putString(KEY_SHEET_URL, clean).apply()
    if (clean.isNotBlank()) {
      upsertSavedExecProfile(context, clean, null)
    }
  }

  fun getSavedExecProfilesJson(context: Context): String {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY_SAVED_EXEC_PROFILES, "[]") ?: "[]"
    val list = mutableListOf<JSONObject>()
    try {
      val arr = JSONArray(raw)
      for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        val u = item.optString("url", "").trim()
        if (u.isNotEmpty()) list.add(item)
      }
    } catch (_: Exception) {}

    val currentUrl = getSavedUrl(context).trim()
    if (currentUrl.isNotEmpty() && list.none { it.optString("url").equals(currentUrl, ignoreCase = true) }) {
      val fallback = JSONObject().apply {
        put("url", currentUrl)
        put("label", defaultLabelForExecUrl(currentUrl))
        put("lastUsedMs", System.currentTimeMillis())
      }
      list.add(0, fallback)
      persistExecProfiles(context, list)
    }

    val out = JSONArray()
    list.forEach { out.put(it) }
    return out.toString()
  }

  fun upsertSavedExecProfile(context: Context, url: String, customLabel: String?): String {
    val clean = url.trim()
    if (clean.isEmpty()) return getSavedExecProfilesJson(context)
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY_SAVED_EXEC_PROFILES, "[]") ?: "[]"
    val list = mutableListOf<JSONObject>()
    var existingLabel = ""
    try {
      val arr = JSONArray(raw)
      for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        val u = item.optString("url", "").trim()
        if (u.isEmpty()) continue
        if (u.equals(clean, ignoreCase = true)) {
          existingLabel = item.optString("label", "").trim()
        } else {
          list.add(item)
        }
      }
    } catch (_: Exception) {}

    val finalLabel = customLabel?.trim()?.takeIf { it.isNotEmpty() }
      ?: existingLabel.takeIf { it.isNotEmpty() }
      ?: defaultLabelForExecUrl(clean)

    val entry = JSONObject().apply {
      put("url", clean)
      put("label", finalLabel)
      put("lastUsedMs", System.currentTimeMillis())
    }
    list.add(0, entry)
    val trimmed = list.take(20)
    persistExecProfiles(context, trimmed)
    val out = JSONArray()
    trimmed.forEach { out.put(it) }
    return out.toString()
  }

  fun deleteSavedExecProfile(context: Context, url: String): String {
    val clean = url.trim()
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY_SAVED_EXEC_PROFILES, "[]") ?: "[]"
    val list = mutableListOf<JSONObject>()
    try {
      val arr = JSONArray(raw)
      for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        val u = item.optString("url", "").trim()
        if (u.isNotEmpty() && !u.equals(clean, ignoreCase = true)) {
          list.add(item)
        }
      }
    } catch (_: Exception) {}
    persistExecProfiles(context, list)
    val out = JSONArray()
    list.forEach { out.put(it) }
    return out.toString()
  }

  private fun persistExecProfiles(context: Context, list: List<JSONObject>) {
    val arr = JSONArray()
    list.forEach { arr.put(it) }
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().putString(KEY_SAVED_EXEC_PROFILES, arr.toString()).apply()
  }

  private fun defaultLabelForExecUrl(url: String): String {
    val execMatch = Regex("""/macros/s/([A-Za-z0-9_-]+)/exec""", RegexOption.IGNORE_CASE).find(url)
    if (execMatch != null) {
      val id = execMatch.groupValues[1]
      val tail = if (id.length > 6) id.takeLast(6) else id
      return "Déploiement …$tail"
    }
    if (url.contains("docs.google.com/spreadsheets/d/", ignoreCase = true)) {
      return "Google Sheet"
    }
    return "Lien Apps Script"
  }

  fun isAutoSync24hEnabled(context: Context): Boolean {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getBoolean(KEY_AUTO_SYNC_24H, true)
  }

  fun getLastSyncTimeMs(context: Context): Long {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getLong(KEY_LAST_SYNC_MS, 0L)
  }

  fun getLastSyncFormatted(context: Context): String {
    val ms = getLastSyncTimeMs(context)
    if (ms <= 0L) return "Jamais synchronisé"
    val sdf = SimpleDateFormat("dd/MM/yyyy à HH:mm:ss", Locale.FRANCE)
    return sdf.format(Date(ms))
  }

  fun getLastSyncStatus(context: Context): String {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val url = getSavedUrl(context)
    if (url.isBlank()) return "Mode local uniquement (aucun lien configuré)"
    return prefs.getString(KEY_LAST_SYNC_STATUS, "Prêt à synchroniser") ?: "Prêt à synchroniser"
  }

  fun getCategories(context: Context): List<String> {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY_CUSTOM_CATEGORIES, null)
    val base = if (!raw.isNullOrBlank()) {
      raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }.distinct().toMutableList()
    } else {
      DEFAULT_CATEGORIES.toMutableList()
    }
    if (base.isEmpty()) base.addAll(DEFAULT_CATEGORIES)
    return base
  }

  fun saveCategories(context: Context, categories: List<String>) {
    val cleaned = categories.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (cleaned.isEmpty()) return
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().putString(KEY_CUSTOM_CATEGORIES, cleaned.joinToString("|")).apply()
  }

  suspend fun pushCategoriesToRemote(context: Context, categories: List<String>): Boolean =
    withContext(Dispatchers.IO) {
      val targetUrl = getSavedUrl(context).trim()
      if (targetUrl.isEmpty() || !targetUrl.contains("script.google.com")) return@withContext false
      syncMutex.withLock {
        try {
          val arr = JSONArray()
          categories.forEach { arr.put(it) }
          val payload = JSONObject().put("categories", arr)
          callGasAction(targetUrl, "saveCategories", payload)
          true
        } catch (_: Exception) {
          false
        }
      }
    }

  suspend fun pushRenameCategoryToRemote(context: Context, oldName: String, newName: String): SyncResult =
    withContext(Dispatchers.IO) {
      val targetUrl = getSavedUrl(context).trim()
      val db = GameDatabaseHelper.getInstance(context)
      if (targetUrl.isEmpty() || !targetUrl.contains("script.google.com")) {
        return@withContext SyncResult(
          success = true,
          message = "Liste renommée sur l'appareil.",
          totalGames = db.getAllGames().size,
          hasChanges = true,
          mode = "LOCAL_ONLY"
        )
      }
      val renameSuccess = syncMutex.withLock {
        try {
          val payload = JSONObject().apply {
            put("oldName", oldName)
            put("newName", newName)
          }
          callGasAction(targetUrl, "renameCategory", payload)
          true
        } catch (_: Exception) {
          false
        }
      }
      if (renameSuccess) {
        val msg = "Liste « $oldName » renommée en « $newName » et synchronisée."
        recordSyncSuccess(context, msg)
        SyncResult(success = true, message = msg, totalGames = db.getAllGames().size, hasChanges = true, mode = "PUSH_CHANGE")
      } else {
        // Fallback rétrocompatible : les jeux renommés sont marqués dirty dans SQLite -> synchro standard
        performSync(context, targetUrl, mode = "PUSH_CHANGE")
      }
    }

  suspend fun pushBatchToRemote(
    context: Context,
    mode: String,
    ids: List<String>,
    status: String? = null,
    category: String? = null
  ): SyncResult = withContext(Dispatchers.IO) {
    val targetUrl = getSavedUrl(context).trim()
    val db = GameDatabaseHelper.getInstance(context)
    if (targetUrl.isEmpty() || !targetUrl.contains("script.google.com")) {
      return@withContext SyncResult(
        success = true,
        message = "Action par lot appliquée sur l'appareil.",
        totalGames = db.getAllGames().size,
        hasChanges = true,
        mode = "LOCAL_ONLY"
      )
    }
    syncMutex.withLock {
      try {
        val idsArr = JSONArray()
        ids.forEach { idsArr.put(it) }
        val payload = JSONObject().apply {
          put("mode", mode)
          put("ids", idsArr)
          if (status != null) put("status", status)
          if (category != null) put("category", category)
        }
        val data = callGasAction(targetUrl, "batchUpdateGames", payload)
        val remoteGames = parseGamesFromGasData(data)
        if (remoteGames.isNotEmpty() || mode == "delete") {
          db.clearSyncFlags()
          db.mergeFromRemoteSheet(remoteGames, replaceAll = true)
        }
        val total = db.getAllGames().size
        val msg = "Action par lot synchronisée ($total jeux)."
        recordSyncSuccess(context, msg)
        SyncResult(success = true, message = msg, totalGames = total, hasChanges = true, mode = "PUSH_CHANGE")
      } catch (e: Exception) {
        // Fallback: le jeu reste marqué dirty / deleted dans SQLite pour la prochaine synchro complète
        val msg = e.message ?: "Synchro par lot reportée."
        recordSyncError(context, msg)
        SyncResult(success = false, message = msg, totalGames = db.getAllGames().size, hasChanges = false, mode = "PUSH_CHANGE")
      }
    }
  }

  private fun recordSyncSuccess(context: Context, message: String) {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit()
      .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
      .putString(KEY_LAST_SYNC_STATUS, message)
      .apply()
  }

  private fun recordSyncError(context: Context, message: String) {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit()
      .putString(KEY_LAST_SYNC_STATUS, "Erreur : $message")
      .apply()
  }

  private fun buildFingerprint(games: List<GameItem>): String {
    return games.sortedBy { it.id }.joinToString("||") { g ->
      "${g.id}:${g.title}:${g.category}:${g.status}:${g.releaseYear}:${g.platforms}:${g.rating}:${g.notes}:${g.coverUrl}"
    }
  }

  fun validateSyncUrl(url: String): String? {
    val clean = url.trim()
    if (clean.isEmpty()) return "Veuillez coller le lien de synchro Google Sheets (/exec)."
    val isGas = Regex("^https://script\\.google\\.com/macros/s/[a-zA-Z0-9_-]+/exec(\\?.*)?$").matches(clean)
    val isSheet = Regex("^https://docs\\.google\\.com/spreadsheets/d/[a-zA-Z0-9_-]+").containsMatchIn(clean)
    if (!isGas && !isSheet) {
      return if (clean.contains("script.google.com") && !clean.endsWith("/exec")) {
        "L'URL Google Apps Script semble tronquée : elle doit se terminer par /exec."
      } else {
        "Lien invalide. Collez l'URL /exec de votre application Web ou l'URL de votre Google Sheet."
      }
    }
    return null
  }

  /**
   * Synchronise la base SQLite interne avec le Google Sheet (protégé par Mutex).
   */
  suspend fun performSync(context: Context, customUrl: String? = null, mode: String = "SYNC"): SyncResult =
    withContext(Dispatchers.IO) {
      syncMutex.withLock {
        val targetUrl = (customUrl ?: getSavedUrl(context)).trim()
        val db = GameDatabaseHelper.getInstance(context)

        val validationErr = validateSyncUrl(targetUrl)
        if (validationErr != null) {
          return@withLock SyncResult(
            success = false,
            message = validationErr,
            totalGames = db.getAllGames().size,
            hasChanges = false,
            mode = mode
          )
        }

        saveUrl(context, targetUrl)
        val beforeGames = db.getAllGames()
        val beforeFingerprint = buildFingerprint(beforeGames)

        try {
          // CAS 1 : Lien direct vers un Google Sheet (lecture seule -> protéger les jeux locaux dirty!)
          val sheetIdMatch = Regex("/spreadsheets/d/([a-zA-Z0-9-_]+)").find(targetUrl)
          if (sheetIdMatch != null) {
            val spreadsheetId = sheetIdMatch.groupValues[1]
            val remoteGames = fetchFromDirectGoogleSheet(spreadsheetId)
            val replaceAll = (mode == "RESTORE_REPLACE")
            db.mergeFromRemoteSheet(remoteGames, replaceAll = replaceAll)
            val afterGames = db.getAllGames()
            val changed = buildFingerprint(afterGames) != beforeFingerprint
            val msg = if (replaceAll) {
              "Collection restaurée depuis Google Sheets (${afterGames.size} jeux)."
            } else {
              "Importé depuis Google Sheets (${afterGames.size} jeux, modifs locales préservées)."
            }
            recordSyncSuccess(context, msg)
            return@withLock SyncResult(
              success = true,
              message = msg,
              totalGames = afterGames.size,
              hasChanges = changed,
              mode = mode
            )
          }

          // CAS 2 : URL de l'application Web Google Apps Script (/exec)
          val deletedIdsToPush = if (mode != "RESTORE_REPLACE") db.getDeletedGameIds() else emptyList()
          val upsertsToPush = when (mode) {
            "RESTORE_REPLACE" -> emptyList()
            "EXPORT_ALL" -> db.getAllGames()
            else -> db.getDirtyGames()
          }

          // Utiliser syncGames en un seul appel POST (avec fallback individuel pour anciens déploiements)
          val responseData: JSONObject = if (upsertsToPush.isNotEmpty() || deletedIdsToPush.isNotEmpty()) {
            val upsertsArr = JSONArray()
            for (game in upsertsToPush) {
              upsertsArr.put(gameToJson(game))
            }
            val delArr = JSONArray()
            for (delId in deletedIdsToPush) {
              delArr.put(delId)
            }
            val syncPayload = JSONObject().apply {
              put("upserts", upsertsArr)
              put("deletedIds", delArr)
            }
            try {
              callGasAction(targetUrl, "syncGames", syncPayload)
            } catch (_: Exception) {
              // Fallback compatible avec très anciens déploiements
              for (delId in deletedIdsToPush) {
                callGasAction(targetUrl, "deleteGame", JSONObject().put("id", delId))
              }
              for (game in upsertsToPush) {
                callGasAction(targetUrl, "addGame", gameToJson(game))
              }
              callGasAction(targetUrl, "getInitialPayload", JSONObject())
            }
          } else {
            callGasAction(targetUrl, "getInitialPayload", JSONObject())
          }

          val remoteGames = parseGamesFromGasData(responseData)
          val remoteCats = parseCategoriesFromGasData(responseData)
          if (remoteCats.isNotEmpty()) {
            val mergedCats = (remoteCats + getCategories(context)).distinct()
            saveCategories(context, mergedCats)
          }

          db.clearSyncFlags()
          db.mergeFromRemoteSheet(remoteGames, replaceAll = true)

          val afterGames = db.getAllGames()
          val hasChanges = buildFingerprint(afterGames) != beforeFingerprint ||
            upsertsToPush.isNotEmpty() ||
            deletedIdsToPush.isNotEmpty()

          val msg = when (mode) {
            "RESTORE_REPLACE" -> "Collection restaurée depuis Google Sheets (${afterGames.size} jeux)."
            "EXPORT_ALL" -> "${upsertsToPush.size} jeux exportés vers Google Sheets."
            else -> "Synchronisé avec Google Sheets (${afterGames.size} jeux)."
          }
          recordSyncSuccess(context, msg)

          return@withLock SyncResult(
            success = true,
            message = msg,
            totalGames = afterGames.size,
            hasChanges = hasChanges,
            mode = mode
          )
        } catch (e: Exception) {
          val errMsg = e.message ?: "Impossible de joindre Google Sheets."
          recordSyncError(context, errMsg)
          return@withLock SyncResult(
            success = false,
            message = errMsg,
            totalGames = db.getAllGames().size,
            hasChanges = false,
            mode = mode
          )
        }
      }
    }

  private fun gameToJson(game: GameItem): JSONObject {
    return JSONObject().apply {
      put("id", game.id)
      put("title", game.title)
      put("category", game.category)
      put("status", game.status)
      put("coverUrl", game.coverUrl)
      put("synopsis", game.synopsis)
      put("releaseYear", game.releaseYear)
      put("platforms", game.platforms)
      put("rating", game.rating)
      put("notes", game.notes)
      put("createdAt", game.createdAt)
      put("updatedAt", game.updatedAt)
      put("completedAt", game.completedAt)
    }
  }

  /**
   * Appelle l'API Google Apps Script en POST JSON en priorité (évite 414 URI Too Long),
   * avec fallback automatique en GET pour les petits payloads / anciens déploiements.
   */
  private fun callGasAction(execUrl: String, action: String, payloadObj: JSONObject): JSONObject {
    val postBody = JSONObject().apply {
      put("action", action)
      put("payload", payloadObj)
    }.toString()

    val postRaw = GameMetadataService.postJsonText(execUrl, postBody)
    if (postRaw != null) {
      val parsed = tryParseGasResponse(postRaw, action)
      if (parsed != null) return parsed
    }

    // Fallback GET (rétrocompatibilité)
    val payloadJson = payloadObj.toString()
    if (payloadJson.length > 6000) {
      throw IllegalStateException("La requête POST a échoué et le lot est trop volumineux pour un repli GET.")
    }
    return callGasActionViaGet(execUrl, action, payloadJson)
  }

  private fun tryParseGasResponse(raw: String, action: String): JSONObject? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.startsWith("<!DOCTYPE html", ignoreCase = true) || trimmed.startsWith("<html", ignoreCase = true)) {
      return null
    }
    val parsed = try {
      JSONObject(trimmed)
    } catch (_: Exception) {
      return null
    }
    if (!parsed.optBoolean("ok", false)) {
      throw IllegalStateException(parsed.optString("error", "Erreur API Google Apps Script ($action)."))
    }
    return parsed.optJSONObject("data") ?: JSONObject()
  }

  private fun callGasActionViaGet(execUrl: String, action: String, payloadJson: String): JSONObject {
    val sep = if (execUrl.contains("?")) "&" else "?"
    val encodedAction = URLEncoder.encode(action, "UTF-8")
    val encodedPayload = URLEncoder.encode(payloadJson, "UTF-8")
    val fullUrl = "${execUrl}${sep}api=1&action=$encodedAction&payload=$encodedPayload"

    val raw = GameMetadataService.fetchUrlText(fullUrl)
      ?: throw IllegalStateException("Aucune réponse reçue depuis l'application Web.")

    val trimmed = raw.trim()
    if (trimmed.startsWith("<!DOCTYPE html", ignoreCase = true) || trimmed.startsWith("<html", ignoreCase = true)) {
      throw IllegalStateException(
        "L'URL Web App a renvoyé une page HTML au lieu des données JSON. " +
          "Vérifiez que l'URL se termine bien par /exec et que le déploiement est en accès « Tout le monde »."
      )
    }

    val parsed = JSONObject(trimmed)
    if (!parsed.optBoolean("ok", false)) {
      throw IllegalStateException(parsed.optString("error", "Erreur API Google Apps Script ($action)."))
    }
    return parsed.optJSONObject("data") ?: JSONObject()
  }

  private fun fetchFromDirectGoogleSheet(spreadsheetId: String): List<GameItem> {
    val sheetParam = URLEncoder.encode("Jeux", "UTF-8")
    val gvizUrl = "https://docs.google.com/spreadsheets/d/$spreadsheetId/gviz/tq?tqx=out:json&sheet=$sheetParam"
    val raw = GameMetadataService.fetchUrlText(gvizUrl)
      ?: throw IllegalStateException("Impossible de lire le Google Sheet.")

    val startIdx = raw.indexOf("({")
    val endIdx = raw.lastIndexOf("});")
    if (startIdx == -1 || endIdx == -1 || endIdx <= startIdx) {
      throw IllegalStateException(
        "Le Google Sheet nécessite une autorisation. Collez plutôt le lien /exec de votre application Web Google Apps Script."
      )
    }

    val jsonStr = raw.substring(startIdx + 1, endIdx + 1)
    val root = JSONObject(jsonStr)
    val rows = root.optJSONObject("table")?.optJSONArray("rows") ?: return emptyList()
    val games = mutableListOf<GameItem>()

    for (i in 0 until rows.length()) {
      val c = rows.optJSONObject(i)?.optJSONArray("c") ?: continue
      fun cellStr(index: Int): String {
        if (index >= c.length() || c.isNull(index)) return ""
        val cell = c.optJSONObject(index) ?: return ""
        val v = cell.opt("v") ?: return ""
        return v.toString().trim()
      }

      val id = cellStr(0)
      val title = cellStr(1)
      if (title.isBlank() || (id == "id" && title == "title")) continue

      games.add(
        GameItem(
          id = id.ifBlank { UUID.randomUUID().toString() },
          title = title,
          category = cellStr(2).ifBlank { DEFAULT_CATEGORIES[0] },
          status = cellStr(3).ifBlank { DEFAULT_STATUSES[0] },
          coverUrl = cellStr(4),
          synopsis = cellStr(5),
          releaseYear = cellStr(6).removeSuffix(".0").ifBlank { "N/A" },
          platforms = cellStr(7).ifBlank { "Non spécifié" },
          rating = cellStr(8).removeSuffix(".0").toIntOrNull()?.coerceIn(0, 5) ?: 0,
          notes = cellStr(9),
          createdAt = cellStr(10),
          updatedAt = cellStr(11),
          completedAt = cellStr(12),
          dirty = false
        )
      )
    }
    return games.asReversed()
  }

  private fun parseGamesFromGasData(dataObj: JSONObject): List<GameItem> {
    val arr = dataObj.optJSONArray("games") ?: return emptyList()
    val list = mutableListOf<GameItem>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val title = obj.optString("title", "").trim()
      if (title.isEmpty()) continue
      list.add(
        GameItem(
          id = obj.optString("id", UUID.randomUUID().toString()),
          title = title,
          category = obj.optString("category", DEFAULT_CATEGORIES[0]),
          status = obj.optString("status", DEFAULT_STATUSES[0]),
          coverUrl = obj.optString("coverUrl", ""),
          synopsis = obj.optString("synopsis", ""),
          releaseYear = obj.optString("releaseYear", "N/A"),
          platforms = obj.optString("platforms", "Non spécifié"),
          rating = obj.optInt("rating", 0).coerceIn(0, 5),
          notes = obj.optString("notes", ""),
          createdAt = obj.optString("createdAt", ""),
          updatedAt = obj.optString("updatedAt", ""),
          completedAt = obj.optString("completedAt", ""),
          dirty = false
        )
      )
    }
    return list
  }

  private fun parseCategoriesFromGasData(dataObj: JSONObject): List<String> {
    val arr = dataObj.optJSONArray("categories") ?: return emptyList()
    val list = mutableListOf<String>()
    for (i in 0 until arr.length()) {
      val cat = arr.optString(i, "").trim()
      if (cat.isNotEmpty()) list.add(cat)
    }
    return list
  }
}
