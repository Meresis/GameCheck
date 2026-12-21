package com.gamecheck.app.network

import com.gamecheck.app.model.GameCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer

/**
 * Moteur natif Android (Kotlin) de recherche approximative et d'enrichissement de jeux vidéo :
 * 1. Wikipedia FR (Infobox Jeu vidéo) -> Titre FR & Synopsis FR
 * 2. Wikipedia EN (Infobox video game + pilicense=any) -> Jaquettes Box Art officielles (prioritaires sur les logos)
 * 3. Wikidata (P577 Année de sortie + P400 Plateformes)
 * 4. Steam Store Search API FR (filtré sans OST / DLC / Artbook)
 * 5. Tri par score de pertinence (computeTitleSimilarity) aligné sur Code.gs
 */
object GameMetadataService {

  private val COMMON_PLATFORMS_MAP = mapOf(
    "Q172742" to "NES",
    "Q183259" to "Super Nintendo (SNES)",
    "Q184839" to "Nintendo 64",
    "Q182172" to "GameCube",
    "Q170325" to "Wii",
    "Q56942" to "Wii U",
    "Q19610114" to "Nintendo Switch",
    "Q124653780" to "Nintendo Switch 2",
    "Q186437" to "Game Boy",
    "Q201652" to "Game Boy Color",
    "Q188642" to "Game Boy Advance",
    "Q170323" to "Nintendo DS",
    "Q203597" to "Nintendo 3DS",
    "Q10677" to "PlayStation",
    "Q10680" to "PlayStation 2",
    "Q10683" to "PlayStation 3",
    "Q5014725" to "PlayStation 4",
    "Q63184502" to "PlayStation 5",
    "Q170324" to "PSP",
    "Q188808" to "PS Vita",
    "Q16338" to "PC (Windows)",
    "Q1406" to "PC (Windows)",
    "Q132020" to "Xbox",
    "Q48263" to "Xbox 360",
    "Q13361286" to "Xbox One",
    "Q98973368" to "Xbox Series X/S",
    "Q10676" to "Mega Drive",
    "Q184198" to "Dreamcast",
    "Q200912" to "Sega Saturn",
    "Q209868" to "Master System",
    "Q94" to "Android",
    "Q48493" to "iOS",
    "Q192851" to "Arcade"
  )

  fun normalizeTitle(str: String?): String {
    if (str.isNullOrBlank()) return ""
    val normalized = Normalizer.normalize(str.lowercase(), Normalizer.Form.NFD)
    return normalized
      .replace(Regex("[\\u0300-\\u036f]"), "")
      .replace(Regex("[^a-z0-9\\s]"), " ")
      .replace(Regex("\\s+"), " ")
      .trim()
  }

  fun computeTitleSimilarity(query: String, candidateTitle: String): Int {
    val qNorm = normalizeTitle(query)
    val cNorm = normalizeTitle(candidateTitle)
    if (qNorm.isEmpty() || cNorm.isEmpty()) return 0
    if (qNorm == cNorm) return 100

    var score = 0
    if (cNorm.startsWith(qNorm)) score += 65
    else if (cNorm.contains(qNorm)) score += 45

    val qWords = qNorm.split(" ").filter { it.isNotEmpty() }
    val cWords = cNorm.split(" ").filter { it.isNotEmpty() }
    var matchedWords = 0

    for (w in qWords) {
      if (cWords.contains(w)) {
        matchedWords++
        score += 12
      } else if (cNorm.contains(w)) {
        score += 6
      }
    }

    if (matchedWords == qWords.size) score += 20
    score -= kotlin.math.abs(cWords.size - qWords.size) * 2
    return score
  }

  suspend fun searchCandidates(rawQuery: String): List<GameCandidate> = withContext(Dispatchers.IO) {
    val cleanQuery = rawQuery.trim().replace(Regex("\\s*:\\s*"), ": ").replace(Regex("\\s+"), " ")
    if (cleanQuery.isEmpty()) return@withContext emptyList()

    val candidates = mutableListOf<GameCandidate>()
    val seenKeys = mutableSetOf<String>()

    // 1. Wikipedia FR (Infobox Jeu vidéo)
    try {
      val qEncoded = URLEncoder.encode("hastemplate:\"Infobox Jeu vidéo\" $cleanQuery", "UTF-8")
      val frUrl = "https://fr.wikipedia.org/w/api.php?action=query&generator=search" +
        "&gsrsearch=$qEncoded&gsrlimit=8&prop=pageimages%7Cextracts%7Cpageprops" +
        "&piprop=original%7Cthumbnail&pithumbsize=600&pilicense=any&exintro=1&explaintext=1&exchars=420&format=json"

      val frJson = fetchJson(frUrl)
      val pagesObj = frJson?.optJSONObject("query")?.optJSONObject("pages")
      if (pagesObj != null) {
        val pageList = mutableListOf<JSONObject>()
        val keys = pagesObj.keys()
        while (keys.hasNext()) {
          pagesObj.optJSONObject(keys.next())?.let { pageList.add(it) }
        }
        pageList.sortBy { it.optInt("index", 99) }

        for (p in pageList) {
          val qid = p.optJSONObject("pageprops")?.optString("wikibase_item", "") ?: ""
          val rawTitle = p.optString("title", "")
          val cleanTitle = cleanWikiTitle(rawTitle)
          val key = qid.ifEmpty { normalizeTitle(cleanTitle) }
          if (seenKeys.contains(key)) continue
          seenKeys.add(key)

          val origImg = p.optJSONObject("original")?.optString("source", "") ?: ""
          val thumbImg = p.optJSONObject("thumbnail")?.optString("source", "") ?: ""
          val img = when {
            isGoodCoverImage(thumbImg) && !isLogoImage(thumbImg) -> thumbImg
            isGoodCoverImage(origImg) && !isLogoImage(origImg) -> origImg
            isGoodCoverImage(thumbImg) -> thumbImg
            isGoodCoverImage(origImg) -> origImg
            else -> ""
          }
          val extract = p.optString("extract", "")
          candidates.add(
            GameCandidate(
              title = cleanTitle,
              coverUrl = img,
              synopsis = cleanSynopsis(extract),
              releaseYear = extractYear(extract),
              platforms = "",
              source = "Wikipedia FR",
              qid = qid
            )
          )
        }
      }
    } catch (_: Exception) {}

    // 2. Wikipedia EN (Infobox video game + pilicense=any pour les vraies jaquettes Box Art)
    try {
      val qEncoded = URLEncoder.encode("hastemplate:\"Infobox video game\" $cleanQuery", "UTF-8")
      val enUrl = "https://en.wikipedia.org/w/api.php?action=query&generator=search" +
        "&gsrsearch=$qEncoded&gsrlimit=8&prop=pageimages%7Cextracts%7Cpageprops" +
        "&piprop=original%7Cthumbnail&pithumbsize=600&pilicense=any&exintro=1&explaintext=1&exchars=420&format=json"

      val enJson = fetchJson(enUrl)
      val pagesObj = enJson?.optJSONObject("query")?.optJSONObject("pages")
      if (pagesObj != null) {
        val pageList = mutableListOf<JSONObject>()
        val keys = pagesObj.keys()
        while (keys.hasNext()) {
          pagesObj.optJSONObject(keys.next())?.let { pageList.add(it) }
        }
        pageList.sortBy { it.optInt("index", 99) }

        for (ep in pageList) {
          val qid = ep.optJSONObject("pageprops")?.optString("wikibase_item", "") ?: ""
          val thumbImg = ep.optJSONObject("thumbnail")?.optString("source", "") ?: ""
          val origImg = ep.optJSONObject("original")?.optString("source", "") ?: ""
          val enImg = when {
            isGoodCoverImage(thumbImg) && !isLogoImage(thumbImg) -> thumbImg
            isGoodCoverImage(origImg) && !isLogoImage(origImg) -> origImg
            isGoodCoverImage(thumbImg) -> thumbImg
            isGoodCoverImage(origImg) -> origImg
            else -> ""
          }

          if (qid.isNotEmpty()) {
            val existingIdx = candidates.indexOfFirst { it.qid == qid }
            if (existingIdx != -1) {
              val ex = candidates[existingIdx]
              // Prioriser une vraie jaquette Box Art EN sur un simple logo transparent FR
              val preferEnCover = enImg.isNotEmpty() && (ex.coverUrl.isEmpty() || (isLogoImage(ex.coverUrl) && !isLogoImage(enImg)))
              val mergedCover = if (preferEnCover) enImg else ex.coverUrl
              val mergedYear = if (ex.releaseYear == "N/A") extractYear(ep.optString("extract", "")) else ex.releaseYear
              candidates[existingIdx] = ex.copy(coverUrl = mergedCover, releaseYear = mergedYear)
              continue
            }
          }

          val rawTitle = ep.optString("title", "")
          val cleanEnTitle = cleanWikiTitle(rawTitle)
          val key = qid.ifEmpty { normalizeTitle(cleanEnTitle) }
          if (seenKeys.contains(key)) continue
          seenKeys.add(key)

          val extract = ep.optString("extract", "")
          candidates.add(
            GameCandidate(
              title = cleanEnTitle,
              coverUrl = enImg,
              synopsis = cleanSynopsis(extract),
              releaseYear = extractYear(extract),
              platforms = "",
              source = "Wikipedia EN",
              qid = qid
            )
          )
        }
      }
    } catch (_: Exception) {}

    // 3. Wikidata (Année P577 & Plateformes P400)
    val qids = candidates.mapNotNull { it.qid.takeIf { q -> q.isNotBlank() } }.distinct().take(10)
    if (qids.isNotEmpty()) {
      try {
        val idsParam = URLEncoder.encode(qids.joinToString("|"), "UTF-8")
        val wdUrl = "https://www.wikidata.org/w/api.php?action=wbgetentities&ids=$idsParam&props=claims%7Clabels&languages=fr%7Cen&format=json"
        val wdJson = fetchJson(wdUrl)
        val entities = wdJson?.optJSONObject("entities")
        if (entities != null) {
          for (i in candidates.indices) {
            val cand = candidates[i]
            if (cand.qid.isEmpty()) continue
            val entity = entities.optJSONObject(cand.qid) ?: continue
            val claims = entity.optJSONObject("claims") ?: continue

            var resolvedYear = cand.releaseYear
            val p577 = claims.optJSONArray("P577")
            if (p577 != null && p577.length() > 0) {
              val wdYear = resolveBestWikidataYear(p577)
              if (wdYear != null) {
                resolvedYear = wdYear
              }
            }

            val platNames = mutableListOf<String>()
            val p400 = claims.optJSONArray("P400")
            if (p400 != null) {
              for (j in 0 until p400.length()) {
                val pid = p400.optJSONObject(j)
                  ?.optJSONObject("mainsnak")
                  ?.optJSONObject("datavalue")
                  ?.optJSONObject("value")
                  ?.optString("id", "") ?: ""
                val mapped = COMMON_PLATFORMS_MAP[pid]
                if (mapped != null && !platNames.contains(mapped)) {
                  platNames.add(mapped)
                }
              }
            }

            candidates[i] = cand.copy(
              releaseYear = resolvedYear,
              platforms = if (platNames.isNotEmpty()) platNames.take(5).joinToString(", ") else cand.platforms
            )
          }
        }
      } catch (_: Exception) {}
    }

    // 4. Steam Store Search API FR (filtré sans OST / Soundtracks / DLC / Artbook)
    try {
      val term = URLEncoder.encode(cleanQuery, "UTF-8")
      val steamUrl = "https://store.steampowered.com/api/storesearch/?term=$term&l=french&cc=FR"
      val steamJson = fetchJson(steamUrl)
      val items = steamJson?.optJSONArray("items")
      val wantsExtra = Regex("\\b(soundtrack|ost|artbook|dlc|demo|season pass)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleanQuery)
      if (items != null) {
        var added = 0
        for (i in 0 until items.length()) {
          if (added >= 4) break
          val item = items.optJSONObject(i) ?: continue
          val appId = item.optInt("id", 0)
          val name = item.optString("name", "").trim()
          if (appId <= 0 || name.isEmpty()) continue
          if (!wantsExtra && Regex("\\b(soundtrack|ost|artbook|dlc|demo|season pass)\\b", RegexOption.IGNORE_CASE).containsMatchIn(name)) {
            continue
          }
          val steamCover = "https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/$appId/header.jpg"
          val existingIdx = candidates.indexOfFirst { normalizeTitle(it.title) == normalizeTitle(name) }
          if (existingIdx != -1) {
            val ex = candidates[existingIdx]
            if (ex.coverUrl.isEmpty() || isLogoImage(ex.coverUrl)) {
              candidates[existingIdx] = ex.copy(coverUrl = steamCover)
            }
          } else {
            val steamYear = if (added < 3) fetchSteamReleaseYear(appId) else "N/A"
            candidates.add(
              GameCandidate(
                title = name,
                coverUrl = steamCover,
                synopsis = "",
                releaseYear = steamYear,
                platforms = "PC (Steam)",
                source = "Steam"
              )
            )
            added++
          }
        }
      }
    } catch (_: Exception) {}

    // 5. Tri par pertinence (score de similarité + bonus jaquette réelle)
    candidates
      .sortedByDescending { c ->
        val sim = computeTitleSimilarity(cleanQuery, c.title)
        val steamPenalty = if (c.source == "Steam") -4 else 0
        val coverBonus = if (c.coverUrl.isNotEmpty() && !isLogoImage(c.coverUrl)) 3 else 0
        sim + steamPenalty + coverBonus
      }
      .take(8)
  }

  fun fetchUrlText(urlStr: String): String? {
    var currentUrl = urlStr
    var redirects = 0
    while (redirects < 6) {
      val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        instanceFollowRedirects = false
        connectTimeout = 12000
        readTimeout = 12000
        setRequestProperty("User-Agent", "GameCheckNativeAndroid/4.3 (Android; Mobile)")
        setRequestProperty("Accept", "application/json, text/plain, */*")
      }
      try {
        val code = conn.responseCode
        if (code in 301..308) {
          val location = conn.getHeaderField("Location") ?: return null
          currentUrl = location
          redirects++
          continue
        }
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        if (stream == null) return null
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
      } catch (_: Exception) {
        return null
      } finally {
        conn.disconnect()
      }
    }
    return null
  }

  /**
   * Envoie une requête POST JSON vers Google Apps Script et suit proprement la redirection 302
   * (Google Apps Script répond toujours 302 sur POST vers script.googleusercontent.com en GET).
   */
  fun postJsonText(urlStr: String, jsonBody: String): String? {
    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
      requestMethod = "POST"
      instanceFollowRedirects = false
      doOutput = true
      connectTimeout = 12000
      readTimeout = 15000
      setRequestProperty("User-Agent", "GameCheckNativeAndroid/4.3 (Android; Mobile)")
      setRequestProperty("Content-Type", "application/json; charset=UTF-8")
      setRequestProperty("Accept", "application/json, text/plain, */*")
    }
    try {
      OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
        writer.write(jsonBody)
        writer.flush()
      }
      val code = conn.responseCode
      if (code in 301..308) {
        val location = conn.getHeaderField("Location") ?: return null
        conn.disconnect()
        return fetchUrlText(location)
      }
      val stream = if (code in 200..299) conn.inputStream else conn.errorStream
      if (stream == null) return null
      return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
    } catch (_: Exception) {
      return null
    } finally {
      conn.disconnect()
    }
  }

  private fun fetchJson(urlStr: String): JSONObject? {
    val raw = fetchUrlText(urlStr) ?: return null
    return try {
      JSONObject(raw)
    } catch (_: Exception) {
      null
    }
  }

  private fun cleanWikiTitle(title: String): String {
    val remakeMatch = Regex("\\((\\d{4})\\s+(?:video game|jeu vidéo)\\)", RegexOption.IGNORE_CASE).find(title)
    if (remakeMatch != null) {
      return title.replace(remakeMatch.value, "(${remakeMatch.groupValues[1]})").trim()
    }
    return title.replace(Regex("\\s*\\((?:jeu vidéo|video game).*?\\)", RegexOption.IGNORE_CASE), "").trim()
  }

  private fun isGoodCoverImage(url: String): Boolean {
    if (url.isBlank()) return false
    val lower = url.lowercase()
    if (lower.contains(".svg")) return false
    if (lower.contains("commons-logo") || lower.contains("question_book") || lower.contains("disambig")) return false
    return true
  }

  private fun isLogoImage(url: String): Boolean {
    val lower = url.lowercase()
    return lower.contains("logo") || lower.contains("wordmark")
  }

  private fun cleanSynopsis(txt: String): String {
    val clean = txt
      .replace(Regex("\\s*\\([^()]*[\\u3000-\\u30ff\\u4e00-\\u9faf][^()]*\\)"), "")
      .replace(Regex("\\s+"), " ")
      .trim()
    if (clean.length <= 360) return clean
    val cut = clean.substring(0, 360).replace(Regex("\\s+\\S*$"), "").trimEnd('.', ',', ';', ':', ' ')
    return "$cut…"
  }

  /**
   * Extrait la meilleure année de sortie Wikidata P577 :
   * 1. Ignore les claims deprecated.
   * 2. Priorise les claims de rang "preferred" (ex: date de sortie officielle vs date d'annonce).
   * 3. Parmi les claims de même rang, priorise ceux ayant une précision au jour exact (precision >= 11, YYYY-MM-DD)
   *    plutôt qu'une année approximative/prévisionnelle (precision == 9, ex: +2022-00-00 pour Tears of the Kingdom).
   */
  private fun resolveBestWikidataYear(p577: org.json.JSONArray): String? {
    val preferredExact = mutableListOf<Int>()
    val preferredAny = mutableListOf<Int>()
    val normalExact = mutableListOf<Int>()
    val normalAny = mutableListOf<Int>()

    for (j in 0 until p577.length()) {
      val claimObj = p577.optJSONObject(j) ?: continue
      val rank = claimObj.optString("rank", "normal")
      if (rank == "deprecated") continue
      val valObj = claimObj.optJSONObject("mainsnak")?.optJSONObject("datavalue")?.optJSONObject("value") ?: continue
      val timeStr = valObj.optString("time", "")
      val precision = valObj.optInt("precision", 9)
      val m = Regex("([12]\\d{3})").find(timeStr) ?: continue
      val yr = m.groupValues[1].toIntOrNull() ?: continue
      if (yr !in 1970..2035) continue

      val isExactDay = precision >= 11 && !timeStr.contains("-00-00")
      if (rank == "preferred") {
        preferredAny.add(yr)
        if (isExactDay) preferredExact.add(yr)
      } else {
        normalAny.add(yr)
        if (isExactDay) normalExact.add(yr)
      }
    }

    val chosen = when {
      preferredExact.isNotEmpty() -> preferredExact.min()
      preferredAny.isNotEmpty() -> preferredAny.min()
      normalExact.isNotEmpty() -> normalExact.min()
      normalAny.isNotEmpty() -> normalAny.min()
      else -> null
    }
    return chosen?.toString()
  }

  /**
   * Fallback Steam appdetails pour récupérer l'année de sortie réelle des jeux trouvés uniquement sur Steam (ex: Ni no Kuni).
   */
  private fun fetchSteamReleaseYear(appId: Int): String {
    if (appId <= 0) return "N/A"
    return try {
      val url = "https://store.steampowered.com/api/appdetails?appids=$appId&filters=release_date&l=english"
      val json = fetchJson(url) ?: return "N/A"
      val appObj = json.optJSONObject(appId.toString()) ?: return "N/A"
      if (!appObj.optBoolean("success", false)) return "N/A"
      val dateStr = appObj.optJSONObject("data")?.optJSONObject("release_date")?.optString("date", "") ?: ""
      extractYear(dateStr)
    } catch (_: Exception) {
      "N/A"
    }
  }

  private fun extractYear(text: String): String {
    val m = Regex("\\b(19[7-9]\\d|20[0-2]\\d)\\b").find(text)
    return m?.groupValues?.get(1) ?: "N/A"
  }
}
