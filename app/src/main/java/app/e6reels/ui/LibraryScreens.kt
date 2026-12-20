package app.e6reels.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.InputChip
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.History
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import app.e6reels.data.OfflineLimit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.e6reels.MainViewModel
import app.e6reels.data.Post
import coil.compose.AsyncImage

/**
 * The profile, TikTok style: who you are and your numbers on top, then your posts in three tabs
 * (likes, history) as one scrolling grid. The settings live behind the gear icon.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(vm: MainViewModel, onOpen: (List<Post>, Int) -> Unit) {
    val name by vm.profileName.collectAsStateWithLifecycle()
    val likes by vm.likes.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val lists by vm.lists.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val topTags by vm.topTags.collectAsStateWithLifecycle()
    // 0 = likes, 1 = history
    var section by rememberSaveable { mutableIntStateOf(0) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var editName by remember { mutableStateOf(false) }
    val posts = if (section == 1) history else likes

    if (showSettings) {
        SettingsScreen(vm, onBack = { showSettings = false })
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "header") {
            Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(
                        Modifier.size(64.dp).clip(CircleShape).background(Accent).clickable { editName = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(name.first().uppercase(), color = Color.White, style = MaterialTheme.typography.headlineMedium)
                    }
                    Column(Modifier.weight(1f).clickable { editName = true }) {
                        Text(name, color = Color.White, style = MaterialTheme.typography.titleLarge)
                        Text(
                            account?.let { "${it.user} on e621" } ?: "Not signed in to e621",
                            color = Color(0x99FFFFFF),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = Color.White)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Stat("${likes.size}", if (likes.size == 1) "like" else "likes")
                    Stat("${lists.size}", if (lists.size == 1) "list" else "lists")
                }
                // worked out from the likes (nothing to save by hand); wraps onto lines instead of scrolling sideways
                if (topTags.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Your tastes", color = Color(0xAAFFFFFF), style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(end = 12.dp)) {
                            topTags.forEach { tag ->
                                SuggestionChip(onClick = { vm.addTag(tag) }, label = { Text(tag) })
                            }
                        }
                    }
                }
            }
        }
        // edge to edge, like TikTok's profile tabs: an icon per tab and a line under the chosen one
        item(span = { GridItemSpan(maxLineSpan) }, key = "tabs") {
            ProfileTabs(section, onSelect = { section = it }, Modifier.padding(top = 12.dp, bottom = 2.dp))
        }
        if (posts.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                Box(Modifier.fillMaxWidth().padding(vertical = 64.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        if (section == 1) Icons.Outlined.History else Icons.Filled.FavoriteBorder,
                        null,
                        tint = Color(0x55FFFFFF),
                        modifier = Modifier.size(56.dp),
                    )
                }
            }
        }
        itemsIndexed(posts, key = { _, post -> "$section-${post.id}" }) { i, post ->
            Box(
                Modifier
                    .aspectRatio(0.75f)
                    .clickable { onOpen(posts, i) },
            ) {
                AsyncImage(
                    model = post.thumbUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (post.isVideo) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = "Video",
                        tint = Color.White,
                        modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).size(22.dp),
                    )
                }
            }
        }
    }

    if (editName) {
        var text by remember { mutableStateOf(name) }
        AlertDialog(
            onDismissRequest = { editName = false },
            title = { Text("Profile name") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it.take(24) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    vm.setName(text)
                    editName = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(
                    onClick = { editName = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                ) { Text("Cancel") }
            },
        )
    }
}

/** Full-screen viewer over a snapshot of the liked list, opened from the grid. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LikesViewer(
    posts: List<Post>,
    startIndex: Int,
    vm: MainViewModel,
    landscape: Boolean,
    onToggleLandscape: () -> Unit,
    onOpenDetails: (Post) -> Unit,
    onClose: () -> Unit,
) {
    val liked by vm.likedIds.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState(initialPage = startIndex) { posts.size }
    BackHandler { if (landscape) onToggleLandscape() else onClose() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        ReelsPager(
            posts = posts,
            pagerState = pagerState,
            active = true,
            likedIds = liked,
            onToggleLike = vm::toggleLike,
            onLike = vm::like,
            onOpenDetails = onOpenDetails,
            onNearEnd = {},
            landscape = landscape,
            onToggleLandscape = onToggleLandscape,
            onOpenComments = vm::openComments,
        )
        if (!landscape) {
            IconButton(onClick = onClose, modifier = Modifier.windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility).size(40.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
        }
    }
}

/** Everything that used to fill the profile: account, blocks, backups, storage and clean-up. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val likes by vm.likes.collectAsStateWithLifecycle()
    val offlineLimit by vm.offlineLimit.collectAsStateWithLifecycle()
    val offlineUsage by vm.offlineUsage.collectAsStateWithLifecycle()
    val seenCount by vm.seenCount.collectAsStateWithLifecycle()
    val blockedTags by vm.blockedTags.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()

    var signIn by remember { mutableStateOf(false) }
    BackHandler(onBack = onBack)
    var confirmClear by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.exportTo(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importFrom(uri)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 0.dp)) {
            IconButton(onClick = onBack, modifier = Modifier.padding(start = 0.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text("Settings", color = Color.White, style = MaterialTheme.typography.titleLarge)
        }

        Text(
            if (blockedTags.isEmpty()) "Blocked tags" else "Blocked tags · ${blockedTags.size}",
            color = Color(0xAAFFFFFF),
            style = MaterialTheme.typography.bodySmall,
        )
        if (blockedTags.isEmpty()) {
            Text("None", color = Color(0x99FFFFFF), style = MaterialTheme.typography.bodyMedium)
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(blockedTags, key = { it }) { tag ->
                    InputChip(
                        selected = false,
                        onClick = { vm.unblock(tag) },
                        label = { Text(tag, color = MaterialTheme.colorScheme.error) },
                        trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "Unblock $tag", modifier = Modifier.size(InputChipDefaults.IconSize)) },
                    )
                }
            }
        }

        Text("e621 account", color = Color(0xAAFFFFFF), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        val acc = account
        if (acc == null) {
            Text(
                "Sign in to see every post, keep likes as e621 favorites and comment.",
                color = Color(0x99FFFFFF),
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(
                onClick = { signIn = true },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) { Text("Sign in to e621") }
        } else {
            Text("Signed in as ${acc.user}. New likes become e621 favorites.", color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = vm::syncFavorites,
                    enabled = syncStatus == null,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                ) { Text("Sync favorites") }
                OutlinedButton(
                    onClick = vm::signOut,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                ) { Text("Sign out") }
            }
            syncStatus?.let { Text(it, color = Color(0x99FFFFFF), style = MaterialTheme.typography.labelMedium) }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { exportLauncher.launch("penumbra-backup.json") },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) {
                Text("Export")
            }
            OutlinedButton(
                onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) {
                Text("Import")
            }
        }
        Text("Keep likes on this phone", color = Color(0xAAFFFFFF), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        Segmented(OfflineLimit.entries.map { it.label }, OfflineLimit.entries.indexOf(offlineLimit), { vm.setOfflineLimit(OfflineLimit.entries[it]) })
        Text(
            "${offlineUsage / (1024 * 1024)} MB used",
            color = Color(0x99FFFFFF),
            style = MaterialTheme.typography.labelMedium,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            OutlinedButton(
                onClick = vm::clearHistory,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) { Text("Clear history") }
            OutlinedButton(
                onClick = vm::forgetSeen,
                enabled = seenCount > 0,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) { Text("Forget seen ($seenCount)") }
        }

        TextButton(
            onClick = { confirmClear = true },
            enabled = likes.isNotEmpty(),
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 8.dp),
        ) {
            Text("Delete all likes", color = MaterialTheme.colorScheme.error)
        }
    }

    if (signIn) SignInDialog(vm, onDismiss = { signIn = false })
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Delete ${likes.size} likes?") },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearLikes()
                    confirmClear = false
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClear = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                ) { Text("Cancel") }
            },
        )
    }
}

private val PROFILE_TABS = listOf(
    Triple("Likes", Icons.Filled.FavoriteBorder, Icons.Filled.Favorite),
    Triple("History", Icons.Outlined.History, Icons.Filled.History),
)

@Composable
private fun ProfileTabs(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            PROFILE_TABS.forEachIndexed { i, (label, icon, iconOn) ->
                val on = i == selected
                Column(
                    Modifier
                        .weight(1f)
                        .selectable(selected = on, role = Role.Tab, onClick = { onSelect(i) })
                        .padding(top = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(if (on) iconOn else icon, contentDescription = label, tint = if (on) Color.White else Color(0x80FFFFFF), modifier = Modifier.size(24.dp))
                    Text(label, color = if (on) Color.White else Color(0x80FFFFFF), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) Color.White else Color.Transparent))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x22FFFFFF)))
    }
}

@Composable
private fun Stat(value: String, label: String) {
    Column {
        Text(value, color = Color.White, style = MaterialTheme.typography.titleLarge)
        Text(label, color = Color(0x99FFFFFF), style = MaterialTheme.typography.labelMedium)
    }
}
