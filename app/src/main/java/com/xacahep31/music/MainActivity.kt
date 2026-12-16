package com.xacahep31.music

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var controller: MediaController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dao = MusicDatabase.get(this).musicDao()

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener({ controller = future.get() }, ContextCompat.getMainExecutor(this))

        setContent {
            MaterialTheme {
                MusicScreen(
                    dao = dao,
                    onPlayTrack = { track ->
                        val item = MediaItem.Builder()
                            .setUri(Uri.parse(track.uri))
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(track.title)
                                    .build()
                            )
                            .build()
                        controller?.apply {
                            setMediaItem(item)
                            prepare()
                            play()
                        }
                    },
                    onToggleOverlay = {
                        if (!Settings.canDrawOverlays(this)) {
                            startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:$packageName")
                                )
                            )
                        } else {
                            startService(
                                Intent(this, PlaybackService::class.java).apply {
                                    action = PlaybackService.ACTION_SHOW_OVERLAY
                                }
                            )
                        }
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        controller?.release()
        controller = null
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun MusicScreen(
    dao: MusicDao,
    onPlayTrack: (TrackEntity) -> Unit,
    onToggleOverlay: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val tabs = listOf("Все песни", "Группы", "Любимое")
    var selectedTab by remember { mutableIntStateOf(0) }
    var activeFolderId by remember { mutableStateOf<String?>(null) }
    var selectedTrackIds by remember { mutableStateOf(setOf<String>()) }

    var createFolderParentId by remember { mutableStateOf<String?>(null) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    var trackForTwoFolders by remember { mutableStateOf<TrackEntity?>(null) }
    var chosenTwoFolders by remember { mutableStateOf(listOf<String>()) }

    val allTracks by dao.observeAllTracks().collectAsState(initial = emptyList())
    val favorites by dao.observeFavorites().collectAsState(initial = emptyList())
    val folders by dao.observeFolders().collectAsState(initial = emptyList())
    val folderTracks by remember(activeFolderId) {
        val id = activeFolderId
        if (id == null) flowOf(emptyList()) else dao.observeTracksInFolder(id)
    }.collectAsState(initial = emptyList())

    val displayedTracks = when (selectedTab) {
        0 -> allTracks
        1 -> if (activeFolderId != null) folderTracks else emptyList()
        else -> favorites
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (selectedTrackIds.isEmpty()) "XACAHEP31music"
                        else "Выбрано: ${selectedTrackIds.size}"
                    )
                },
                actions = {
                    if (selectedTrackIds.isNotEmpty()) {
                        IconButton(onClick = {
                            createFolderParentId = null
                            showCreateFolderDialog = true
                        }) {
                            Icon(Icons.Default.CreateNewFolder, contentDescription = "Новая группа")
                        }
                        if (activeFolderId != null) {
                            IconButton(onClick = {
                                createFolderParentId = activeFolderId
                                showCreateFolderDialog = true
                            }) {
                                Icon(Icons.Default.DriveFileMove, contentDescription = "Новая подгруппа")
                            }
                            IconButton(onClick = {
                                val folderId = activeFolderId ?: return@IconButton
                                val ids = selectedTrackIds.toList()
                                selectedTrackIds = emptySet()
                                scope.launch { dao.removeTracksFromFolder(folderId, ids) }
                            }) {
                                Icon(Icons.Default.Close, contentDescription = "Убрать из группы")
                            }
                        }
                        IconButton(onClick = {
                            val ids = selectedTrackIds.toList()
                            selectedTrackIds = emptySet()
                            scope.launch { dao.deleteTracks(ids) }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "Удалить песни")
                        }
                    } else {
                        IconButton(onClick = onToggleOverlay) {
                            Icon(Icons.Default.PictureInPictureAlt, contentDescription = "Мини-окно")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, label ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(label) }
                    )
                }
            }

            if (selectedTab == 1) {
                val rootGroups = folders.filter { it.parentId == null }
                val subGroups = folders.filter { it.parentId != null && it.parentId == activeFolderId }

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(rootGroups, key = { it.id }) { group ->
                        FilterChip(
                            selected = activeFolderId == group.id,
                            onClick = { activeFolderId = group.id },
                            label = { Text(group.name) }
                        )
                    }
                }

