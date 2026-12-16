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

                if (subGroups.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(subGroups, key = { it.id }) { sub ->
                            FilterChip(
                                selected = activeFolderId == sub.id,
                                onClick = { activeFolderId = sub.id },
                                label = { Text("↳ ${sub.name}") }
                            )
                        }
                    }
                }
            }

            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(displayedTracks, key = { it.id }) { track ->
                    val isSelected = track.id in selectedTrackIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (selectedTrackIds.isNotEmpty()) {
                                        selectedTrackIds =
                                            if (isSelected) selectedTrackIds - track.id
                                            else selectedTrackIds + track.id
                                    } else {
                                        onPlayTrack(track)
                                    }
                                },
                                onLongClick = {
                                    selectedTrackIds =
                                        if (isSelected) selectedTrackIds - track.id
                                        else selectedTrackIds + track.id
                                }
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (selectedTrackIds.isNotEmpty()) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = { checked ->
                                    selectedTrackIds =
                                        if (checked) selectedTrackIds + track.id
                                        else selectedTrackIds - track.id
                                }
                            )
                        }
                        Text(
                            text = track.title,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = {
                            trackForTwoFolders = track
                            chosenTwoFolders = emptyList()
                        }) {
                            Icon(Icons.Default.DriveFileMove, contentDescription = "В 2 папки")
                        }
                        IconButton(onClick = {
                            scope.launch { dao.setFavorite(track.id, !track.isFavorite) }
                        }) {
                            Icon(
                                imageVector = if (track.isFavorite) Icons.Default.Favorite
                                else Icons.Default.FavoriteBorder,
                                contentDescription = "Любимое"
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateFolderDialog) {
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = {
                Text(if (createFolderParentId == null) "Новая группа" else "Новая подгруппа")
            },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    singleLine = true,
                    label = { Text("Название") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = newFolderName.trim()
                    val ids = selectedTrackIds.toList()
                    val parent = createFolderParentId
                    if (trimmed.isNotEmpty()) {
                        scope.launch { dao.createFolderWithTracks(trimmed, parent, ids) }
                    }
                    newFolderName = ""
                    selectedTrackIds = emptySet()
                    showCreateFolderDialog = false
                }) {
                    Text("Создать")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    val targetTrack = trackForTwoFolders
    if (targetTrack != null) {
        AlertDialog(
            onDismissRequest = { trackForTwoFolders = null },
            title = { Text("Выберите 2 папки") },
            text = {
                Column {
                    folders.forEach { folder ->
                        val checked = folder.id in chosenTwoFolders
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    chosenTwoFolders = if (isChecked) {
                                        (chosenTwoFolders + folder.id).takeLast(2)
                                    } else {
                                        chosenTwoFolders - folder.id
                                    }
                                }
                            )
                            Text(folder.name)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = chosenTwoFolders.size == 2,
                    onClick = {
                        val (first, second) = chosenTwoFolders
                        scope.launch {
                            dao.addTrackToTwoFolders(targetTrack.id, first, second)
                        }
                        trackForTwoFolders = null
                    }
                ) {
                    Text("Добавить")
                }
            },
            dismissButton = {
                TextButton(onClick = { trackForTwoFolders = null }) {
                    Text("Отмена")
                }
            }
        )
    }
}

        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            val trace = android.util.Log.getStackTraceString(throwable)
            runOnUiThread {
                setContent {
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp)
                    ) {
                        Text(text = trace)
                    }
                }
            }
        }

