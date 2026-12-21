package com.gamecheck.app.model

const val APP_VERSION = "5.4"
const val APP_VERSION_CODE = 13

val DEFAULT_CATEGORIES = listOf(
  "Jeux Switch à faire",
  "Jeux terminés Retroachievement",
  "Jeux Mario à faire !",
  "Jeux PC",
  "Jeux PS3"
)

val DEFAULT_STATUSES = listOf(
  "À faire",
  "En cours",
  "Terminé"
)

data class GameItem(
  val id: String,
  val title: String,
  val category: String,
  val status: String,
  val coverUrl: String = "",
  val synopsis: String = "",
  val releaseYear: String = "N/A",
  val platforms: String = "Non spécifié",
  val rating: Int = 0,
  val notes: String = "",
  val createdAt: String = "",
  val updatedAt: String = "",
  val completedAt: String = "",
  val dirty: Boolean = false
)

data class GameCandidate(
  val title: String,
  val coverUrl: String,
  val synopsis: String,
  val releaseYear: String,
  val platforms: String,
  val source: String,
  val qid: String = ""
)

data class SyncResult(
  val success: Boolean,
  val message: String,
  val totalGames: Int = 0,
  val hasChanges: Boolean = false,
  val mode: String = "SYNC"
)
