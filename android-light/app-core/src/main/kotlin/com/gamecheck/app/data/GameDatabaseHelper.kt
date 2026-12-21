package com.gamecheck.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.gamecheck.app.model.DEFAULT_CATEGORIES
import com.gamecheck.app.model.DEFAULT_STATUSES
import com.gamecheck.app.model.GameItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Base de données SQLite interne de l'application Android (gamecheck.db).
 * Stocke localement tous les jeux sur le téléphone et conserve le suivi des modifications (dirty / deleted_games)
 * pour la synchronisation bidirectionnelle avec le Google Sheet partagé avec l'application Web.
 */
class GameDatabaseHelper(context: Context) :
  SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

  companion object {
    const val DATABASE_NAME = "gamecheck.db"
    const val DATABASE_VERSION = 2
    const val TABLE_GAMES = "games"
    const val TABLE_DELETED = "deleted_games"

    @Volatile
    private var instance: GameDatabaseHelper? = null

    fun getInstance(context: Context): GameDatabaseHelper {
      return instance ?: synchronized(this) {
        instance ?: GameDatabaseHelper(context).also { instance = it }
      }
    }

    fun nowIso(): String {
      val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
      sdf.timeZone = TimeZone.getTimeZone("UTC")
      return sdf.format(Date())
    }
  }

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS $TABLE_GAMES (
        id TEXT PRIMARY KEY,
        title TEXT NOT NULL,
        category TEXT NOT NULL,
        status TEXT NOT NULL,
        coverUrl TEXT NOT NULL DEFAULT '',
        synopsis TEXT NOT NULL DEFAULT '',
        releaseYear TEXT NOT NULL DEFAULT 'N/A',
        platforms TEXT NOT NULL DEFAULT 'Non spécifié',
        rating INTEGER NOT NULL DEFAULT 0,
        notes TEXT NOT NULL DEFAULT '',
        createdAt TEXT NOT NULL DEFAULT '',
        updatedAt TEXT NOT NULL DEFAULT '',
        completedAt TEXT NOT NULL DEFAULT '',
        dirty INTEGER NOT NULL DEFAULT 0
      )
      """.trimIndent()
    )

    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS $TABLE_DELETED (
        id TEXT PRIMARY KEY,
        deletedAt TEXT NOT NULL
      )
      """.trimIndent()
    )
  }

  private fun hasColumn(db: SQLiteDatabase, tableName: String, columnName: String): Boolean {
    db.rawQuery("PRAGMA table_info($tableName)", null).use { cursor ->
      val nameIdx = cursor.getColumnIndex("name")
      while (cursor.moveToNext()) {
        if (nameIdx >= 0 && cursor.getString(nameIdx).equals(columnName, ignoreCase = true)) {
          return true
        }
      }
    }
    return false
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    if (oldVersion < 2) {
      if (!hasColumn(db, TABLE_GAMES, "completedAt")) {
        db.execSQL("ALTER TABLE $TABLE_GAMES ADD COLUMN completedAt TEXT NOT NULL DEFAULT ''")
      }
      db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS $TABLE_DELETED (
          id TEXT PRIMARY KEY,
          deletedAt TEXT NOT NULL
        )
        """.trimIndent()
      )
    }
  }

  @Synchronized
  fun getAllGames(): List<GameItem> {
    val list = mutableListOf<GameItem>()
    val db = readableDatabase
    val cursor = db.query(
      TABLE_GAMES,
      null,
      null,
      null,
      null,
      null,
      "rowid DESC"
    )
    cursor.use { c ->
      val idxId = c.getColumnIndexOrThrow("id")
      val idxTitle = c.getColumnIndexOrThrow("title")
      val idxCat = c.getColumnIndexOrThrow("category")
      val idxStatus = c.getColumnIndexOrThrow("status")
      val idxCover = c.getColumnIndexOrThrow("coverUrl")
      val idxSyn = c.getColumnIndexOrThrow("synopsis")
      val idxYear = c.getColumnIndexOrThrow("releaseYear")
      val idxPlat = c.getColumnIndexOrThrow("platforms")
      val idxRating = c.getColumnIndexOrThrow("rating")
      val idxNotes = c.getColumnIndexOrThrow("notes")
      val idxCreated = c.getColumnIndexOrThrow("createdAt")
      val idxUpdated = c.getColumnIndexOrThrow("updatedAt")
      val idxCompleted = c.getColumnIndex("completedAt")
      val idxDirty = c.getColumnIndexOrThrow("dirty")

      while (c.moveToNext()) {
        list.add(
          GameItem(
            id = c.getString(idxId) ?: UUID.randomUUID().toString(),
            title = c.getString(idxTitle) ?: "",
            category = c.getString(idxCat)?.takeIf { it.isNotBlank() } ?: DEFAULT_CATEGORIES[0],
            status = c.getString(idxStatus)?.takeIf { it.isNotBlank() } ?: DEFAULT_STATUSES[0],
            coverUrl = c.getString(idxCover) ?: "",
            synopsis = c.getString(idxSyn) ?: "",
            releaseYear = c.getString(idxYear)?.takeIf { it.isNotBlank() } ?: "N/A",
            platforms = c.getString(idxPlat)?.takeIf { it.isNotBlank() } ?: "Non spécifié",
            rating = c.getInt(idxRating).coerceIn(0, 5),
            notes = c.getString(idxNotes) ?: "",
            createdAt = c.getString(idxCreated) ?: "",
            updatedAt = c.getString(idxUpdated) ?: "",
            completedAt = if (idxCompleted >= 0) (c.getString(idxCompleted) ?: "") else "",
            dirty = c.getInt(idxDirty) == 1
          )
        )
      }
    }
    return list
  }

  @Synchronized
  fun upsertGame(game: GameItem, markDirty: Boolean = true) {
    val db = writableDatabase
    val now = nowIso()
    val cleanId = game.id.ifBlank { UUID.randomUUID().toString() }
    val cleanStatus = game.status.ifBlank { DEFAULT_STATUSES[0] }
    val resolvedCompletedAt = if (cleanStatus == "Terminé") {
      game.completedAt.ifBlank { now }
    } else {
      ""
    }
    val values = ContentValues().apply {
      put("id", cleanId)
      put("title", game.title.trim())
      put("category", game.category.ifBlank { DEFAULT_CATEGORIES[0] })
      put("status", cleanStatus)
      put("coverUrl", game.coverUrl.trim())
      put("synopsis", game.synopsis.trim())
      put("releaseYear", game.releaseYear.ifBlank { "N/A" })
      put("platforms", game.platforms.ifBlank { "Non spécifié" })
      put("rating", game.rating.coerceIn(0, 5))
      put("notes", game.notes.trim())
      put("createdAt", game.createdAt.ifBlank { now })
      put("updatedAt", if (markDirty) now else game.updatedAt.ifBlank { now })
      put("completedAt", resolvedCompletedAt)
      put("dirty", if (markDirty) 1 else 0)
    }
    db.insertWithOnConflict(TABLE_GAMES, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    db.delete(TABLE_DELETED, "id = ?", arrayOf(cleanId))
  }

  @Synchronized
  fun updateStatus(id: String, newStatus: String) {
    val db = writableDatabase
    val now = nowIso()
    val existing = getAllGames().find { it.id == id }
    val nextCompletedAt = if (newStatus == "Terminé") {
      existing?.completedAt?.takeIf { it.isNotBlank() } ?: now
    } else {
      ""
    }
    val values = ContentValues().apply {
      put("status", newStatus)
      put("updatedAt", now)
      put("completedAt", nextCompletedAt)
      put("dirty", 1)
    }
    db.update(TABLE_GAMES, values, "id = ?", arrayOf(id))
  }

  @Synchronized
  fun renameCategory(oldName: String, newName: String): Int {
    val cleanOld = oldName.trim()
    val cleanNew = newName.trim()
    if (cleanOld.isEmpty() || cleanNew.isEmpty() || cleanOld == cleanNew) return 0
    val db = writableDatabase
    val values = ContentValues().apply {
      put("category", cleanNew)
      put("updatedAt", nowIso())
      put("dirty", 1)
    }
    return db.update(TABLE_GAMES, values, "category = ?", arrayOf(cleanOld))
  }

  @Synchronized
  fun deleteGame(id: String, recordDeletionForSync: Boolean = true) {
    val db = writableDatabase
    db.delete(TABLE_GAMES, "id = ?", arrayOf(id))
    if (recordDeletionForSync) {
      val delValues = ContentValues().apply {
        put("id", id)
        put("deletedAt", nowIso())
      }
      db.insertWithOnConflict(TABLE_DELETED, null, delValues, SQLiteDatabase.CONFLICT_REPLACE)
    }
  }

  @Synchronized
  fun getDirtyGames(): List<GameItem> {
    return getAllGames().filter { it.dirty }
  }

  @Synchronized
  fun getDeletedGameIds(): List<String> {
    val ids = mutableListOf<String>()
    val db = readableDatabase
    val cursor = db.query(TABLE_DELETED, arrayOf("id"), null, null, null, null, null)
    cursor.use { c ->
      while (c.moveToNext()) {
        c.getString(0)?.let { ids.add(it) }
      }
    }
    return ids
  }

  @Synchronized
  fun clearSyncFlags() {
    val db = writableDatabase
    val values = ContentValues().apply { put("dirty", 0) }
    db.update(TABLE_GAMES, values, null, null)
    db.delete(TABLE_DELETED, null, null)
  }

  /**
   * Fusionne ou restaure les jeux provenant du Google Sheet dans la base SQLite interne.
   * - Si replaceAll == true (Restauration complète depuis le Google Sheet), remplace le contenu par celui du Sheet.
   * - Si replaceAll == false (Import / Fusion intelligente), conserve aussi les jeux locaux non encore poussés (dirty)
   *   et évite les doublons par ID ou par Titre+Catégorie.
   */
  @Synchronized
  fun mergeFromRemoteSheet(remoteGames: List<GameItem>, replaceAll: Boolean): Int {
    val db = writableDatabase
    var count = 0
    db.beginTransaction()
    try {
      if (replaceAll) {
        db.delete(TABLE_GAMES, null, null)
        db.delete(TABLE_DELETED, null, null)
      }

      val localGames = getAllGames()
      val localById = localGames.associateBy { it.id }
      val localByTitleAndCat = localGames.associateBy {
        "${it.title.trim().lowercase()}|${it.category.trim().lowercase()}"
      }
      val pendingDeletedIds = getDeletedGameIds().toSet()

      // Parcourir dans l'ordre inverse pour préserver l'ordre d'ajout dans SQLite (rowid DESC)
      for (remote in remoteGames.asReversed()) {
        if (remote.title.isBlank()) continue
        if (!replaceAll && pendingDeletedIds.contains(remote.id)) continue

        val matchById = localById[remote.id]
        val matchKey = "${remote.title.trim().lowercase()}|${remote.category.trim().lowercase()}"
        val matchByTitle = localByTitleAndCat[matchKey]

        // Si le jeu a été modifié localement sur le téléphone (dirty) et qu'on ne force pas l'écrasement, on garde la version locale
        if (!replaceAll && matchById != null && matchById.dirty) {
          continue
        }

        val targetId = matchById?.id ?: matchByTitle?.id ?: remote.id.ifBlank { UUID.randomUUID().toString() }
        val now = nowIso()
        val values = ContentValues().apply {
          put("id", targetId)
          put("title", remote.title.trim())
          put("category", remote.category.ifBlank { DEFAULT_CATEGORIES[0] })
          put("status", remote.status.ifBlank { DEFAULT_STATUSES[0] })
          put("coverUrl", remote.coverUrl.ifBlank { matchById?.coverUrl ?: matchByTitle?.coverUrl ?: "" })
          put("synopsis", remote.synopsis.ifBlank { matchById?.synopsis ?: matchByTitle?.synopsis ?: "" })
          put("releaseYear", remote.releaseYear.ifBlank { matchById?.releaseYear ?: "N/A" })
          put("platforms", remote.platforms.ifBlank { matchById?.platforms ?: "Non spécifié" })
          put("rating", if (remote.rating > 0) remote.rating else (matchById?.rating ?: 0))
          put("notes", remote.notes.ifBlank { matchById?.notes ?: "" })
          put("createdAt", remote.createdAt.ifBlank { now })
          put("updatedAt", remote.updatedAt.ifBlank { now })
          val remoteStatus = remote.status.ifBlank { DEFAULT_STATUSES[0] }
          val mergedCompletedAt = if (remoteStatus == "Terminé") {
            remote.completedAt.ifBlank { matchById?.completedAt ?: matchByTitle?.completedAt ?: "" }
          } else {
            ""
          }
          put("completedAt", mergedCompletedAt)
          put("dirty", 0)
        }
        db.insertWithOnConflict(TABLE_GAMES, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        count++
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    return count
  }
}
