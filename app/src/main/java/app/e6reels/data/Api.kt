package app.e6reels.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Credentials
import okhttp3.Dispatcher
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** [detail] is e621's own explanation, when it gave one (e.g. why a comment was refused). */
class ApiException(val code: Int, val detail: String? = null) : IOException("e621 returned HTTP $code")

const val USER_AGENT = "Penumbra/1.0 (personal Android client)"

/** An e621 account: the user name and an API key made at e621.net → Account → Manage API access. */
data class E621Account(val user: String, val apiKey: String)

/** e621 asks for at most ~1-2 requests per second. */
private class RateLimitInterceptor(private val minIntervalMs: Long) : Interceptor {
    private var last = 0L

    @Synchronized
    override fun intercept(chain: Interceptor.Chain): Response {
        val wait = last + minIntervalMs - System.currentTimeMillis()
        if (wait > 0) Thread.sleep(wait)
        last = System.currentTimeMillis()
        return chain.proceed(chain.request())
    }
}

private class UserAgentInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
}

/** Signs API requests to e621.net with the account, when there is one (never the CDN's media requests). */
private class AuthInterceptor(private val account: () -> E621Account?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val c = account()
        if (c == null || req.url.host != "e621.net" || req.header("Authorization") != null) return chain.proceed(req)
        return chain.proceed(req.newBuilder().header("Authorization", Credentials.basic(c.user, c.apiKey)).build())
    }
}

/**
 * Client for images/videos from the CDN (no rate limit needed). OkHttp runs at most 5 queued requests per host
 * by default, which made a grid of thumbnails (plus the feed's prefetching) load five at a time; the CDN takes
 * many at once over one HTTP/2 connection.
 */
fun buildMediaClient(): OkHttpClient =
    OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16; maxRequests = 32 })
        .addInterceptor(UserAgentInterceptor())
        .build()

class E621Api(mediaClient: OkHttpClient) {
    /** The signed-in account; null = anonymous. */
    @Volatile var account: E621Account? = null

    private val client = mediaClient.newBuilder()
        .addInterceptor(AuthInterceptor { account })
        .addInterceptor(RateLimitInterceptor(550)) // e621 allows 2 per second
        .build()
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private suspend fun call(request: Request): String = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw ApiException(resp.code, errorDetail(body))
            body
        }
    }

    private suspend fun get(url: String): String = retrying { call(Request.Builder().url(url).build()) }

    /**
     * Reads (GET) are retried twice when the network fails (timeout, unreachable, DNS), 0.8 s and 2 s apart:
     * a moment of bad Wi-Fi or a switch to mobile data used to leave the feed on "No connection" until the
     * user tapped "Try again". An answer from e621 (even an error code) is never retried here.
     */
    private suspend fun <T> retrying(block: suspend () -> T): T {
        var wait = 800L
        repeat(2) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                throw e
            } catch (e: IOException) {
                delay(wait)
                wait = wait * 5 / 2
            }
        }
        return block()
    }

    /** Decodes the response straight from the network stream, without first holding it all as one String. */
    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun <T> getDecoded(url: String, deserializer: DeserializationStrategy<T>): T = retrying {
        withContext(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw ApiException(resp.code, errorDetail(resp.body?.string().orEmpty()))
                val body = resp.body ?: throw IOException("Empty response")
                json.decodeFromStream(deserializer, body.byteStream())
            }
        }
    }

    /** e621 explains refusals as {"message": ...}, {"reason": ...} or {"errors": {"field": ["..."]}}. */
    private fun errorDetail(body: String): String? = try {
        val o = json.parseToJsonElement(body).jsonObject
        (o["message"] ?: o["reason"])?.jsonPrimitive?.contentOrNull
            ?: o["errors"]?.jsonObject?.values?.flatMap { v -> v.jsonArray.map { it.jsonPrimitive.content } }?.joinToString(" ")
    } catch (e: Exception) {
        null
    }

    /** 50 a page: fewer round trips (each waits its turn under the rate limit), still quick to parse. */
    suspend fun posts(tags: String, page: Int, limit: Int = 50): List<PostDto> {
        val url = "https://e621.net/posts.json".toHttpUrl().newBuilder()
            .addQueryParameter("tags", tags)
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("page", page.toString())
            .addQueryParameter("mode", "extended") // tags grouped by category
            .build()
        return getDecoded(url.toString(), ListSerializer(PostDto.serializer()))
    }

    suspend fun autocomplete(query: String): List<TagSuggestion> {
        val url = "https://e621.net/tags/autocomplete.json".toHttpUrl().newBuilder()
            .addQueryParameter("search[name_matches]", query)
            .addQueryParameter("expiry", "7")
            .build()
        return json.decodeFromString(ListSerializer(TagSuggestion.serializer()), get(url.toString()))
    }

    /**
     * Post counts of up to 100 tags in one request (the autocomplete endpoint takes one tag at a time).
     * Tags e621 doesn't know are simply missing from the result.
     */
    suspend fun tagCounts(names: List<String>): Map<String, Int> {
        val usable = names.filter { ',' !in it }.take(100)
        if (usable.isEmpty()) return emptyMap()
        val url = "https://e621.net/tags.json".toHttpUrl().newBuilder()
            .addQueryParameter("search[name]", usable.joinToString(","))
            .addQueryParameter("limit", "100")
            .build()
        val array = json.parseToJsonElement(get(url.toString())) as? JsonArray ?: return emptyMap()
        return json.decodeFromJsonElement(ListSerializer(TagCountDto.serializer()), array).associate { it.name to it.postCount }
    }

    /** Checks an account without keeping it: true if e621 accepts the name and key. */
    suspend fun checkLogin(c: E621Account): Boolean {
        val url = "https://e621.net/favorites.json?limit=1"
        return try {
            call(Request.Builder().url(url).header("Authorization", Credentials.basic(c.user, c.apiKey)).build())
            true
        } catch (e: ApiException) {
            if (e.code == 401 || e.code == 403) false else throw e
        }
    }

    suspend fun favorite(postId: Int) {
        try {
            call(Request.Builder().url("https://e621.net/favorites.json").post(FormBody.Builder().add("post_id", "$postId").build()).build())
        } catch (e: ApiException) {
            if (e.code != 422) throw e // 422 = already a favorite
        }
    }

    suspend fun unfavorite(postId: Int) {
        try {
            call(Request.Builder().url("https://e621.net/favorites/$postId.json").delete().build())
        } catch (e: ApiException) {
            if (e.code != 404 && e.code != 422) throw e // not a favorite anyway
        }
    }

    /** The post's visible comments, newest first. */
    suspend fun comments(postId: Int): List<CommentDto> {
        val url = "https://e621.net/comments.json".toHttpUrl().newBuilder()
            .addQueryParameter("group_by", "comment")
            .addQueryParameter("search[post_id]", "$postId")
            .addQueryParameter("limit", "100")
            .build()
        // no comments comes back as {"comments": []} rather than []
        val element = json.parseToJsonElement(get(url.toString()))
        val array = (element as? JsonArray) ?: return emptyList()
        return json.decodeFromJsonElement(ListSerializer(CommentDto.serializer()), array).filterNot { it.isHidden }
    }

    suspend fun postComment(postId: Int, body: String) {
        val form = FormBody.Builder().add("comment[post_id]", "$postId").add("comment[body]", body).build()
        call(Request.Builder().url("https://e621.net/comments.json").post(form).build())
    }

    suspend fun pool(id: Int): PoolDto = getDecoded("https://e621.net/pools/$id.json", PoolDto.serializer())

    /** Active aliases among [names]: what e621 turns each of them into (an alias never shows on a post). */
    suspend fun aliases(names: List<String>): List<TagAliasDto> {
        if (names.isEmpty()) return emptyList()
        val url = "https://e621.net/tag_aliases.json".toHttpUrl().newBuilder()
            .addQueryParameter("search[antecedent_name]", names.joinToString(","))
            .addQueryParameter("search[status]", "active")
            .addQueryParameter("limit", "${names.size}")
            .build()
        val array = json.parseToJsonElement(get(url.toString())) as? JsonArray ?: return emptyList()
        return json.decodeFromJsonElement(ListSerializer(TagAliasDto.serializer()), array)
    }
}

/** e621 refuses a search with more than 40 tags (metatags like order: and rating: count too). */
const val MAX_QUERY_TAGS = 40

/**
 * Turns the active list + global filters into an e621 search string. Blocked tags go in as far as the
 * 40-tag limit allows (the list's own first, then the global ones); the feed also drops blocked posts
 * itself, so a block past the limit still works.
 */
fun buildQuery(s: FeedSettings, list: TagList?, globalBlocked: List<String> = emptyList()): String {
    val include = mutableListOf<String>()
    if (list != null) {
        val any = list.anyMode && list.include.size > 1
        include += list.include.map { if (any) "~$it" else it }
    }
    val filters = mutableListOf<String>()
    when (s.ratings.size) {
        1 -> filters += "rating:${s.ratings.first()}"
        2 -> filters += "-rating:${listOf("s", "q", "e").first { it !in s.ratings }}"
    }
    s.media.tag?.let { filters += it }
    if (s.minScore > 0) filters += "score:>=${s.minScore}"
    s.sort.order?.let { filters += it }
    filters += "-type:swf"

    val included = list?.include.orEmpty()
    val blocked = (list?.blocked.orEmpty() + globalBlocked).distinct().filter { it !in included }
    val room = (MAX_QUERY_TAGS - include.size - filters.size).coerceAtLeast(0)
    return (include + blocked.take(room).map { "-$it" } + filters).joinToString(" ")
}

/** True when the post carries any of the [blocked] tags, in any category. */
fun PostDto.hasAnyTag(blocked: Set<String>): Boolean {
    if (blocked.isEmpty()) return false
    val t = tags ?: return false
    return listOf(t.general, t.species, t.character, t.copyright, t.artist, t.meta, t.lore)
        .any { group -> group.any { it in blocked } }
}

/** Same check on an already mapped post (its tags plus artists). */
fun Post.hasAnyTag(blocked: Set<String>): Boolean =
    blocked.isNotEmpty() && (tags.any { it in blocked } || artists.any { it in blocked })
