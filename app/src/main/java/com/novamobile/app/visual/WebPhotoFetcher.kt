package com.novamobile.app.visual

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class WebPhotoFetcher(private val context: Context) {

    companion object {
        private const val USER_AGENT =
            "NovaMobile/1.0 (Android; Lightweight Personal AI Assistant; contact@novamobile.local)"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun fetchPhotosForTopic(topic: String, maxCount: Int = 4): List<VisualPhoto> =
        withContext(Dispatchers.IO) {
            if (topic.isBlank() || !isOnline()) return@withContext emptyList()

            val results = mutableListOf<VisualPhoto>()
            val seenUrls = HashSet<String>()

            // 1. Primary: Wikipedia REST Summary API
            fetchWikipediaSummaryPhoto(topic)?.let { photo ->
                if (seenUrls.add(photo.thumbUrl)) results.add(photo)
            }

            // 2. Primary: Wikimedia Commons MediaWiki Search API (640px thumbnails)
            if (results.size < maxCount) {
                val commons = fetchWikimediaCommonsPhotos(topic, maxCount - results.size)
                for (p in commons) {
                    if (results.size >= maxCount) break
                    if (seenUrls.add(p.thumbUrl)) results.add(p)
                }
            }

            // 3. Secondary Fallback: Openverse Public Image API (zero API key required)
            if (results.isEmpty()) {
                val openverse = fetchOpenversePhotos(topic, maxCount)
                for (p in openverse) {
                    if (results.size >= maxCount) break
                    if (seenUrls.add(p.thumbUrl)) results.add(p)
                }
            }

            results
        }

    private fun isOnline(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    private fun fetchWikipediaSummaryPhoto(topic: String): VisualPhoto? {
        return try {
            val slug = resolveWikipediaTitle(topic) ?: topic.trim().replace(' ', '_')
            val encoded = URLEncoder.encode(slug, "UTF-8").replace("+", "%20")
            val url = "https://en.wikipedia.org/api/rest_v1/page/summary/$encoded"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = resp.body?.bytes()?.toString(StandardCharsets.UTF_8) ?: return null
                val obj = JSONObject(json)
                val thumb = obj.optJSONObject("thumbnail")?.optString("source").orEmpty()
                val orig = obj.optJSONObject("originalimage")?.optString("source").orEmpty()
                if (thumb.isBlank()) return null

                val title = obj.optString("title", topic)
                val extract = obj.optString("description", "").ifBlank {
                    obj.optString("extract", "").take(140)
                }
                val pageUrl = obj.optJSONObject("content_urls")
                    ?.optJSONObject("desktop")
                    ?.optString("page")
                    .orEmpty()
                    .ifBlank { "https://en.wikipedia.org/wiki/$encoded" }

                VisualPhoto(
                    thumbUrl = thumb,
                    fullUrl = orig.ifBlank { thumb },
                    title = title,
                    caption = extract,
                    sourceUrl = pageUrl
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveWikipediaTitle(topic: String): String? {
        return try {
            val q = URLEncoder.encode(topic, "UTF-8")
            val url = "https://en.wikipedia.org/w/api.php?action=opensearch&search=$q&limit=1&namespace=0&format=json"
            val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.bytes()?.toString(StandardCharsets.UTF_8) ?: return null
                val arr = JSONArray(body)
                val titles = arr.optJSONArray(1)
                if (titles != null && titles.length() > 0) {
                    titles.optString(0).replace(' ', '_')
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchWikimediaCommonsPhotos(topic: String, limit: Int): List<VisualPhoto> {
        val list = mutableListOf<VisualPhoto>()
        try {
            val q = URLEncoder.encode(topic, "UTF-8")
            val url = "https://commons.wikimedia.org/w/api.php" +
                "?action=query&generator=search&gsrnamespace=6&gsrsearch=$q&gsrlimit=${limit + 4}" +
                "&prop=imageinfo&iiprop=url|extmetadata&iiurlwidth=640&format=json"

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return list
                val body = resp.body?.bytes()?.toString(StandardCharsets.UTF_8) ?: return list
                val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages") ?: return list

                val keys = pages.keys()
                while (keys.hasNext() && list.size < limit) {
                    val page = pages.optJSONObject(keys.next()) ?: continue
                    val rawTitle = page.optString("title", "").removePrefix("File:")
                    val lowerTitle = rawTitle.lowercase()
                    if (lowerTitle.endsWith(".pdf") || lowerTitle.endsWith(".ogg") ||
                        lowerTitle.endsWith(".ogv") || lowerTitle.endsWith(".webm") ||
                        lowerTitle.endsWith(".djvu") || lowerTitle.endsWith(".mp3") ||
                        lowerTitle.endsWith(".wav")
                    ) continue

                    val infoArr = page.optJSONArray("imageinfo") ?: continue
                    if (infoArr.length() == 0) continue
                    val info = infoArr.getJSONObject(0)
                    val thumbUrl = info.optString("thumburl", "").ifBlank { info.optString("url", "") }
                    val fullUrl = info.optString("thumburl", "").ifBlank { info.optString("url", "") }
                    val descUrl = info.optString("descriptionurl", "https://commons.wikimedia.org")
                    if (thumbUrl.isBlank()) continue

                    val rawDesc = info.optJSONObject("extmetadata")
                        ?.optJSONObject("ImageDescription")
                        ?.optString("value", "")
                        .orEmpty()
                        .replace(Regex("<[^>]*>"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()

                    list.add(
                        VisualPhoto(
                            thumbUrl = thumbUrl,
                            fullUrl = fullUrl,
                            title = rawTitle.substringBeforeLast('.').replace('_', ' ').take(80),
                            caption = rawDesc.ifBlank { "Wikimedia Commons • $topic" }.take(160),
                            sourceUrl = descUrl
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun fetchOpenversePhotos(topic: String, limit: Int): List<VisualPhoto> {
        val list = mutableListOf<VisualPhoto>()
        try {
            val q = URLEncoder.encode(topic, "UTF-8")
            val url = "https://api.openverse.org/v1/images/?q=$q&page_size=$limit"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return list
                val body = resp.body?.bytes()?.toString(StandardCharsets.UTF_8) ?: return list
                val results = JSONObject(body).optJSONArray("results") ?: return list
                for (i in 0 until results.length()) {
                    if (list.size >= limit) break
                    val item = results.optJSONObject(i) ?: continue
                    val thumb = item.optString("thumbnail", "").ifBlank { item.optString("url", "") }
                    val full = item.optString("url", "").ifBlank { thumb }
                    if (thumb.isBlank()) continue

                    val title = item.optString("title", topic).ifBlank { topic }
                    val creator = item.optString("creator", "Openverse")
                    val license = item.optString("license", "CC").uppercase()
                    val source = item.optString("foreign_landing_url", full)

                    list.add(
                        VisualPhoto(
                            thumbUrl = thumb,
                            fullUrl = full,
                            title = title.take(80),
                            caption = "By $creator ($license)",
                            sourceUrl = source
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }
}
