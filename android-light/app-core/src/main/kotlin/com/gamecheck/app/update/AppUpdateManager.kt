package com.gamecheck.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.gamecheck.app.model.APP_VERSION
import com.gamecheck.app.model.APP_VERSION_CODE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

data class OtaReleaseInfo(
  val tagName: String,
  val version: String,
  val title: String,
  val changelog: String,
  val fileName: String,
  val downloadUrl: String,
  val sizeBytes: Long,
  val sha256: String?
)

/**
 * Gestionnaire de mises à jour OTA via GitHub Releases (inspiré de Litera) :
 * - Vérifie https://api.github.com/repos/Meresis/GameCheck/releases/latest
 * - Cache auto 2h au démarrage + report "Plus tard" 24h
 * - Vérification stricte d'hôte HTTPS GitHub, en-tête ZIP, SHA-256 (si fourni), packageId et versionCode
 * - Installation directe via FileProvider (avec gestion permission REQUEST_INSTALL_PACKAGES) + repli navigateur
 */
object AppUpdateManager {

  private const val PREFS_NAME = "gamecheck_ota_prefs"
  private const val KEY_LAST_AUTO_CHECK_AT = "last_auto_check_at"
  private const val KEY_POSTPONED_VERSION = "postponed_version"
  private const val KEY_POSTPONED_UNTIL = "postponed_until"
  private const val KEY_AVAILABLE_VERSION = "available_version"

  private const val GITHUB_LATEST_RELEASE_URL = "https://api.github.com/repos/Meresis/GameCheck/releases/latest"
  private const val UPDATES_DIR = "updates"

  const val AUTO_CHECK_CACHE_MILLIS = 2L * 60L * 60L * 1000L // 2h
  const val POSTPONE_DURATION_MILLIS = 24L * 60L * 60L * 1000L // 24h

  private val APK_NAME_REGEX = Regex("""^GameCheck[-_]v\d+(?:\.\d+)*\.apk$""", RegexOption.IGNORE_CASE)

  private val ALLOWED_DOWNLOAD_HOSTS = listOf(
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com"
  )

  fun cleanupOldApks(context: Context) {
    runCatching {
      val dir = File(context.cacheDir, UPDATES_DIR)
      if (dir.exists()) dir.deleteRecursively()
    }
  }

  fun isAllowedDownloadUrl(rawUrl: String?): Boolean {
    val uri = runCatching { URI(rawUrl?.trim().orEmpty()) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
    return ALLOWED_DOWNLOAD_HOSTS.any { allowed ->
      host == allowed || host.endsWith(".$allowed")
    }
  }

  fun normalizeTagVersion(tagName: String?): String? {
    val raw = tagName?.trim()?.removePrefix("v")?.removePrefix("V")?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val match = Regex("""^(\d+(?:\.\d+)*)""").find(raw) ?: return null
    return match.groupValues[1]
  }

  fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
    val remoteParts = remoteVersion.split(".").mapNotNull { it.toIntOrNull() }
    val currentParts = currentVersion.split(".").mapNotNull { it.toIntOrNull() }
    val maxLen = maxOf(remoteParts.size, currentParts.size)
    for (i in 0 until maxLen) {
      val r = remoteParts.getOrElse(i) { 0 }
      val c = currentParts.getOrElse(i) { 0 }
      if (r != c) return r > c
    }
    return false
  }

  fun extractSha256Hex(rawDigest: String?): String? {
    val raw = rawDigest?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val hex = if (raw.startsWith("sha256:", ignoreCase = true)) {
      raw.substringAfter(':').trim()
    } else {
      raw
    }
    return hex.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' } }
      ?.lowercase()
  }

  fun postponeUpdate(context: Context, version: String) {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit()
      .putString(KEY_POSTPONED_VERSION, version)
      .putLong(KEY_POSTPONED_UNTIL, System.currentTimeMillis() + POSTPONE_DURATION_MILLIS)
      .apply()
  }

  fun getSavedAvailableVersion(context: Context): String {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val stored = prefs.getString(KEY_AVAILABLE_VERSION, "") ?: ""
    return if (stored.isNotBlank() && isNewerVersion(stored, APP_VERSION)) stored else ""
  }

  fun hasNetworkConnection(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val active = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(active) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
  }

  /**
   * Vérifie la dernière release GitHub.
   * Retourne un JSONObject prêt pour le frontend JS (`status`: "available" | "up_to_date" | "error" | "skipped").
   */
  suspend fun checkForUpdates(context: Context, isManual: Boolean): JSONObject = withContext(Dispatchers.IO) {
    if (!hasNetworkConnection(context)) {
      return@withContext if (isManual) {
        JSONObject().put("status", "error").put("message", "Aucune connexion Internet détectée.")
      } else {
        JSONObject().put("status", "skipped")
      }
    }

    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val now = System.currentTimeMillis()
    val lastAutoCheckAt = prefs.getLong(KEY_LAST_AUTO_CHECK_AT, 0L)
    val postponedVersion = prefs.getString(KEY_POSTPONED_VERSION, "") ?: ""
    val postponedUntil = prefs.getLong(KEY_POSTPONED_UNTIL, 0L)

    if (!isManual && lastAutoCheckAt > 0L && (now - lastAutoCheckAt) < AUTO_CHECK_CACHE_MILLIS) {
      return@withContext JSONObject().put("status", "skipped")
    }

    try {
      val rawJson = fetchGitHubLatestRelease()
        ?: return@withContext if (isManual) {
          JSONObject().put("status", "error").put("message", "Impossible de contacter GitHub Releases.")
        } else {
          JSONObject().put("status", "skipped")
        }

      if (!isManual) {
        prefs.edit().putLong(KEY_LAST_AUTO_CHECK_AT, now).apply()
      }

      val release = parseReleaseJson(rawJson)
      if (release != null && isNewerVersion(release.version, APP_VERSION)) {
        prefs.edit().putString(KEY_AVAILABLE_VERSION, release.version).apply()
        val isPostponed = !isManual && postponedVersion == release.version && now < postponedUntil
        if (isPostponed) {
          return@withContext JSONObject()
            .put("status", "postponed")
            .put("version", release.version)
        }
        return@withContext JSONObject().apply {
          put("status", "available")
          put("currentVersion", APP_VERSION)
          put("version", release.version)
          put("tagName", release.tagName)
          put("title", release.title)
          put("changelog", release.changelog)
          put("fileName", release.fileName)
          put("downloadUrl", release.downloadUrl)
          put("sizeBytes", release.sizeBytes)
          put("sha256", release.sha256 ?: "")
          put("isManual", isManual)
        }
      } else {
        prefs.edit().remove(KEY_AVAILABLE_VERSION).apply()
        return@withContext if (isManual) {
          JSONObject()
            .put("status", "up_to_date")
            .put("currentVersion", APP_VERSION)
            .put("message", "GameCheck v$APP_VERSION est à jour !")
        } else {
          JSONObject().put("status", "skipped")
        }
      }
    } catch (e: Exception) {
      return@withContext if (isManual) {
        JSONObject()
          .put("status", "error")
          .put("message", "Échec de la vérification : ${e.localizedMessage ?: "erreur réseau"}")
      } else {
        JSONObject().put("status", "skipped")
      }
    }
  }

  /**
   * Télécharge l'APK depuis GitHub, vérifie son intégrité (ZIP, taille, SHA-256, packageName, versionCode)
   * puis lance l'installateur système Android via FileProvider.
   */
  suspend fun downloadAndVerifyApk(
    context: Context,
    downloadUrl: String,
    fileName: String,
    expectedSizeBytes: Long,
    expectedSha256: String?,
    onProgress: (Int) -> Unit
  ): Result<File> = withContext(Dispatchers.IO) {
    if (!isAllowedDownloadUrl(downloadUrl)) {
      return@withContext Result.failure(IllegalArgumentException("URL de téléchargement non autorisée."))
    }

    val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "GameCheck-update.apk" }
    val updatesDir = File(context.cacheDir, UPDATES_DIR)
    if (!updatesDir.exists()) updatesDir.mkdirs()
    val targetFile = File(updatesDir, safeName)
    if (targetFile.exists()) targetFile.delete()

    try {
      var currentUrl = downloadUrl
      var redirects = 0
      var conn: HttpURLConnection? = null
      while (redirects < 6) {
        if (!isAllowedDownloadUrl(currentUrl)) {
          return@withContext Result.failure(IllegalArgumentException("Redirection vers un hôte non autorisé."))
        }
        val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
          requestMethod = "GET"
          instanceFollowRedirects = false
          connectTimeout = 15000
          readTimeout = 30000
          setRequestProperty("User-Agent", "GameCheckAndroid/$APP_VERSION")
          setRequestProperty("Accept", "application/octet-stream, */*")
        }
        val code = c.responseCode
        if (code in 301..308) {
          val next = c.getHeaderField("Location")
          c.disconnect()
          if (next.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("Redirection GitHub invalide."))
          }
          currentUrl = next
          redirects++
          continue
        }
        if (code !in 200..299) {
          c.disconnect()
          return@withContext Result.failure(IllegalStateException("Erreur HTTP $code lors du téléchargement."))
        }
        conn = c
        break
      }

      val activeConn = conn ?: return@withContext Result.failure(IllegalStateException("Trop de redirections."))
      try {
        val totalLen = if (activeConn.contentLengthLong > 0L) activeConn.contentLengthLong else expectedSizeBytes
        var downloaded = 0L
        var lastPct = -1
        activeConn.inputStream.use { input ->
          FileOutputStream(targetFile).use { output ->
            val buf = ByteArray(16 * 1024)
            while (true) {
              val read = input.read(buf)
              if (read == -1) break
              output.write(buf, 0, read)
              downloaded += read
              if (totalLen > 0L) {
                val pct = ((downloaded * 100L) / totalLen).toInt().coerceIn(0, 100)
                if (pct != lastPct) {
                  lastPct = pct
                  onProgress(pct)
                }
              }
            }
            output.flush()
          }
        }
      } finally {
        activeConn.disconnect()
      }

      // Vérification d'intégrité (identique à Litera OtaApkVerifier)
      val verifyError = verifyApkFile(context, targetFile, expectedSizeBytes, expectedSha256)
      if (verifyError != null) {
        targetFile.delete()
        return@withContext Result.failure(IllegalStateException(verifyError))
      }

      Result.success(targetFile)
    } catch (e: Exception) {
      targetFile.delete()
      Result.failure(e)
    }
  }

  private fun verifyApkFile(
    context: Context,
    apkFile: File,
    expectedSizeBytes: Long,
    expectedSha256: String?
  ): String? {
    if (!apkFile.isFile || apkFile.length() < 4L) return "Fichier APK vide ou incomplet."
    if (expectedSizeBytes > 0L && apkFile.length() != expectedSizeBytes) {
      return "Taille de l'APK inattendue (${apkFile.length()} vs $expectedSizeBytes)."
    }
    val magic = ByteArray(4)
    val read = apkFile.inputStream().use { it.read(magic) }
    if (read < 4 || magic[0] != 0x50.toByte() || magic[1] != 0x4B.toByte() ||
      magic[2] != 0x03.toByte() || magic[3] != 0x04.toByte()
    ) {
      return "Le fichier téléchargé n'est pas une archive APK valide."
    }

    if (!expectedSha256.isNullOrBlank()) {
      val actualSha256 = computeSha256Hex(apkFile)
      if (!actualSha256.equals(expectedSha256.trim(), ignoreCase = true)) {
        return "Empreinte SHA-256 invalide (téléchargement corrompu)."
      }
    }

    val archiveInfo = readPackageArchiveInfo(context.packageManager, apkFile.absolutePath)
      ?: return "Impossible de lire les métadonnées de l'APK."

    if (archiveInfo.packageName != context.packageName) {
      return "Package APK incompatible (${archiveInfo.packageName})."
    }

    val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      archiveInfo.longVersionCode
    } else {
      @Suppress("DEPRECATION")
      archiveInfo.versionCode.toLong()
    }
    if (archiveVersionCode <= APP_VERSION_CODE.toLong()) {
      return "Cet APK (code $archiveVersionCode) n'est pas plus récent que la version installée ($APP_VERSION_CODE)."
    }

    return null
  }

  fun launchApkInstaller(context: Context, apkFile: File): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
      val permIntent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}")
      ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(permIntent)
      return "NEED_PERMISSION"
    }

    val apkUri = FileProvider.getUriForFile(
      context,
      "${context.packageName}.fileprovider",
      apkFile
    )
    val installIntent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(apkUri, "application/vnd.android.package-archive")
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(installIntent)
    return "LAUNCHED"
  }

  fun openReleaseInBrowser(context: Context, downloadUrl: String): Boolean {
    if (!isAllowedDownloadUrl(downloadUrl)) return false
    return runCatching {
      val intent = Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
    }.isSuccess
  }

  private fun computeSha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buf = ByteArray(16 * 1024)
      while (true) {
        val n = input.read(buf)
        if (n == -1) break
        digest.update(buf, 0, n)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  @Suppress("DEPRECATION")
  private fun readPackageArchiveInfo(pm: PackageManager, archivePath: String): PackageInfo? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      pm.getPackageArchiveInfo(archivePath, PackageManager.PackageInfoFlags.of(0L))
    } else {
      pm.getPackageArchiveInfo(archivePath, 0)
    }
  }

  private fun fetchGitHubLatestRelease(): String? {
    val conn = (URL(GITHUB_LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
      requestMethod = "GET"
      connectTimeout = 10000
      readTimeout = 12000
      setRequestProperty("Accept", "application/vnd.github+json")
      setRequestProperty("User-Agent", "GameCheckAndroid/$APP_VERSION")
    }
    return try {
      val code = conn.responseCode
      if (code !in 200..299) return null
      BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
    } finally {
      conn.disconnect()
    }
  }

  private fun parseReleaseJson(rawJson: String): OtaReleaseInfo? {
    val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
    if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) return null
    val tag = obj.optString("tag_name", "").trim()
    val version = normalizeTagVersion(tag) ?: return null
    val assets = obj.optJSONArray("assets") ?: return null

    var matchedAsset: JSONObject? = null
    for (i in 0 until assets.length()) {
      val asset = assets.optJSONObject(i) ?: continue
      val name = asset.optString("name", "").trim()
      val url = asset.optString("browser_download_url", "").trim()
      if ((APK_NAME_REGEX.matches(name) || name.endsWith(".apk", ignoreCase = true)) && isAllowedDownloadUrl(url)) {
        matchedAsset = asset
        if (APK_NAME_REGEX.matches(name)) break
      }
    }
    val apk = matchedAsset ?: return null

    return OtaReleaseInfo(
      tagName = tag,
      version = version,
      title = obj.optString("name", "").trim().ifBlank { "GameCheck v$version" },
      changelog = obj.optString("body", "").trim(),
      fileName = apk.optString("name", "").trim(),
      downloadUrl = apk.optString("browser_download_url", "").trim(),
      sizeBytes = apk.optLong("size", 0L).coerceAtLeast(0L),
      sha256 = extractSha256Hex(apk.optString("digest", ""))
    )
  }
}
