package com.xacahep31.music

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class TrackEntity(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val uri: String,
    val isFavorite: Boolean = false
)

data class FolderEntity(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val parentId: String? = null
)

data class TrackFolderLink(
    val trackId: String,
    val folderId: String
)

private data class LibrarySnapshot(
    val tracks: List<TrackEntity> = emptyList(),
    val folders: List<FolderEntity> = emptyList(),
    val links: List<TrackFolderLink> = emptyList()
)

class MusicDao(context: Context) {
    private val file = File(context.applicationContext.filesDir, "xacahep31_library.json")
    private val lock = Any()
    private val state = MutableStateFlow(loadFromDisk())

    fun observeAllTracks(): Flow<List<TrackEntity>> =
        state.map { snap -> snap.tracks.sortedBy { it.title.lowercase() } }

    fun observeFavorites(): Flow<List<TrackEntity>> =
        state.map { snap ->
            snap.tracks.filter { it.isFavorite }.sortedBy { it.title.lowercase() }
        }

    fun observeFolders(): Flow<List<FolderEntity>> =
        state.map { snap -> snap.folders.sortedBy { it.name.lowercase() } }

    fun observeTracksInFolder(folderId: String): Flow<List<TrackEntity>> =
        state.map { snap ->
            val ids = snap.links.filter { it.folderId == folderId }.map { it.trackId }.toSet()
            snap.tracks.filter { it.id in ids }.sortedBy { it.title.lowercase() }
        }

    suspend fun insertTracks(tracks: List<TrackEntity>) = update { snap ->
        val byId = snap.tracks.associateBy { it.id }.toMutableMap()
        tracks.forEach { byId[it.id] = it }
        snap.copy(tracks = byId.values.toList())
    }

    suspend fun insertFolder(folder: FolderEntity) = update { snap ->
        val byId = snap.folders.associateBy { it.id }.toMutableMap()
        byId[folder.id] = folder
        snap.copy(folders = byId.values.toList())
    }

    suspend fun insertLinks(links: List<TrackFolderLink>) = update { snap ->
        snap.copy(links = (snap.links + links).distinct())
    }

    suspend fun setFavorite(trackId: String, favorite: Boolean) = update { snap ->
        snap.copy(
            tracks = snap.tracks.map {
                if (it.id == trackId) it.copy(isFavorite = favorite) else it
            }
        )
    }

    suspend fun deleteTracks(trackIds: List<String>) = update { snap ->
        val drop = trackIds.toSet()
        snap.copy(
            tracks = snap.tracks.filterNot { it.id in drop },
            links = snap.links.filterNot { it.trackId in drop }
        )
    }

    suspend fun removeTracksFromFolder(folderId: String, trackIds: List<String>) = update { snap ->
        val drop = trackIds.toSet()
        snap.copy(
            links = snap.links.filterNot { it.folderId == folderId && it.trackId in drop }
        )
    }

    suspend fun addTrackToTwoFolders(
        trackId: String,
        firstFolderId: String,
        secondFolderId: String
    ) {
        insertLinks(
            listOf(
                TrackFolderLink(trackId, firstFolderId),
                TrackFolderLink(trackId, secondFolderId)
            )
        )
    }

    suspend fun createFolderWithTracks(
        name: String,
        parentId: String?,
        trackIds: List<String>
    ) = update { snap ->
        val folder = FolderEntity(name = name, parentId = parentId)
        val newLinks = trackIds.map { TrackFolderLink(trackId = it, folderId = folder.id) }
        snap.copy(
            folders = snap.folders + folder,
            links = (snap.links + newLinks).distinct()
        )
    }

    private suspend fun update(transform: (LibrarySnapshot) -> LibrarySnapshot) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val updated = transform(state.value)
                saveToDisk(updated)
                state.value = updated
            }
        }
    }

    private fun loadFromDisk(): LibrarySnapshot {
        if (!file.exists()) return LibrarySnapshot()
        return runCatching {
            val root = JSONObject(file.readText())
            val tracksJson = root.optJSONArray("tracks") ?: JSONArray()
            val foldersJson = root.optJSONArray("folders") ?: JSONArray()
            val linksJson = root.optJSONArray("links") ?: JSONArray()

            val tracks = buildList {
                for (i in 0 until tracksJson.length()) {
                    val o = tracksJson.getJSONObject(i)
                    add(
                        TrackEntity(
                            id = o.getString("id"),
                            title = o.getString("title"),
                            uri = o.getString("uri"),
                            isFavorite = o.optBoolean("isFavorite", false)
                        )
                    )
                }
            }
            val folders = buildList {
                for (i in 0 until foldersJson.length()) {
                    val o = foldersJson.getJSONObject(i)
                    add(
                        FolderEntity(
                            id = o.getString("id"),
                            name = o.getString("name"),
                            parentId = o.optString("parentId").takeIf { it.isNotEmpty() }
                        )
                    )
                }
            }
            val links = buildList {
                for (i in 0 until linksJson.length()) {
                    val o = linksJson.getJSONObject(i)
                    add(
                        TrackFolderLink(
                            trackId = o.getString("trackId"),
                            folderId = o.getString("folderId")
                        )
                    )
                }
            }
            LibrarySnapshot(tracks, folders, links)
        }.getOrDefault(LibrarySnapshot())
    }

    private fun saveToDisk(snap: LibrarySnapshot) {
        val tracksJson = JSONArray().apply {
            snap.tracks.forEach {
                put(
                    JSONObject()
                        .put("id", it.id)
                        .put("title", it.title)
                        .put("uri", it.uri)
                        .put("isFavorite", it.isFavorite)
                )
            }
        }
        val foldersJson = JSONArray().apply {
            snap.folders.forEach {
                put(
                    JSONObject()
                        .put("id", it.id)
                        .put("name", it.name)
                        .put("parentId", it.parentId ?: "")
                )
            }
        }
        val linksJson = JSONArray().apply {
            snap.links.forEach {
                put(
                    JSONObject()
                        .put("trackId", it.trackId)
                        .put("folderId", it.folderId)
                )
            }
        }
        val root = JSONObject()
            .put("tracks", tracksJson)
            .put("folders", foldersJson)
            .put("links", linksJson)
        file.writeText(root.toString())
    }
}

class MusicDatabase private constructor(context: Context) {
    private val dao = MusicDao(context)

    fun musicDao(): MusicDao = dao

    companion object {
        @Volatile
        private var instance: MusicDatabase? = null

        fun get(context: Context): MusicDatabase =
            instance ?: synchronized(this) {
                instance ?: MusicDatabase(context.applicationContext).also { instance = it }
            }
    }
}
