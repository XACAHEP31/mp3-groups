/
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
