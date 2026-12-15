code = '''package com.example.mp3groups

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

data class MusicGroup(val id: String, val name: String, val parentId: String? = null, val coverPath: String? = null)
data class TrackOverride(val customName: String? = null, val coverPath: String? = null, val groupId: String? = null)
data class AudioTrack(val id: Long, val uri: Uri, val displayName: String, val coverPath: String?, val groupId: String?)

sealed interface CoverTarget {
    data class Group(val id: String) : CoverTarget
    data class Track(val id: Long) : CoverTarget
}

sealed interface RenameTarget {
    data class Group(val id: String) : RenameTarget
    data class Track(val id: Long) : RenameTarget
}

class LibraryStore(private val context: Context) {
    private val file = File(context.filesDir, "library_meta.json")
    private val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
    val groups = mutableStateListOf<MusicGroup>()
    val overrides = mutableStateMapOf<Long, TrackOverride>()

    init { load() }

    fun copyCover(uri: Uri): String? = runCatching {
        val out = File(coversDir, "${UUID.randomUUID()}.jpg")
        context.contentResolver.openInputStream(uri)?.use { inp -> out.outputStream().use { dst -> inp.copyTo(dst) } }
        out.absolutePath
    }.getOrNull()

    fun addGroup(name: String, parentId: String?) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        groups.add(MusicGroup(UUID.randomUUID().toString(), clean, parentId))
        save()
    }

    fun renameGroup(id: String, name: String) {
        val clean = name.trim()
        val idx = groups.indexOfFirst { it.id == id }
        if (clean.isNotEmpty() && idx >= 0) {
            groups[idx] = groups[idx].copy(name = clean)
            save()
        }
    }

    fun setGroupCover(id: String, path: String) {
        val idx = groups.indexOfFirst { it.id == id }
        if (idx >= 0) {
            groups[idx] = groups[idx].copy(coverPath = path)
            save()
        }
    }

    fun deleteGroup(id: String) {
        val removed = descendants(id) + id
        groups.removeAll { it.id in removed }
        overrides.keys.toList().forEach { tid ->
            val ov = overrides[tid]
            if (ov != null && ov.groupId in removed) overrides[tid] = ov.copy(groupId = null)
        }
        save()
    }

    private fun descendants(parentId: String): Set<String> {
        val kids = groups.filter { it.parentId == parentId }.map { it.id }
        return kids.toSet() + kids.flatMap { descendants(it) }
    }

    fun updateTrack(id: Long, edit: (TrackOverride) -> TrackOverride) {
        overrides[id] = edit(overrides[id] ?: TrackOverride())
        save()
    }

    private fun save() {
        val gArr = JSONArray()
        groups.forEach { g ->
            gArr.put(JSONObject().put("id", g.id).put("name", g.name).put("parentId", g.parentId ?: JSONObject.NULL).put("coverPath", g.coverPath ?: JSONObject.NULL))
        }
        val oObj = JSONObject()
        overrides.forEach { (id, ov) ->
            oObj.put(id.toString(), JSONObject().put("customName", ov.customName ?: JSONObject.NULL).put("coverPath", ov.coverPath ?: JSONObject.NULL).put("groupId", ov.groupId ?: JSONObject.NULL))
        }
        file.writeText(JSONObject().put("groups", gArr).put("overrides", oObj).toString())
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            groups.clear()
            val gArr = root.optJSONArray("groups") ?: JSONArray()
            for (i in 0 until gArr.length()) {
                val o = gArr.getJSONObject(i)
                groups.add(MusicGroup(o.getString("id"), o.getString("name"), o.optString("parentId").takeIf { it.isNotEmpty() && it != "null" }, o.optString("coverPath").takeIf { it.isNotEmpty() && it != "null" }))
            }
            overrides.clear()
            val oObj = root.optJSONObject("overrides") ?: JSONObject()
            oObj.keys().forEach { k ->
                val o = oObj.getJSONObject(k)
                overrides[k.toLong()] = TrackOverride(o.optString("customName").takeIf { it.isNotEmpty() && it != "null" }, o.optString("coverPath").takeIf { it.isNotEmpty() && it != "null" }, o.optString("groupId").takeIf { it.isNotEmpty() && it != "null" })
            }
        }
    }
}

fun scanMp3(context: Context, store: LibraryStore): List<AudioTrack> {
    val list = mutableListOf<AudioTrack>()
    val cols = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME)
    val where = "${MediaStore.Audio.Media.MIME_TYPE} = ? OR ${MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?"
    val args = arrayOf("audio/mpeg", "%.mp3")
    context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, where, args, "${MediaStore.Audio.Media.DISPLAY_NAME} ASC")?.use { c ->
        val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
        while (c.moveToNext()) {
            val id = c.getLong(idCol)
            val raw = c.getString(nameCol).removeSuffix(".mp3").removeSuffix(".MP3")
            val ov = store.overrides[id]
            val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
            list.add(AudioTrack(id, uri, ov?.customName ?: raw, ov?.coverPath, ov?.groupId))
        }
    }
    return list.sortedBy { it.displayName.lowercase() }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scheme = darkColorScheme(
            background = Color(0xFF0E0F12),
            surface = Color(0xFF17191F),
            surfaceVariant = Color(0xFF22252E),
            primary = Color(0xFF6C9BFF),
            onBackground = Color(0xFFECEEF4),
            onSurface = Color(0xFFECEEF4)
        )
        setContent {
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Mp3PlayerApp() }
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
    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED) }
    var tick by remember { mutableIntStateOf(0) }
    var groupId by remember { mutableStateOf<String?>(null) }
    var shuffle by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var playingTitle by remember { mutableStateOf<String?>(null) }
    var playingCover by remember { mutableStateOf<String?>(null) }
    var queue by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var newGroupDialog by remember { mutableStateOf(false) }
    var newGroupText by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<RenameTarget?>(null) }
    var renameText by remember { mutableStateOf("") }
    var moveTarget by remember { mutableStateOf<AudioTrack?>(null) }
    var coverTarget by remember { mutableStateOf<CoverTarget?>(null) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (ok) tick++
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val t = coverTarget
        if (uri != null && t != null) {
            store.copyCover(uri)?.let { path ->
                when (t) {
                    is CoverTarget.Group -> store.setGroupCover(t.id, path)
                    is CoverTarget.Track -> store.updateTrack(t.id) { it.copy(coverPath = path) }
                }
                tick++
            }
        }
        coverTarget = null
    }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val id = mediaItem?.mediaId?.toLongOrNull()
                queue.firstOrNull { it.id == id }?.let {
                    playingTitle = it.displayName
                    playingCover = it.coverPath
                }
            }
        }
        player.addListener(listener)
        if (!granted) permLauncher.launch(perm)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    val tracks = remember(granted, tick, store.overrides.size) { if (granted) scanMp3(context, store) else emptyList() }
    val current = store.groups.firstOrNull { it.id == groupId }
    val subGroups = store.groups.filter { it.parentId == groupId }.sortedBy { it.name.lowercase() }
    val groupTracks = tracks.filter { it.groupId == groupId }.sortedBy { it.displayName.lowercase() }

    fun startPlayback(items: List<AudioTrack>, first: AudioTrack? = null) {
        if (items.isEmpty()) return
        val sorted = items.sortedBy { it.displayName.lowercase() }
        val ordered = if (shuffle) {
            val rnd = sorted.shuffled()
            if (first != null) listOf(first) + rnd.filter { it.id != first.id } else rnd
        } else if (first != null) {
            val i = sorted.indexOfFirst { it.id == first.id }.coerceAtLeast(0)
            sorted.drop(i) + sorted.take(i)
        } else sorted
        queue = ordered
        player.setMediaItems(ordered.map { MediaItem.Builder().setMediaId(it.id.toString()).setUri(it.uri).build() })
        player.prepare()
        player.play()
        playingTitle = ordered.first().displayName
        playingCover = ordered.first().coverPath
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(current?.name ?: "Моя музыка", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    if (current != null) IconButton(onClick = { groupId = current.parentId }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") }
                },
                actions = {
                    IconButton(onClick = { shuffle = !shuffle }) { Icon(Icons.Default.Shuffle, contentDescription = "Порядок", tint = if (shuffle) MaterialTheme.colorScheme.primary else Color.Gray) }
                    IconButton(onClick = { newGroupText = ""; newGroupDialog = true }) { Icon(Icons.Default.CreateNewFolder, contentDescription = "Новая группа") }
                    IconButton(onClick = { tick++ }) { Icon(Icons.Default.Refresh, contentDescription = "Обновить") }
                }
            )
        },
        bottomBar = {
            if (playingTitle != null) {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(12.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CoverThumbnail(playingCover, isFolder = false)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(playingTitle.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(if (shuffle) "Случайно" else "По имени (А–Я)", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    }
                    IconButton(onClick = { player.seekToPreviousMediaItem() }) { Icon(Icons.Default.SkipPrevious, contentDescription = "Назад") }
                    IconButton(onClick = { if (playing) player.pause() else player.play() }) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Пуск") }
                    IconButton(onClick = { player.seekToNextMediaItem() }) { Icon(Icons.Default.SkipNext, contentDescription = "Вперёд") }
                }
            }
        }
    ) { pad ->
        if (!granted) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Button(onClick = { permLauncher.launch(perm) }) { Text("Разрешить доступ к MP3") }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (groupTracks.isNotEmpty()) {
                    item {
                        Button(onClick = { startPlayback(groupTracks) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (shuffle) "Слушать группу случайно" else "Слушать группу по имени")
                        }
                    }
                }
                items(subGroups, key = { "g_${it.id}" }) { g ->
                    LibraryRow(g.name, g.coverPath, true, { groupId = g.id }, { renameText = g.name; renameTarget = RenameTarget.Group(g.id) }, { coverTarget = CoverTarget.Group(g.id); picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, "Удалить группу", { store.deleteGroup(g.id) })
                }
                items(groupTracks, key = { "t_${it.id}" }) { t ->
                    LibraryRow(t.displayName, t.coverPath, false, { startPlayback(groupTracks, t) }, { renameText = t.displayName; renameTarget = RenameTarget.Track(t.id) }, { coverTarget = CoverTarget.Track(t.id); picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, "Переместить в группу", { moveTarget = t })
                }
            }
        }
    }

    if (newGroupDialog) {
        AlertDialog(
            onDismissRequest = { newGroupDialog = false },
            title = { Text(if (current == null) "Новая группа" else "Новая подгруппа") },
            text = { OutlinedTextField(newGroupText, { newGroupText = it }, singleLine = true, placeholder = { Text("Название") }) },
            confirmButton = { TextButton(onClick = { store.addGroup(newGroupText, groupId); newGroupDialog = false }) { Text("Создать") } },
            dismissButton = { TextButton(onClick = { newGroupDialog = false }) { Text("Отмена") } }
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Новое имя") },
            text = { OutlinedTextField(renameText, { renameText = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    when (target) {
                        is RenameTarget.Group -> store.renameGroup(target.id, renameText)
                        is RenameTarget.Track -> store.updateTrack(target.id) { it.copy(customName = renameText.trim().ifEmpty { null }) }
                    }
                    tick++
                    renameTarget = null
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Отмена") } }
        )
    }

    moveTarget?.let { track ->
        AlertDialog(
            onDismissRequest = { moveTarget = null },
            title = { Text("Выбрать группу") },
            text = {
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    item {
                        Text("Без группы (корень)", Modifier.fillMaxWidth().clickable { store.updateTrack(track.id) { it.copy(groupId = null) }; tick++; moveTarget = null }.padding(vertical = 10.dp))
                    }
                    items(store.groups.sortedBy { it.name.lowercase() }) { g ->
                        Text(if (g.parentId == null) g.name else "↳ ${g.name}", Modifier.fillMaxWidth().clickable { store.updateTrack(track.id) { it.copy(groupId = g.id) }; tick++; moveTarget = null }.padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { moveTarget = null }) { Text("Закрыть") } }
        )
    }
}

@Composable
fun LibraryRow(title: String, coverPath: String?, isFolder: Boolean, onClick: () -> Unit, onRename: () -> Unit, onPickCover: () -> Unit, thirdLabel: String, onThird: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val bg = if (isFolder) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).clickable(onClick = onClick).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        CoverThumbnail(coverPath, isFolder)
        Spacer(Modifier.width(12.dp))
        Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (isFolder) FontWeight.Medium else FontWeight.Normal)
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Меню") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Переименовать") }, onClick = { menu = false; onRename() })
                DropdownMenuItem(text = { Text("Обложка из фото") }, onClick = { menu = false; onPickCover() })
                DropdownMenuItem(text = { Text(thirdLabel) }, onClick = { menu = false; onThird() })
            }
        }
    }
}

@Composable
fun CoverThumbnail(path: String?, isFolder: Boolean) {
    val mod = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF2B2F3A))
    if (path != null && File(path).exists()) {
        AsyncImage(model = File(path), contentDescription = null, contentScale = ContentScale.Crop, modifier = mod)
    } else {
        Box(mod, contentAlignment = Alignment.Center) {
            Icon(if (isFolder) Icons.Default.Folder else Icons.Default.MusicNote, contentDescription = null, tint = Color(0xFF9AA3B5))
        }
    }
}'''

print("lines:", len(code.splitlines()))
for o, c in [('{', '}'), ('(', ')'), ('[', ']')]:
    print(o, code.count(o), c, code.count(c))
