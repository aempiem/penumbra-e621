package app.e6reels.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.e6reels.MainViewModel
import app.e6reels.data.CommentDto
import app.e6reels.data.DPart
import app.e6reels.data.Post
import app.e6reels.data.parseDText
import app.e6reels.data.relativeTime
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/** The post's comments from e621, newest first; signed in, a box at the bottom posts a new one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsSheet(vm: MainViewModel) {
    val state by vm.comments.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val s = state ?: return
    var draft by rememberSaveable(s.postId) { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = vm::closeComments,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Surface1,
    ) {
        HideStatusBarInSheet()
        Column(Modifier.fillMaxHeight(0.85f).navigationBarsPadding().imePadding()) {
            Text(
                if (s.loading) "Comments" else "Comments · ${s.comments.size}",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    s.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), color = Color.White)
                    s.error != null -> Text(s.error, color = Color(0xAAFFFFFF), modifier = Modifier.align(Alignment.Center))
                    s.comments.isEmpty() -> Text("No comments yet", color = Color(0x99FFFFFF), modifier = Modifier.align(Alignment.Center))
                    else -> LazyColumn(
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        items(s.comments, key = { it.id }, contentType = { "comment" }) { CommentItem(it) }
                    }
                }
            }
            if (account == null) {
                Text(
                    "Sign in with your e621 account (Profile tab) to comment",
                    color = Color(0x99FFFFFF),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            } else {
                s.sendError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 20.dp))
                }
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = { Text("Comment as ${account?.user}") },
                        maxLines = 4,
                        modifier = Modifier.weight(1f),
                    )
                    if (s.sending) {
                        CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { vm.sendComment(draft) { draft = "" } }, enabled = draft.isNotBlank()) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = if (draft.isNotBlank()) Accent else Color(0x55FFFFFF))
                        }
                    }
                }
            }
        }
    }
}

/** Muted avatar colors; a name always gets the same one. */
private val AVATAR_COLORS = listOf(
    Color(0xFF5B3A4A), Color(0xFF3A4A5B), Color(0xFF3F5B3A), Color(0xFF5B513A), Color(0xFF4A3A5B), Color(0xFF3A5B57),
)

/**
 * One comment, laid out like TikTok's: an avatar on the left; next to it the name small and grey, the comment
 * bigger and white below it, and the time and score in a quiet line underneath. The name and the words never
 * share a size or a color, so the eye finds where each comment's text starts.
 */
@Composable
private fun CommentItem(c: CommentDto) {
    val parts = remember(c.id, c.body) { parseDText(c.body) }
    val name = remember(c.creatorName) { c.creatorName.replace('_', ' ') }
    val time = remember(c.createdAt) { relativeTime(c.createdAt) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(AVATAR_COLORS[(c.creatorName.hashCode() and Int.MAX_VALUE) % AVATAR_COLORS.size]),
            contentAlignment = Alignment.Center,
        ) {
            Text(name.firstOrNull()?.uppercase() ?: "?", color = Color.White, style = MaterialTheme.typography.labelLarge)
        }
        Column(Modifier.weight(1f)) {
            Text(name, color = Color(0x99FFFFFF), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(3.dp))
            parts.forEach { part ->
                when (part) {
                    is DPart.Text -> Text(
                        part.text,
                        color = Color(0xF2FFFFFF),
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                    // the comment being answered: smaller, dimmer and set off by a bar, so it reads as context
                    is DPart.Quote -> Row(
                        Modifier
                            .padding(top = 2.dp, bottom = 6.dp)
                            .height(IntrinsicSize.Min),
                    ) {
                        Box(Modifier.width(2.dp).fillMaxHeight().background(Color(0x33FFFFFF), RoundedCornerShape(1.dp)))
                        Column(Modifier.padding(start = 8.dp)) {
                            part.author?.let { Text("@" + it.replace('_', ' '), color = Color(0x80FFFFFF), style = MaterialTheme.typography.labelSmall) }
                            Text(part.text, color = Color(0x99FFFFFF), style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(time, color = Color(0x66FFFFFF), style = MaterialTheme.typography.labelSmall)
                if (c.score != 0) {
                    Text(
                        (if (c.score > 0) "▲ " else "▼ ") + kotlin.math.abs(c.score),
                        color = Color(0x66FFFFFF),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

/**
 * Reads a pool (comic, series) page by page, swiping sideways. Video pages show their still with a play
 * button that opens them in the regular viewer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PoolReader(vm: MainViewModel, onPlay: (List<Post>, Int) -> Unit) {
    val state by vm.pool.collectAsStateWithLifecycle()
    val s = state ?: return
    BackHandler(onBack = vm::closePool)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val pool = s.pool
        when {
            s.error != null -> Text(s.error, color = Color(0xAAFFFFFF), modifier = Modifier.align(Alignment.Center))
            pool == null -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), color = Color.White)
            pool.posts.isEmpty() -> Text("Every page of this series is hidden", color = Color(0xAAFFFFFF), modifier = Modifier.align(Alignment.Center))
            else -> {
                val start = pool.posts.indexOfFirst { it.id == s.startPostId }.coerceAtLeast(0)
                val pager = rememberPagerState(initialPage = start) { pool.posts.size }
                // comics are read page after page: fetch the next pages' images before the swipe gets there
                val context = LocalContext.current
                LaunchedEffect(pager.settledPage) {
                    val loader = context.imageLoader
                    pool.posts.drop(pager.settledPage + 1).take(3).filterNot { it.isVideo }.forEach {
                        loader.enqueue(ImageRequest.Builder(context).data(it.mediaUrl).build())
                    }
                }
                HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { pool.posts[it].id }) { i ->
                    val post = pool.posts[i]
                    Box(Modifier.fillMaxSize()) {
                        AsyncImage(post.thumbUrl, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                        AsyncImage(if (post.isVideo) post.posterUrl else post.mediaUrl, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                        if (post.isVideo) {
                            IconButton(onClick = { onPlay(pool.posts, i) }, modifier = Modifier.align(Alignment.Center).size(72.dp)) {
                                Icon(Icons.Filled.PlayCircle, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(64.dp))
                            }
                        }
                    }
                }
                Text(
                    "${pager.currentPage + 1} / ${pool.posts.size}" + if (pool.hidden > 0) " · ${pool.hidden} hidden" else "",
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp)
                        .background(Color(0x88000000), RoundedCornerShape(50))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0x88000000))
                .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = vm::closePool) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text(pool?.name ?: "Series", color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1)
        }
    }
}

/** Sign in with an e621 user name and API key (not the password): e621.net → Account → Manage API access. */
@Composable
fun SignInDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    var user by rememberSaveable { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Sign in to e621") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Use your user name and an API key, not your password. Make the key on e621.net: Account → Manage API access.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = user, onValueChange = { user = it; error = null }, label = { Text("User name") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    value = key, onValueChange = { key = it; error = null }, label = { Text("API key") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && user.isNotBlank() && key.isNotBlank(),
                onClick = {
                    busy = true
                    scope.launch {
                        val why = vm.signIn(user, key)
                        busy = false
                        if (why == null) onDismiss() else error = why
                    }
                },
            ) { Text(if (busy) "Checking…" else "Sign in") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text("Cancel") }
        },
    )
}
