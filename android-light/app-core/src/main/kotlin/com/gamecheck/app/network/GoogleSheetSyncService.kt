package com.gamecheck.app.network

import android.content.Context
import com.gamecheck.app.data.GameDatabaseHelper
import com.gamecheck.app.model.DEFAULT_CATEGORIES
import com.gamecheck.app.model.DEFAULT_STATUSES
import com.gamecheck.app.model.GameItem
import com.gamecheck.app.model.SyncResult
import kotlinx.coroutines.Dispatchers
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
 */
object GoogleSheetSyncService {

  private const val PREFS_NAME = "gamecheck_sync_prefs"
  private const val KEY_SHEET_URL = "sheet_or_script_url"
  private const val KEY_AUTO_SYNC_24H = "auto_sync_24h"
  private const val KEY_LAST_SYNC_MS = "last_sync_ms"
  private const val KEY_LAST_SYNC_STATUS = "last_sync_status"
  private const val KEY_CUSTOM_CATEGORIES = "custom_categories"

  const val INTERVAL_24H_MS = 24L * 60L * 60L * 1000L

  fun getSavedUrl(context: Context): String {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getString(KEY_SHEET_URL, "") ?: ""
  }

  fun saveUrl(context: Context, url: String) {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().putString(KEY_SHEET_URL, url.trim()).apply()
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
    return prefs.getString(KEY_LAST_SYNC_STATUS, "Prêt à synchroniser") ?: "Prêt à synchroniser"
  }

  fun getCategories(context: Context): List<String> {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY_CUSTOM_CATEGORIES, null)
    val base = DEFAULT_CATEGORIES.toMutableList()
    if (!raw.isNullOrBlank()) {
      raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }.forEach { cat ->
        if (!base.contains(cat)) base.add(cat)
      }
    }
    return base
  }

  private fun saveCategories(context: Context, categories: List<String>) {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().putString(KEY_CUSTOM_CATEGORIES, categories.joinToString("|")).apply()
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
      "${g.id}:${g.title}:${g.category}:${g.status}:${g.releaseYear}:${g.rating}:${g.notes}:${g.coverUrl}"
    }
  }

  /**
   * Synchronise la base SQLite interne avec le Google Sheet.
   * Modes :
   * - "AUTO_OPEN" : Vérifie le Google Sheet à l'ouverture de l'app Android, pousse les modifs locales en attente et met à jour SQLite s'il y a du nouveau.
   * - "PUSH_CHANGE" : Appelé immédiatement après un ajout, une modification, un changement de statut ou une suppression dans l'app Android.
   * - "SYNC" : Synchronisation manuelle depuis les Paramètres.
   * - "RESTORE_REPLACE" : Restauration intégrale depuis le Google Sheet.
   * - "EXPORT_ALL" : Envoie tous les jeux de la base SQLite vers le Google Sheet.
   */
  suspend fun performSync(context: Context, customUrl: String? = null, mode: String = "SYNC"): SyncResult =
    withContext(Dispatchers.IO) {
      val targetUrl = (customUrl ?: getSavedUrl(context)).trim()
      val db = GameDatabaseHelper.getInstance(context)

      if (targetUrl.isEmpty()) {
        return@withContext SyncResult(
          success = false,
          message = "Veuillez coller le lien de votre application Web (/exec) dans les Paramètres.",
          totalGames = db.getAllGames().size,
          hasChanges = false,
          mode = mode
        )
      }

      saveUrl(context, targetUrl)
      val beforeGames = db.getAllGames()
      val beforeFingerprint = buildFingerprint(beforeGames)

      try {
        // CAS 1 : Lien direct vers un Google Sheet (https://docs.google.com/spreadsheets/d/ID/...)
        val sheetIdMatch = Regex("/spreadsheets/d/([a-zA-Z0-9-_]+)").find(targetUrl)
        if (sheetIdMatch != null) {
          val spreadsheetId = sheetIdMatch.groupValues[1]
          val remoteGames = fetchFromDirectGoogleSheet(spreadsheetId)
          val replaceAll = (mode == "RESTORE_REPLACE" || mode == "AUTO_OPEN" || mode == "SYNC")
          db.mergeFromRemoteSheet(remoteGames, replaceAll = replaceAll)
          val afterGames = db.getAllGames()
          val changed = buildFingerprint(afterGames) != beforeFingerprint
          val msg = "Synchronisé avec Google Sheets (${afterGames.size} jeux)."
          recordSyncSuccess(context, msg)
          return@withContext SyncResult(
            success = true,
            message = msg,
            totalGames = afterGames.size,
            hasChanges = changed,
            mode = mode
          )
        }

        // CAS 2 : URL de l'application Web Google Apps Script (https://script.google.com/macros/s/.../exec)
        val deletedIdsToPush = if (mode != "RESTORE_REPLACE") db.getDeletedGameIds() else emptyList()
        val upsertsToPush = when (mode) {
          "RESTORE_REPLACE" -> emptyList()
          "EXPORT_ALL" -> db.getAllGames()
          else -> db.getDirtyGames()
        }

        // 1. Envoyer chaque suppression locale au Google Sheet via GET ?api=1&action=deleteGame
        for (delId in deletedIdsToPush) {
          val payload = JSONObject().put("id", delId).toString()
          callGasActionViaGet(targetUrl, "deleteGame", payload)
        }

        // 2. Envoyer chaque jeu ajouté ou modifié localement au Google Sheet via GET ?api=1&action=addGame
        // (Dans Code.gs, addGame met à jour la ligne si l'ID existe déjà ou l'ajoute sinon)
        for (game in upsertsToPush) {
          val gameObj = JSONObject().apply {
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
          }
          callGasActionViaGet(targetUrl, "addGame", gameObj.toString())
        }

        // 3. Récupérer l'état complet du Google Sheet pour vérifier s'il y a une mise à jour côté Web
        val responseData = callGasActionViaGet(targetUrl, "getInitialPayload", "{}")
        val remoteGames = parseGamesFromGasData(responseData)
        val remoteCats = parseCategoriesFromGasData(responseData)
        if (remoteCats.isNotEmpty()) {
          saveCategories(context, remoteCats)
        }

        // 4. Mettre à jour la base SQLite interne pour qu'elle reflète exactement le Google Sheet à jour
        db.clearSyncFlags()
        db.mergeFromRemoteSheet(remoteGames, replaceAll = true)

        val afterGames = db.getAllGames()
        val hasChanges = buildFingerprint(afterGames) != beforeFingerprint ||
          upsertsToPush.isNotEmpty() ||
          deletedIdsToPush.isNotEmpty()

        val msg = when (mode) {
          "RESTORE_REPLACE" -> "Collection restaurée depuis le Google Sheet (${afterGames.size} jeux)."
          "EXPORT_ALL" -> "${upsertsToPush.size} jeux exportés vers le Google Sheet."
          else -> "Synchronisé avec l'application Web (${afterGames.size} jeux)."
        }
        recordSyncSuccess(context, msg)

        return@withContext SyncResult(
          success = true,
          message = msg,
          totalGames = afterGames.size,
          hasChanges = hasChanges,
          mode = mode
        )
      } catch (e: Exception) {
        val errMsg = e.message ?: "Impossible de joindre le Google Sheet."
        recordSyncError(context, errMsg)
        return@withContext SyncResult(
          success = false,
          message = errMsg,
          totalGames = db.getAllGames().size,
          hasChanges = false,
          mode = mode
        )
      }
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
          "Vérifiez que vous avez bien mis à jour Code.gs et déployé une Nouvelle version (Accès : Tout le monde)."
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
        "Le Google Sheet nécessite une autorisation. Collez plutôt l'URL /exec de votre application Web Google Apps Script."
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
