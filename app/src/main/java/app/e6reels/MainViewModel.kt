package app.e6reels

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.e6reels.data.ApiException
import app.e6reels.data.CommentDto
import app.e6reels.data.E621Account
import app.e6reels.data.Pool
import app.e6reels.data.PostDto
import app.e6reels.data.PoolDto
import app.e6reels.data.DislikedEntity
import app.e6reels.data.FOR_YOU_ID
import app.e6reels.data.OfflineLimit
import app.e6reels.data.SEARCH_ID
import app.e6reels.data.SeenEntity
import app.e6reels.data.saveToDevice
import app.e6reels.data.toHistory
import app.e6reels.data.FeedSettings
import app.e6reels.data.LikedEntity
import app.e6reels.data.Post
import app.e6reels.data.TagList
import app.e6reels.data.TagMark
import app.e6reels.data.TagSuggestion
import app.e6reels.data.autoBlocked
import app.e6reels.data.VideoQuality
import app.e6reels.data.normalizeTag
import app.e6reels.data.toPost
import app.e6reels.data.buildForYou
import app.e6reels.data.rankTags
import app.e6reels.data.tagsMissingCounts
import app.e6reels.data.GifLimit
import app.e6reels.data.buildQuery
import app.e6reels.data.hasAnyTag
import app.e6reels.data.toEntity
import app.e6reels.data.toModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

data class FeedState(
    val posts: List<Post> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val endReached: Boolean = false,
    /** Bumps every time the feed restarts (filters changed), so the UI can jump back to the top. */
    val generation: Int = 0,
)

/** A short message for the snackbar; [undo], when present, becomes its "Undo" action. */
data class UiMessage(val text: String, val undo: (() -> Unit)? = null)

@Serializable
private data class BackupList(val name: String, val include: List<String>, val blocked: List<String>, val anyMode: Boolean)

/** Everything that is the user's: likes, lists and the "For you" tweaks (v1 files only had likes). */
@Serializable
private data class BackupFile(
    val version: Int = 2,
    val name: String = "",
    val likes: List<LikedEntity>,
    val lists: List<BackupList> = emptyList(),
    val forYouPinned: List<String> = emptyList(),
    val forYouBlocked: List<String> = emptyList(),
)

/** The comments sheet of one post. */
data class CommentsState(
    val postId: Int,
    val loading: Boolean = true,
    val comments: List<CommentDto> = emptyList(),
    val error: String? = null,
    val sending: Boolean = false,
    val sendError: String? = null,
)

/** A pool (comic, series) being opened or read; [startPostId] is the page to open at. */
data class PoolState(val poolId: Int, val startPostId: Int, val pool: Pool? = null, val error: String? = null)

/** The list tags go to when none is active. Older versions named it in Portuguese; it is renamed once. */
private const val DEFAULT_LIST = "My feed"
private const val OLD_DEFAULT_LIST = "Meu feed"

private const val SEEN_KEEP = 20_000
private const val HISTORY_KEEP = 500

private const val MAX_PAGE = 750
private const val COMMENTS_FRESH_MS = 2 * 60_000L
private val backupJson = Json { ignoreUnknownKeys = true; prettyPrint = true }

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as E6App).container
    private val dao = c.db.liked()

    // ---- local account ----
    val profileName: StateFlow<String> = c.prefs.profileName.stateIn(viewModelScope, SharingStarted.Eagerly, "Guest")

    /** null while DataStore is loading, so the age gate doesn't flash. */
    val adultOk: StateFlow<Boolean?> =
        c.prefs.adultOk.map<Boolean, Boolean?> { it }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val settings: StateFlow<FeedSettings> =
        c.prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, FeedSettings())

    val lists: StateFlow<List<TagList>> = c.db.lists().all()
        .map { list -> list.map { it.toModel() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The list the feed is built from; null = whole site. */
    val activeList: StateFlow<TagList?> = combine(lists, settings) { all, s ->
        when (s.activeListId) {
            FOR_YOU_ID -> TagList(FOR_YOU_ID, "For you")
            SEARCH_ID -> searchList(s.searchTags)
            else -> all.firstOrNull { it.id == s.activeListId }
        }
    }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Liked posts, pointing at the copies kept on the phone when they exist. */
    val likes: StateFlow<List<Post>> = combine(dao.all(), c.likedStore.version) { list, _ -> list }
        .map { list -> list.map { c.likedStore.resolve(it.toPost()) } }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The last posts that were on screen in the feed, newest first. */
    // Only while the profile is on screen: every swipe in the feed writes to these tables, and an always-on
    // subscription would reload and convert the whole history (up to 500 posts) on each swipe.
    val history: StateFlow<List<Post>> = c.db.history().all()
        .map { list -> list.map { it.toPost() } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val seenCount: StateFlow<Int> = c.db.seen().count().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val dislikes: StateFlow<List<Post>> = c.db.disliked().all()
        .map { list -> list.map { it.toPost() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val offlineLimit: StateFlow<OfflineLimit> = c.prefs.offlineLimit.stateIn(viewModelScope, SharingStarted.Eagerly, OfflineLimit.MB500)

    private val _offlineUsage = MutableStateFlow(0L)

    /** Bytes taken by liked media kept on the phone. */
    val offlineUsage: StateFlow<Long> = _offlineUsage.asStateFlow()

    val likedIds: StateFlow<Set<Int>> = likes
        .map { list -> list.mapTo(HashSet()) { it.id } as Set<Int> }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** The e621 account the app signs in with; null = anonymous. */
    val account: StateFlow<E621Account?> = c.prefs.account
        .map { it.also { acc -> c.api.account = acc } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _syncStatus = MutableStateFlow<String?>(null)

    /** What the favorites sync is doing right now; null when it isn't running. */
    val syncStatus: StateFlow<String?> = _syncStatus.asStateFlow()
    private var syncJob: Job? = null

    /** Tag aliases already looked up (tag -> the tag e621 uses instead). */
    private val aliases: StateFlow<Map<String, String>> =
        c.prefs.aliases.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** The tag posts actually carry: e621 replaces an alias with its target, so a block must use the target. */
    private fun resolve(tag: String) = aliases.value[tag] ?: tag

    /** Comments already fetched, by post, with when: reopening a post's comments soon after needs no request. */
    private val commentsCache = object : LinkedHashMap<Int, Pair<Long, List<CommentDto>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Pair<Long, List<CommentDto>>>?) = size > 30
    }

    /** Pools already opened (their pages rarely change while the app is open). */
    private val poolCache = object : LinkedHashMap<Int, Pair<PoolDto, Map<Int, PostDto>>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Pair<PoolDto, Map<Int, PostDto>>>?) = size > 8
    }

    private val _comments = MutableStateFlow<CommentsState?>(null)
    val comments: StateFlow<CommentsState?> = _comments.asStateFlow()
    private var commentsJob: Job? = null

    private val _pool = MutableStateFlow<PoolState?>(null)
    val pool: StateFlow<PoolState?> = _pool.asStateFlow()
    private var poolJob: Job? = null

    /** Post counts per tag (cached), used to weigh specific tastes above broad ones. */
    private val tagCounts: StateFlow<Map<String, Int>> =
        c.prefs.tagCounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** The user's tastes, best first: counted over their likes, rarer tags weigh more. */
    val topTags: StateFlow<List<String>> = combine(likes, tagCounts, dislikes) { list, counts, bad ->
        rankTags(list, counts, bad).take(12).map { it.first }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The user's own tweaks to "For you" (pinned = include, blocked). */
    val forYouAdjust: StateFlow<TagList> = c.prefs.forYouAdjust
        .stateIn(viewModelScope, SharingStarted.Eagerly, TagList(FOR_YOU_ID, "For you"))

    /** Every blocked tag: the ones you blocked ("For you" and your lists) plus the ones "For you" blocked by itself. */
    val blockedTags: StateFlow<List<String>> = combine(forYouAdjust, lists, dislikes, likes) { adjust, all, bad, liked ->
        (adjust.blocked + all.flatMap { it.blocked } + autoBlocked(liked, bad)).distinct()
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 8)
    val messages: SharedFlow<UiMessage> = _messages.asSharedFlow()

    // ---- feed ----
    private val _feed = MutableStateFlow(FeedState())
    val feed: StateFlow<FeedState> = _feed.asStateFlow()

    private var page = 1
    private val seen = HashSet<Int>() // this feed session, for de-duplication

    /** Every post ever shown (loaded from the database at start), to skip repeats across sessions. */
    private val seenBefore = HashSet<Int>()
    private var seenLoaded = false
    private var hideSeen = true
    private var gifLimit = GifLimit.MB3
    private var seenInserts = 0
    private var job: Job? = null
    private var query = ""
    private var excludeLiked = false

    /** The list the current query was built from, so its own blocks and includes count in [blocked]. */
    private var queryList: TagList? = null

    /** Tags no post in the feed may carry, kept up to date as the user blocks and unblocks. */
    @Volatile private var blocked: Set<String> = emptySet()

    private fun blockedFor(list: TagList?, global: List<String>): Set<String> =
        (global + list?.blocked.orEmpty().map(::resolve)).toSet() - list?.include.orEmpty().map(::resolve).toSet()
    private var videoQuality = VideoQuality.P480

    private val _forYouNow = MutableStateFlow<List<String>>(emptyList())

    /** The tags "For you" drew for the current feed, so the user can see why they see what they see. */
    val forYouNow: StateFlow<List<String>> = _forYouNow.asStateFlow()

    /**
     * "For you" is re-drawn from the likes only when the feed (re)starts, never live:
     * liking a post must not rebuild the feed under the user's finger.
     */
    private suspend fun computeQuery(s: FeedSettings, all: List<TagList>): String {
        val forYou = s.activeListId == FOR_YOU_ID
        videoQuality = s.videoQuality
        hideSeen = s.hideSeen
        gifLimit = s.gifLimit
        excludeLiked = forYou
        if (!seenLoaded) {
            seenBefore += c.db.seen().ids()
            seenLoaded = true
        }
        // the first page must already be signed in: e621 hides some posts from anonymous users
        c.api.account = c.prefs.account.first()
        c.prefs.aliases.first()
        val adjust = c.prefs.forYouAdjust.first()
        val liked = dao.snapshot().map { it.toPost() }
        val bad = c.db.disliked().snapshot().map { it.toPost() }
        val globalBlocked = (adjust.blocked + all.flatMap { it.blocked } + autoBlocked(liked, bad)).map(::resolve).distinct()
        val list = when (s.activeListId) {
            FOR_YOU_ID -> {
                buildForYou(
                    liked,
                    c.prefs.tagCounts.first(),
                    adjust.include,
                    globalBlocked,
                    bad,
                ).also { _forYouNow.value = it.include }
            }
            SEARCH_ID -> searchList(s.searchTags)
            else -> all.firstOrNull { it.id == s.activeListId }
        }
        queryList = list
        blocked = blockedFor(list, globalBlocked)
        return buildQuery(s, list, globalBlocked)
    }

    init {
        viewModelScope.launch {
            combine(c.prefs.settings, c.db.lists().all()) { s, all ->
                s to all.map { it.toModel() }
            }.distinctUntilChanged { old, new ->
                // For You depends on the likes, not on the lists table: ignore list edits while it is active
                old.first == new.first && (old.first.activeListId == FOR_YOU_ID || old.second == new.second)
            }.collect { (s, all) ->
                query = computeQuery(s, all)
                restartFeed()
            }
        }
    }

    init {
        // A block takes effect at once, in every feed: the search can't always carry every blocked tag
        // (e621 allows 40) and "For you" only rebuilds its search on refresh, so the feed filters too.
        // Posts already on screen or scrolled past stay, so the pager doesn't jump under the finger.
        viewModelScope.launch {
            combine(blockedTags, aliases) { raw, _ -> raw.map(::resolve) }.collect { global ->
                blocked = blockedFor(queryList, global)
                val now = blocked
                if (now.isEmpty()) return@collect
                _feed.update { f -> f.copy(posts = f.posts.filter { it.id in seenBefore || !it.hasAnyTag(now) }) }
            }
        }
    }

    init {
        // Look up blocked tags that may be aliases (e.g. "dog" is shown on posts as "domestic_dog"), once each.
        viewModelScope.launch {
            blockedTags.collectLatest { raw ->
                val known = c.prefs.aliases.first()
                val missing = raw.filter { it !in known }
                if (missing.isEmpty()) return@collectLatest
                val found = HashMap(known)
                for (batch in missing.chunked(40)) {
                    val result = try {
                        c.api.aliases(batch)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        return@collectLatest // offline: try again next time the blocks change
                    }
                    val map = result.associate { it.antecedent to it.consequent }
                    batch.forEach { found[it] = map[it] ?: it }
                }
                c.prefs.saveAliases(found)
            }
        }
        // signing in or out changes which posts e621 shows: start the feed over
        viewModelScope.launch {
            c.prefs.account.map { it?.user }.distinctUntilChanged().drop(1).collect { refreshFeed() }
        }
    }

    init {
        // Learn how broad each liked tag is (one request for all of them, cached forever).
        // Runs quietly after the feed has started; the next feed refresh benefits.
        viewModelScope.launch {
            combine(likes, tagCounts) { l, counts -> tagsMissingCounts(l, counts) }
                .distinctUntilChanged()
                .collectLatest { missing ->
                    if (missing.isEmpty()) return@collectLatest
                    delay(4_000)
                    val counts = try {
                        c.api.tagCounts(missing)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        return@collectLatest // offline or rate limited: try again next time
                    }
                    val updated = tagCounts.value.toMutableMap()
                    missing.forEach { updated[it] = counts[it] ?: -1 }
                    c.prefs.saveTagCounts(updated)
                }
        }
    }

    init {
        // the app is in English now: rename the list older versions created as "Meu feed"
        viewModelScope.launch {
            val old = c.db.lists().all().first().firstOrNull { it.name == OLD_DEFAULT_LIST } ?: return@launch
            c.db.lists().upsert(old.copy(name = DEFAULT_LIST))
        }
    }

    init {
        // Keep a copy of liked media on the phone, newest likes first, within the chosen space limit.
        viewModelScope.launch {
            combine(dao.all(), c.prefs.offlineLimit) { l, limit -> l to limit }.collectLatest { (liked, limit) ->
                _offlineUsage.value = c.likedStore.usageBytes()
                if (limit == OfflineLimit.OFF) return@collectLatest
                delay(2_000) // let the feed's first requests go first
                for (entity in liked) {
                    if (c.likedStore.has(entity.id)) continue
                    if (c.likedStore.usageBytes() >= limit.bytes) break
                    c.likedStore.download(entity.toPost())
                    _offlineUsage.value = c.likedStore.usageBytes()
                }
            }
        }
    }

    /** Restarts the feed; for "For you" this draws a fresh sample of the user's tags. */
    fun refreshFeed() {
        viewModelScope.launch {
            query = computeQuery(settings.value, lists.value)
            restartFeed()
        }
    }

    private fun restartFeed() {
        job?.cancel()
        page = 1
        seen.clear()
        _feed.update { FeedState(generation = it.generation + 1) }
        loadMore()
    }

    fun loadMore() {
        if (job?.isActive == true || _feed.value.endReached) return
        job = viewModelScope.launch {
            _feed.update { it.copy(loading = true, error = null) }
            try {
                var added = emptyList<Post>()
                var end = false
                var tries = 0
                // Some pages are fully filtered out (hidden posts, duplicates): keep going a few pages.
                // skipping already-seen posts can empty whole pages, so allow a few more tries
                while (added.isEmpty() && !end && tries < (if (hideSeen) 6 else 3)) {
                    tries++
                    val dtos = c.api.posts(query, page)
                    val blockedNow = blocked
                    page++
                    end = dtos.isEmpty() || page > MAX_PAGE
                    added = dtos
                        .filter { !it.hasAnyTag(blockedNow) }
                        .filter { d -> gifLimit.bytes == 0L || d.files?.meta?.let { it.ext.lowercase() != "gif" || it.size <= gifLimit.bytes } != false }
                        .mapNotNull { it.toPost(videoQuality) }
                        .filter { seen.add(it.id) && !(excludeLiked && it.id in likedIds.value) && !(hideSeen && it.id in seenBefore) }
                }
                _feed.update { it.copy(posts = it.posts + added, loading = false, endReached = end) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = errorText(e)
                val hadPosts = _feed.value.posts.isNotEmpty()
                _feed.update { it.copy(loading = false, error = text) }
                if (hadPosts) _messages.tryEmit(UiMessage(text))
            }
        }
    }

    private fun errorText(e: Exception): String = when {
        e is ApiException && (e.code == 401 || e.code == 403) -> "e621 refused the account (check the API key)"
        e is ApiException && e.code == 429 -> "Too many requests, wait a moment"
        e is ApiException && e.code >= 500 -> "e621 is down"
        e is ApiException -> "e621 returned ${e.code}"
        e is UnknownHostException || e is SocketTimeoutException || e is ConnectException -> "No connection"
        else -> "Something went wrong"
    }

    // ---- feed customisation ----
    fun applySettings(s: FeedSettings) {
        viewModelScope.launch { c.prefs.saveSettings(s) }
    }

    fun selectList(id: Long) {
        // picking the list that is already active = "give me a fresh feed"
        if (id == settings.value.activeListId) refreshFeed()
        else viewModelScope.launch { c.prefs.setActiveList(id) }
    }

    /** Creates or updates a list; the "For you" tweaks are stored separately. */
    fun saveList(list: TagList, activate: Boolean = true) {
        viewModelScope.launch {
            if (list.id == FOR_YOU_ID) {
                c.prefs.saveForYouAdjust(list)
                if (settings.value.activeListId == FOR_YOU_ID) refreshFeed()
            } else {
                upsertList(list, activate)
            }
        }
    }

    private suspend fun upsertList(list: TagList, activate: Boolean): Long {
        val position = if (list.id != 0L) c.db.lists().positionOf(list.id) else null
        val id = c.db.lists().upsert(list.toEntity(position ?: System.currentTimeMillis()))
        if (activate) c.prefs.setActiveList(id)
        return id
    }

    fun deleteList(id: Long) {
        viewModelScope.launch {
            c.db.lists().delete(id)
            if (settings.value.activeListId == id) c.prefs.setActiveList(FOR_YOU_ID)
        }
    }

    /** Adds (or blocks) one tag, e.g. from a profile chip. */
    fun addTag(raw: String, block: Boolean = false) {
        val (tag, negative) = normalizeTag(raw) ?: return
        val blockIt = block || negative
        applyTagMarks(
            mapOf(tag to if (blockIt) TagMark.BLOCK else TagMark.INCLUDE),
            (if (blockIt) "− " else "+ ") + tag,
        )
    }

    /**
     * Applies several tag changes at once, so the feed restarts a single time. In "For you" (generated)
     * the changes are remembered and take effect at the next refresh, so the feed doesn't jump; otherwise
     * they go to the active list. Always undoable.
     */
    fun applyTagMarks(changes: Map<String, TagMark>, message: String = "Tags updated") {
        if (changes.isEmpty()) return
        viewModelScope.launch {
            val active = activeList.value
            if (active?.id == FOR_YOU_ID) {
                val before = c.prefs.forYouAdjust.first()
                c.prefs.saveForYouAdjust(changes.entries.fold(before) { l, (tag, mark) -> l.withMark(tag, mark) })
                _messages.tryEmit(
                    UiMessage(message) {
                        viewModelScope.launch { c.prefs.saveForYouAdjust(before) }
                    },
                )
            } else {
                val before = active?.takeIf { it.id > 0 } ?: lists.value.firstOrNull { it.name == DEFAULT_LIST }
                val activeBefore = settings.value.activeListId
                val updated = changes.entries.fold(before ?: TagList(name = DEFAULT_LIST)) { l, (tag, mark) -> l.withMark(tag, mark) }
                val id = upsertList(updated, activate = true)
                _messages.tryEmit(
                    UiMessage(message) {
                        viewModelScope.launch {
                            if (before != null) upsertList(before, activate = false) else c.db.lists().delete(id)
                            c.prefs.setActiveList(activeBefore)
                        }
                    },
                )
            }
        }
    }

    /** A one-off search: the feed shows these tags (all together) until another list is picked. */
    fun search(raw: String) {
        val tags = raw.split(' ').mapNotNull { normalizeTag(it) }.map { (t, neg) -> if (neg) "-$t" else t }.distinct()
        if (tags.isEmpty()) return
        viewModelScope.launch { c.prefs.setSearch(tags) }
    }

    private fun searchList(tokens: List<String>) = TagList(
        id = SEARCH_ID,
        name = tokens.joinToString(" ") { if (it.startsWith("-")) it else "#$it" },
        include = tokens.filterNot { it.startsWith("-") },
        blocked = tokens.filter { it.startsWith("-") }.map { it.drop(1) },
        anyMode = false,
    )

    /** Called when a post settles on screen in the feed: remembers it (skip later, show in history). */
    fun markSeen(post: Post) {
        seenBefore += post.id
        viewModelScope.launch {
            c.db.seen().insert(SeenEntity(post.id, System.currentTimeMillis()))
            c.db.history().insert(post.toHistory())
            if (++seenInserts % 50 == 0) {
                c.db.seen().trim(SEEN_KEEP)
                c.db.history().trim(HISTORY_KEEP)
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch { c.db.history().clear() }
    }

    /** Forgets every post marked as seen, so they can show up in the feed again. */
    fun forgetSeen() {
        viewModelScope.launch {
            c.db.seen().clear()
            seenBefore.clear()
            _messages.tryEmit(UiMessage("Seen posts forgotten"))
        }
    }

    /** "Less like this": this post's key tags and artists weigh against them in "For you". Undoable. */
    fun dislike(post: Post) {
        viewModelScope.launch {
            c.db.disliked().insert(
                DislikedEntity(post.id, System.currentTimeMillis(), post.artists.joinToString(" "), post.keyTags.joinToString(" ")),
            )
            _messages.tryEmit(
                UiMessage("Less of this in For you") { viewModelScope.launch { c.db.disliked().delete(post.id) } },
            )
        }
    }

    fun setOfflineLimit(limit: OfflineLimit) {
        viewModelScope.launch {
            c.prefs.setOfflineLimit(limit)
            if (limit == OfflineLimit.OFF) c.likedStore.clear()
        }
    }

    /** Saves the post's original file to the phone's gallery. */
    fun saveToPhone(post: Post) {
        viewModelScope.launch {
            _messages.tryEmit(UiMessage("Downloading…"))
            try {
                val where = saveToDevice(getApplication(), c.mediaClient, post.originalUrl ?: post.mediaUrl, post.id)
                _messages.tryEmit(UiMessage("Saved to $where"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.tryEmit(UiMessage("Couldn't save: ${e.message}"))
            }
        }
    }

    /** Takes a tag off every block list; an automatic block is lifted by forgetting the posts that caused it. */
    fun unblock(tag: String) {
        viewModelScope.launch {
            val adjust = c.prefs.forYouAdjust.first()
            if (tag in adjust.blocked) c.prefs.saveForYouAdjust(adjust.withMark(tag, TagMark.NONE))
            lists.value.filter { tag in it.blocked }.forEach { upsertList(it.withMark(tag, TagMark.NONE), activate = false) }
            c.db.disliked().deleteWithTag(tag)
            _messages.tryEmit(UiMessage("Unblocked $tag"))
        }
    }

    suspend fun suggest(query: String): List<TagSuggestion> = try {
        c.api.autocomplete(query)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    // ---- likes ----
    fun toggleLike(post: Post) {
        viewModelScope.launch {
            if (post.id in likedIds.value) {
                dao.delete(post.id)
                c.likedStore.delete(post.id)
                pushFavorite(post.id, add = false)
            } else {
                dao.insert(post.toEntity())
                pushFavorite(post.id, add = true)
            }
        }
    }

    fun like(post: Post) {
        if (post.id in likedIds.value) return
        viewModelScope.launch {
            dao.insert(post.toEntity())
            pushFavorite(post.id, add = true)
        }
    }

    /** Signed in, a like is also an e621 favorite (and an unlike removes it). */
    private fun pushFavorite(id: Int, add: Boolean) {
        if (account.value == null) return
        viewModelScope.launch {
            try {
                if (add) c.api.favorite(id) else c.api.unfavorite(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.tryEmit(UiMessage("e621 didn't save the favorite: ${errorText(e)}"))
            }
        }
    }

    // ---- e621 account ----

    /** Checks the name and API key with e621 and keeps them. Returns an error to show, or null when signed in. */
    suspend fun signIn(user: String, apiKey: String): String? {
        val acc = E621Account(user.trim().replace(' ', '_'), apiKey.trim())
        if (acc.user.isEmpty() || acc.apiKey.isEmpty()) return "Fill in the user name and the API key"
        return try {
            if (!c.api.checkLogin(acc)) return "e621 didn't accept this name and API key"
            c.prefs.setAccount(acc)
            c.api.account = acc
            _messages.tryEmit(UiMessage("Signed in as ${acc.user}"))
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorText(e)
        }
    }

    fun signOut() {
        syncJob?.cancel()
        viewModelScope.launch {
            c.prefs.setAccount(null)
            c.api.account = null
            _messages.tryEmit(UiMessage("Signed out of e621"))
        }
    }

    /**
     * Two-way sync: e621 favorites missing here become likes, and likes missing on e621 become favorites.
     * Nothing is removed on either side.
     */
    fun syncFavorites() {
        val acc = account.value ?: return
        if (syncJob?.isActive == true) return
        syncJob = viewModelScope.launch {
            try {
                _syncStatus.value = "Reading your e621 favorites…"
                val remote = mutableListOf<PostDto>()
                for (page in 1..50) {
                    val batch = c.api.posts("fav:${acc.user}", page, limit = 320)
                    remote += batch
                    _syncStatus.value = "Reading your e621 favorites… ${remote.size}"
                    if (batch.size < 320) break
                }
                val local = dao.snapshot()
                val localIds = local.mapTo(HashSet()) { it.id }
                val remoteIds = remote.mapTo(HashSet()) { it.id }
                val now = System.currentTimeMillis()
                val added = remote.filter { it.id !in localIds }.mapNotNull { it.toPost(videoQuality) }
                // e621's order (newest favorite first), above the existing likes
                dao.insertAll(added.mapIndexed { i, p -> p.toEntity(now - i) })

                val toSend = local.filter { it.id !in remoteIds }
                var failed = 0
                toSend.forEachIndexed { i, e ->
                    _syncStatus.value = "Sending likes to e621… ${i + 1} of ${toSend.size}"
                    try {
                        c.api.favorite(e.id)
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: ApiException) {
                        if (ex.code == 429 || ex.code >= 500) throw ex
                        failed++ // e.g. the post was deleted
                    }
                }
                val sent = toSend.size - failed
                _messages.tryEmit(
                    UiMessage("Synced: ${added.size} new likes from e621, $sent sent" + if (failed > 0) " ($failed couldn't be)" else ""),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.tryEmit(UiMessage("Sync stopped: ${errorText(e)}"))
            } finally {
                _syncStatus.value = null
            }
        }
    }

    // ---- comments ----
    fun openComments(post: Post) {
        val cached = commentsCache[post.id]?.takeIf { System.currentTimeMillis() - it.first < COMMENTS_FRESH_MS }
        if (cached != null) {
            _comments.value = CommentsState(post.id, loading = false, comments = cached.second)
            return
        }
        _comments.value = CommentsState(post.id)
        loadComments(post.id)
    }

    fun closeComments() {
        commentsJob?.cancel()
        _comments.value = null
    }

    private fun loadComments(postId: Int) {
        commentsJob?.cancel()
        commentsJob = viewModelScope.launch {
            try {
                val list = c.api.comments(postId)
                commentsCache[postId] = System.currentTimeMillis() to list
                _comments.update { it?.takeIf { s -> s.postId == postId }?.copy(loading = false, comments = list, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _comments.update { it?.takeIf { s -> s.postId == postId }?.copy(loading = false, error = errorText(e)) }
            }
        }
    }

    /** Posts a comment as the signed-in account; [onSent] runs once e621 took it. */
    fun sendComment(text: String, onSent: () -> Unit) {
        val state = _comments.value ?: return
        val body = text.trim()
        if (body.isEmpty() || state.sending || account.value == null) return
        _comments.update { it?.copy(sending = true, sendError = null) }
        viewModelScope.launch {
            try {
                c.api.postComment(state.postId, body)
                _comments.update { it?.copy(sending = false) }
                onSent()
                loadComments(state.postId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = (e as? ApiException)?.detail ?: errorText(e)
                _comments.update { it?.copy(sending = false, sendError = why) }
            }
        }
    }

    // ---- pools ----
    /** Opens a pool (comic, series) at [from]: its pages in order, without posts the user blocked. */
    fun openPool(poolId: Int, from: Post) {
        poolJob?.cancel()
        _pool.value = PoolState(poolId, from.id)
        poolJob = viewModelScope.launch {
            try {
                val (dto, byId) = poolCache[poolId] ?: run {
                    val dto = c.api.pool(poolId)
                    val byId = HashMap<Int, PostDto>()
                    var page = 1
                    while (byId.size < dto.postIds.size && page <= 5) {
                        val batch = c.api.posts("pool:$poolId", page, limit = 320)
                        batch.forEach { byId[it.id] = it }
                        if (batch.size < 320) break
                        page++
                    }
                    (dto to byId).also { poolCache[poolId] = it }
                }
                val blockedNow = blockedTags.value.map(::resolve).toSet()
                val pages = dto.postIds.mapNotNull { id -> byId[id]?.takeIf { !it.hasAnyTag(blockedNow) }?.toPost(videoQuality) }
                val pool = Pool(dto.id, dto.name.replace('_', ' '), pages, hidden = dto.postIds.size - pages.size)
                _pool.update { it?.takeIf { s -> s.poolId == poolId }?.copy(pool = pool) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _pool.update { it?.takeIf { s -> s.poolId == poolId }?.copy(error = errorText(e)) }
            }
        }
    }

    fun closePool() {
        poolJob?.cancel()
        _pool.value = null
    }

    fun clearLikes() {
        viewModelScope.launch {
            dao.deleteAll()
            c.likedStore.clear()
        }
    }

    // ---- profile ----
    fun setName(name: String) {
        viewModelScope.launch { c.prefs.setProfileName(name) }
    }

    fun confirmAdult() {
        viewModelScope.launch { c.prefs.setAdultOk() }
    }

    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            try {
                val adjust = c.prefs.forYouAdjust.first()
                val file = BackupFile(
                    name = profileName.value,
                    likes = dao.snapshot(),
                    lists = lists.value.map { BackupList(it.name, it.include, it.blocked, it.anyMode) },
                    forYouPinned = adjust.include,
                    forYouBlocked = adjust.blocked,
                )
                val text = backupJson.encodeToString(BackupFile.serializer(), file)
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                }
                _messages.tryEmit(UiMessage("Exported ${file.likes.size} likes and ${file.lists.size} lists"))
            } catch (e: Exception) {
                _messages.tryEmit(UiMessage("Export failed: ${e.message}"))
            }
        }
    }

    fun importFrom(uri: Uri) {
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { String(it.readBytes()) }
                } ?: error("empty file")
                val file = backupJson.decodeFromString(BackupFile.serializer(), text)
                dao.insertAll(file.likes)
                if (file.name.isNotBlank() && profileName.value == "Guest") c.prefs.setProfileName(file.name)
                // lists are added unless one with the same name already exists
                val existing = lists.value.map { it.name }.toSet()
                val newLists = file.lists.filter { it.name !in existing }
                newLists.forEach { upsertList(TagList(name = it.name, include = it.include, blocked = it.blocked, anyMode = it.anyMode), activate = false) }
                val adjust = c.prefs.forYouAdjust.first()
                if (adjust.include.isEmpty() && adjust.blocked.isEmpty() && (file.forYouPinned.isNotEmpty() || file.forYouBlocked.isNotEmpty())) {
                    c.prefs.saveForYouAdjust(adjust.copy(include = file.forYouPinned, blocked = file.forYouBlocked))
                }
                _messages.tryEmit(UiMessage("Imported ${file.likes.size} likes and ${newLists.size} lists"))
            } catch (e: Exception) {
                _messages.tryEmit(UiMessage("Invalid file: ${e.message}"))
            }
        }
    }
}
