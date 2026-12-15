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
    val uri: Uri,
    val displayName: String,
    val coverPath: String?,
    val groupId: String?
)

sealed interface CoverTarget {
    data class Group(val id: String) : CoverTarget
    data class Track(val id: Long) : CoverTarget
}

sealed interface RenameTarget {
    data class Group(val id: String, val current: String) : RenameTarget
    data class Track(val id: Long, val current: String) : RenameTarget
}

class LibraryStore(private val context: Context) {
    private val file = File(context.filesDir, "library_meta.json")
    private val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
    val groups = mutableStateListOf<MusicGroup>()
    val overrides = mutableStateMapOf<Long, TrackOverride>()

    init {
        load()
    }

    fun copyCover(uri: Uri): String? = runCatching {
        val out = File(coversDir, "${UUID.randomUUID()}.jpg")
        context.contentResolver.openInputStream(uri)?.use { inp ->
            out.outputStream().use { dst -> inp.copyTo(dst) }
        }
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
            if (ov != null && ov.groupId in removed) {
                overrides[tid] = ov.copy(groupId = null)
            }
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
            gArr.put(
                JSONObject()
                    .put("id", g.id)
                    .put("name", g.name)
                    .put("parentId", g.parentId ?: JSONObject.NULL)
                    .put("coverPath", g.coverPath ?: JSONObject.NULL)
            )
        }
        val oObj = JSONObject()
        overrides.forEach { (id, ov) ->
            oObj.put(
                id.toString(),
                JSONObject()
                    .put("customName", ov.customName ?: JSONObject.NULL)
                    .put("coverPath", ov.coverPath ?: JSONObject.NULL)
                    .put("groupId", ov.groupId ?: JSONObject.NULL)
            )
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
                groups.add(
                    MusicGroup(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        parentId = o.optString("parentId").takeIf { it.isNotEmpty() && it != "null" },
                        coverPath = o.optString("coverPath").takeIf { it.isNotEmpty() && it != "null" }
                    )
                )
            }
            overrides.clear()
            val oObj = root.optJSONObject("overrides") ?: JSONObject()
            oObj.keys().forEach { k ->
                val o = oObj.getJSONObject(k)
                overrides[k.toLong()] = TrackOverride(
                    customName = o.optString("customName").takeIf { it.isNotEmpty() && it != "null" },
                    coverPath = o.optString("coverPath").takeIf { it.isNotEmpty() && it != "null" },
                    groupId = o.optString("groupId").takeIf { it.isNotEmpty() && it != "null" }
                )
            }
        }
    }
}

fun scanMp3(context: Context, store: LibraryStore): List<AudioTrack> {
    val list = mutableListOf<AudioTrack>()
    val cols = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.DISPLAY_NAME
    )
    val where = "${MediaStore.Audio.Media.MIME_TYPE} = ? OR ${MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?"
    val args = arrayOf("audio/mpeg", "%.mp3")
    context.contentResolver.query(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        cols,
        where,
        args,
        "${MediaStore.Audio.Media.DISPLAY_NAME} ASC"
    )?.use { c ->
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
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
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
    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED)
    }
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
