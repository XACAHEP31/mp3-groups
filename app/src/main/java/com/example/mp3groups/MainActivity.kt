package com.example.mp3groups

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class MusicGroup(
    val id: String,
    val name: String,
    val parentId: String? = null,
    val coverPath: String? = null
)

data class TrackOverride(
    val customName: String? = null,
    val coverPath: String? = null,
    val groupId: String? = null
)

data class AudioTrack(
    val id: Long,
    val originalName: String,
    val uri: Uri,
    val displayName: String,
    val coverPath: String?,
    val groupId: String?
)

class LibraryStore(private val context: Context) {
    private val file = File(context.filesDir, "library_meta.json")
    private val coversDir = File(context.filesDir, "covers").apply { mkdirs() }

    val groups = mutableStateListOf<MusicGroup>()
    val overrides = mutableStateMapOf<Long, TrackOverride>()

    init {
        load()
    }

    fun copyCoverFromUri(uri: Uri): String? {
        return runCatching {
            val target = File(coversDir, "${UUID.randomUUID()}.jpg")
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target.absolutePath
        }.getOrNull()
    }

    fun addGroup(name: String, parentId: String?) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        groups.add(MusicGroup(UUID.randomUUID().toString(), clean, parentId))
        save()
    }

    fun renameGroup(groupId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val idx = groups.indexOfFirst { it.id == groupId }
        if (idx >= 0) {
            groups[idx] = groups[idx].copy(name = clean)
            save()
        }
    }

    fun setGroupCover(groupId: String, path: String) {
        val idx = groups.indexOfFirst { it.id == groupId }
        if (idx >= 0) {
            groups[idx] = groups[idx].copy(coverPath = path)
            save()
        }
    }

    fun deleteGroup(groupId: String) {
        val toRemove = collectDescendantIds(groupId) + groupId
        groups.removeAll { it.id in toRemove }
        overrides.keys.toList().forEach { id ->
            val ov = overrides[id]
            if (ov != null && ov.groupId in toRemove) {
                overrides[id] = ov.copy(groupId = null)
            }
        }
        save()
    }

    private fun collectDescendantIds(parentId: String): Set<String> {
        val children = groups.filter { it.parentId == parentId }.map { it.id }
        return children.toSet() + children.flatMap { collectDescendantIds(it) }
    }

    fun updateTrack(trackId: Long, transform: (TrackOverride) -> TrackOverride) {
        val current = overrides[trackId] ?: TrackOverride()
        overrides[trackId] = transform(current)
        save()
    }

    private fun save() {
        val root = JSONObject()
        val gArr = JSONArray()
        groups.forEach { g ->
            gArr.put(JSONObject().apply {
                put("id", g.id)
                put("name", g.name)
                put("parentId", g.parentId ?: JSONObject.NULL)
                put("coverPath", g.coverPath ?: JSONObject.NULL)
            })
        }
        val oObj = JSONObject()
        overrides.forEach { (id, ov) ->
            oObj.put(id.toString(), JSONObject().apply {
                put("customName", ov.customName ?: JSONObject.NULL)
                put("coverPath", ov.coverPath ?: JSONObject.NULL)
                put("groupId", ov.groupId ?: JSONObject.NULL)
            })
        }
        root.put("groups", gArr)
        root.put("overrides", oObj)
        file.writeText(root.toString())
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            groups.clear()
            val gArr = root.optJSONArray("groups") ?: JSONArray()
            for (i in 0 until gArr.length()) {
                val obj = gArr.getJSONObject(i)
                groups.add(
                    MusicGroup(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        parentId = obj.optString("parentId").takeIf { it.isNotEmpty() && it != "null" },
                        coverPath = obj.optString("coverPath").takeIf { it.isNotEmpty() && it != "null" }
                    )
                )
            }
            overrides.clear()
            val oObj = root.optJSONObject("overrides") ?: JSONObject()
            oObj.keys().forEach { key ->
                val obj = oObj.getJSONObject(key)
                overrides[key.toLong()] = TrackOverride(
                    customName = obj.optString("customName").takeIf { it.isNotEmpty() && it != "null" },
                    coverPath = obj.optString("coverPath").takeIf { it.isNotEmpty() && it != "null" },
                    groupId = obj.optString("groupId").takeIf { it.isNotEmpty() && it != "null" }
                )
            }
        }
    }
}

fun scanMp3Tracks(context: Context, store: LibraryStore): List<AudioTrack> {
    val result = mutableListOf<AudioTrack>()
    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.DISPLAY_NAME,
        MediaStore.Audio.Media.MIME_TYPE
    )
    val selection = "${MediaStore.Audio.Media.MIME_TYPE} = ? OR ${MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?"
    val args = arrayOf("audio/mpeg", "%.mp3")

    context.contentResolver.query(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        projection,
        selection,
        args,
        "${MediaStore.Audio.Media.DISPLAY_NAME} ASC"
    )?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val rawName = cursor.getString(nameCol).removeSuffix(".mp3").removeSuffix(".MP3")
            val ov = store.overrides[id]
            val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
            result.add(
                AudioTrack(
                    id = id,
                    originalName = rawName,
                    uri = uri,
                    displayName = ov?.customName ?: rawName,
                    coverPath = ov?.coverPath,
                    groupId = ov?.groupId
                )
            )
        }
    }
    return result.sortedBy { it.displayName.lowercase() }
}

sealed interface CoverTarget {
    data class Group(val id: String) : CoverTarget
    data class Track(val id: Long) : CoverTarget
}

sealed interface RenameTarget {
    data class Group(val id: String, val current: String) : RenameTarget
    data class Track(val id: Long, val current: String) : RenameTarget
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkColors = darkColorScheme(
            background = Color(0xFF0E0F12),
            surface = Color(0xFF17191F),
            surfaceVariant = Color(0xFF22252E),
            primary = Color(0xFF6C9BFF),
            onBackground = Color(0xFFECEEF4),
            onSurface = Color(0xFFECEEF4)
        )
        setContent {
            MaterialTheme(colorScheme = darkColors) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Mp3PlayerApp()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Mp3PlayerApp() {
    val context = LocalContext.current
    val store = remember { LibraryStore(context) }
    val player = remember { ExoPlayer.Builder(context).build() }

    val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, audioPermission) == PackageManager.PERMISSION_GRANTED
        )
    }
    var refreshTick by remember { mutableIntStateOf(0) }
    var currentGroupId by remember { mutableStateOf<String?>(null) }
    var shuffleMode by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var nowPlayingTitle by remember { mutableStateOf<String?>(null) }
    var nowPlayingCover by remember { mutableStateOf<String?>(null) }
    var activeQueue by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }

    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<RenameTarget?>(null) }
    var renameText by remember { mutableStateOf("") }
    var moveTrackTarget by remember { mutableStateOf<AudioTrack?>(null) }
    var pendingCoverTarget by remember { mutableStateOf<CoverTarget?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        if (granted) refreshTick++
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val target = pendingCoverTarget
        if (uri != null && target != null) {
            val savedPath = store.copyCoverFromUri(uri)
            if (savedPath != null) {
                when (target) {
                    is CoverTarget.Group -> store.setGroupCover(target.id, savedPath)
                    is CoverTarget.Track -> store.updateTrack(target.id) { it.copy(coverPath = savedPath) }
                }
                refreshTick++
            }
        }
        pendingCoverTarget = null
    }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val trackId = mediaItem?.mediaId?.toLongOrNull()
                val match = activeQueue.firstOrNull { it.id == trackId }
                if (match != null) {
                    nowPlayingTitle = match.displayName
                    nowPlayingCover = match.coverPath
                }
            }
        }
        player.addListener(listener)
        if (!hasPermission) permissionLauncher.launch(audioPermission)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    val allTracks = remember(hasPermission, refreshTick, store.overrides.size) {
        if (hasPermission) scanMp3Tracks(context, store) else emptyList()
    }
    val currentGroup = store.groups.firstOrNull { it.id == currentGroupId }
    val visibleGroups = store.groups
        .filter { it.parentId == currentGroupId }
        .sortedBy { it.name.lowercase() }
    val visibleTracks = allTracks
        .filter { it.groupId == currentGroupId }
        .sortedBy { it.displayName.lowercase() }

    fun playList(tracks: List<AudioTrack>, startTrack: AudioTrack? = null) {
        if (tracks.isEmpty()) return
        val base = tracks.sortedBy { it.displayName.lowercase() }
        val ordered = if (shuffleMode) {
            val shuffled = base.shuffled()
            if (startTrack != null) listOf(startTrack) + shuffled.filter { it.id != startTrack.id } else shuffled
        } else {
            if (startTrack != null) {
                val idx = base.indexOfFirst { it.id == startTrack.id }.coerceAtLeast(0)
                base.drop(idx) + base.take(idx)
            } else {
                base
            }
        }
        activeQueue = ordered
        player.setMediaItems(
            ordered.map { t ->
                MediaItem.Builder().setMediaId(t.id.toString()).setUri(t.uri).build()
            }
        )
        player.prepare()
        player.play()
        nowPlayingTitle = ordered.first().displayName
        nowPlayingCover = ordered.first().coverPath
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = currentGroup?.name ?: "Моя музыка",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                navigationIcon = {
                    if (currentGroup != null) {
                        IconButton(onClick = { currentGroupId = currentGroup.parentId }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { shuffleMode = !shuffleMode }) {
                        Icon(
                            imageVector = Icons.Default.Shuffle,
                            contentDescription = "Порядок",
                            tint = if (shuffleMode) MaterialTheme.colorScheme.primary else Color.Gray
                        )
                    }
                    IconButton(onClick = {
                        newGroupName = ""
                        showCreateGroupDialog = true
                    }) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = "Новая группа")
                    }
                    IconButton(onClick = { refreshTick++ }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Обновить")
                    }
                }
            )
        },
        bottomBar = {
            if (nowPlayingTitle != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CoverThumbnail(path = nowPlayingCover, isFolder = false)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = nowPlayingTitle.orEmpty(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (shuffleMode) "Случайный порядок" else "По имени (А–Я)",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )
                    }
                    IconButton(onClick = { player.seekToPreviousMediaItem() }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Предыдущий")
                    }
                    IconButton(onClick = { if (isPlaying) player.pause() else player.play() }) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Пауза или старт"
                        )
                    }
                    IconButton(onClick = { player.seekToNextMediaItem() }) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Следующий")
                    }
                }
            }
        }
    ) { innerPadding ->
        if (!hasPermission) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Button(onClick = { permissionLauncher.launch(audioPermission) }) {
                    Text("Разрешить доступ к MP3")
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (visibleTracks.isNotEmpty()) {
                    item {
                        Button(
                            onClick = { playList(visibleTracks) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (shuffleMode) "Слушать группу случайно"
                                else "Слушать группу по имени"
                            )
                        }
                    }
                }

                items(visibleGroups, key = { "g_${it.id}" }) { group ->
                    var menuOpen by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable { currentGroupId = group.id }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CoverThumbnail(path = group.coverPath, isFolder = true)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = group.name,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.Medium
                        )
                        Box {
