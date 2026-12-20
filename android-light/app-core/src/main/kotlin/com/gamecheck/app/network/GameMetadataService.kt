package com.gamecheck.app.network

import com.gamecheck.app.model.GameCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Moteur natif Android (Kotlin) de recherche approximative et d'enrichissement de jeux vidéo :
 * 1. Wikipedia FR (Infobox Jeu vidéo) -> Titre FR & Synopsis FR
 * 2. Wikipedia EN (Infobox video game + pilicense=any) -> Jaquettes officielles haute résolution
 * 3. Wikidata (P577 Année de sortie + P400 Plateformes)
 * 4. Steam Store Search API FR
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

  suspend fun searchCandidates(rawQuery: String): List<GameCandidate> = withContext(Dispatchers.IO) {
    val cleanQuery = rawQuery.trim()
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
          val cleanTitle = rawTitle.replace(Regex("\\s*\\(jeu vidéo.*?\\)", RegexOption.IGNORE_CASE), "").trim()
          val key = qid.ifEmpty { cleanTitle.lowercase() }
          if (seenKeys.contains(key)) continue
          seenKeys.add(key)

          val origImg = p.optJSONObject("original")?.optString("source", "") ?: ""
          val thumbImg = p.optJSONObject("thumbnail")?.optString("source", "") ?: ""
          val img = when {
            isGoodCoverImage(origImg) -> origImg
            isGoodCoverImage(thumbImg) -> thumbImg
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

    // 2. Wikipedia EN (Infobox video game + pilicense=any pour les vraies jaquettes officielles)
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
            isGoodCoverImage(thumbImg) -> thumbImg
            isGoodCoverImage(origImg) -> origImg
            else -> ""
          }

          if (qid.isNotEmpty()) {
            val existingIdx = candidates.indexOfFirst { it.qid == qid }
            if (existingIdx != -1) {
              val ex = candidates[existingIdx]
              val mergedCover = if (ex.coverUrl.isEmpty() && enImg.isNotEmpty()) enImg else ex.coverUrl
              val mergedYear = if (ex.releaseYear == "N/A") extractYear(ep.optString("extract", "")) else ex.releaseYear
              candidates[existingIdx] = ex.copy(coverUrl = mergedCover, releaseYear = mergedYear)
              continue
            }
          }

          val rawTitle = ep.optString("title", "")
          val cleanEnTitle = rawTitle.replace(Regex("\\s*\\(video game\\)", RegexOption.IGNORE_CASE), "").trim()
          val key = qid.ifEmpty { cleanEnTitle.lowercase() }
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
    val qids = candidates.mapNotNull { it.qid.takeIf { q -> q.isNotBlank() } }.take(8)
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
              var minYear = 9999
              for (j in 0 until p577.length()) {
                val timeStr = p577.optJSONObject(j)
                  ?.optJSONObject("mainsnak")
                  ?.optJSONObject("datavalue")
                  ?.optJSONObject("value")
                  ?.optString("time", "") ?: ""
                val m = Regex("([12]\\d{3})").find(timeStr)
                val yr = m?.groupValues?.get(1)?.toIntOrNull() ?: 9999
                if (yr in 1970..2035 && yr < minYear) {
                  minYear = yr
                }
              }
              if (minYear != 9999) resolvedYear = minYear.toString()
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

    // 4. Steam Store Search API FR
    try {
      val term = URLEncoder.encode(cleanQuery, "UTF-8")
      val steamUrl = "https://store.steampowered.com/api/storesearch/?term=$term&l=french&cc=FR"
      val steamJson = fetchJson(steamUrl)
      val items = steamJson?.optJSONArray("items")
      if (items != null) {
        val maxSteam = minOf(4, items.length())
        for (i in 0 until maxSteam) {
          val item = items.optJSONObject(i) ?: continue
          val appId = item.optInt("id", 0)
          val name = item.optString("name", "").trim()
          if (appId <= 0 || name.isEmpty()) continue
          val steamCover = "https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/$appId/header.jpg"
          val existingIdx = candidates.indexOfFirst { it.title.equals(name, ignoreCase = true) }
          if (existingIdx != -1) {
            val ex = candidates[existingIdx]
            if (ex.coverUrl.isEmpty()) {
              candidates[existingIdx] = ex.copy(coverUrl = steamCover)
            }
          } else {
            candidates.add(
              GameCandidate(
                title = name,
                coverUrl = steamCover,
                synopsis = "",
                releaseYear = "N/A",
                platforms = "PC (Steam)",
                source = "Steam"
              )
            )
          }
        }
      }
    } catch (_: Exception) {}

    candidates.take(8)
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
        setRequestProperty("User-Agent", "GameCheckNativeAndroid/2.0 (Android; Mobile)")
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

  private fun fetchJson(urlStr: String): JSONObject? {
    val raw = fetchUrlText(urlStr) ?: return null
    return try {
      JSONObject(raw)
    } catch (_: Exception) {
      null
    }
  }

  private fun isGoodCoverImage(url: String): Boolean {
    if (url.isBlank()) return false
    val lower = url.lowercase()
    if (lower.contains(".svg")) return false
    if (lower.contains("commons-logo") || lower.contains("question_book") || lower.contains("disambig")) return false
    return true
  }

  private fun cleanSynopsis(txt: String): String {
    val clean = txt.replace(Regex("\\s+"), " ").trim()
    return if (clean.length > 360) clean.substring(0, 357) + "..." else clean
  }

  private fun extractYear(text: String): String {
    val m = Regex("\\b(19[7-9]\\d|20[0-2]\\d)\\b").find(text)
    return m?.groupValues?.get(1) ?: "N/A"
  }
}
