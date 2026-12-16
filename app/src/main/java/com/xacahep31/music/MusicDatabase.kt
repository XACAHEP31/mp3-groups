package com.xacahep31.music

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val uri: String,
    val isFavorite: Boolean = false
)

@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val parentId: String? = null // null = группа, id родителя = подгруппа
)

@Entity(
    tableName = "track_folder_links",
    primaryKeys = ["trackId", "folderId"],
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("folderId")]
)
data class TrackFolderLink(
    val trackId: String,
    val folderId: String
)

@Dao
interface MusicDao {
    @Query("SELECT * FROM tracks ORDER BY title ASC")
    fun observeAllTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isFavorite = 1 ORDER BY title ASC")
    fun observeFavorites(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM folders ORDER BY name ASC")
    fun observeFolders(): Flow<List<FolderEntity>>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN track_folder_links l ON l.trackId = t.id
        WHERE l.folderId = :folderId
        ORDER BY t.title ASC
        """
    )
    fun observeTracksInFolder(folderId: String): Flow<List<TrackEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolder(folder: FolderEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLinks(links: List<TrackFolderLink>)

    @Query("UPDATE tracks SET isFavorite = :favorite WHERE id = :trackId")
    suspend fun setFavorite(trackId: String, favorite: Boolean)

    @Query("DELETE FROM tracks WHERE id IN (:trackIds)")
    suspend fun deleteTracks(trackIds: List<String>)

    @Query("DELETE FROM track_folder_links WHERE folderId = :folderId AND trackId IN (:trackIds)")
    suspend fun removeTracksFromFolder(folderId: String, trackIds: List<String>)

    @Transaction
    suspend fun addTrackToTwoFolders(trackId: String, firstFolderId: String, secondFolderId: String) {
        insertLinks(
            listOf(
                TrackFolderLink(trackId, firstFolderId),
                TrackFolderLink(trackId, secondFolderId)
            )
        )
    }

    @Transaction
    suspend fun createFolderWithTracks(
        name: String,
        parentId: String?,
        trackIds: List<String>
    ) {
        val folder = FolderEntity(name = name, parentId = parentId)
        insertFolder(folder)
        insertLinks(trackIds.map { TrackFolderLink(trackId = it, folderId = folder.id) })
    }
}

@Database(
    entities = [TrackEntity::class, FolderEntity::class, TrackFolderLink::class],
    version = 1,
    exportSchema = false
)
abstract class MusicDatabase : RoomDatabase() {
    abstract fun musicDao(): MusicDao

    companion object {
        @Volatile
        private var instance: MusicDatabase? = null

        fun get(context: Context): MusicDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MusicDatabase::class.java,
                    "xacahep31_music.db"
                ).build().also { instance = it }
            }
    }
}
