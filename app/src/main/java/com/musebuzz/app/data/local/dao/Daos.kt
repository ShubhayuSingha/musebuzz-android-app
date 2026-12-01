package com.musebuzz.app.data.local.dao

import androidx.room.*
import com.musebuzz.app.data.local.SyncStatus
import com.musebuzz.app.data.local.entities.*
import kotlinx.coroutines.flow.Flow

@Dao
interface SongDao {
    @Query("SELECT * FROM songs WHERE id = :songId")
    suspend fun getSongById(songId: String): SongEntity?

    @Query("SELECT * FROM songs WHERE id IN (:songIds)")
    suspend fun getSongsByIds(songIds: List<String>): List<SongEntity>

    @Query("SELECT * FROM songs WHERE is_downloaded = 1 ORDER BY downloaded_at DESC")
    fun getDownloadedSongs(): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE album_id = :albumId")
    suspend fun getSongsByAlbumId(albumId: String): List<SongEntity>

    @Query("SELECT * FROM songs WHERE title LIKE '%' || :query || '%' OR language LIKE '%' || :query || '%' OR lyrics_snippet LIKE '%' || :query || '%' LIMIT 30")
    suspend fun searchSongs(query: String): List<SongEntity>

    @Query("SELECT * FROM songs WHERE title LIKE '%' || :prefix || '%' LIMIT 30")
    suspend fun searchSongsByPrefix(prefix: String): List<SongEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSong(song: SongEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSongs(songs: List<SongEntity>)

    @Query("UPDATE songs SET is_downloaded = 1, local_audio_path = :localPath, downloaded_at = :downloadedAt WHERE id = :songId")
    suspend fun markSongDownloaded(songId: String, localPath: String, downloadedAt: Long)

    @Query("UPDATE songs SET is_downloaded = 0, local_audio_path = NULL WHERE id = :songId")
    suspend fun markSongUnDownloaded(songId: String)

    @Query("UPDATE songs SET is_downloaded = 0, local_audio_path = NULL")
    suspend fun markAllSongsUnDownloaded()

    @Query("DELETE FROM songs WHERE id = :songId")
    suspend fun deleteSong(songId: String)
}

@Dao
interface AlbumDao {
    @Query("SELECT * FROM albums WHERE id = :albumId")
    suspend fun getAlbumById(albumId: String): AlbumEntity?

    @Query("SELECT * FROM albums WHERE id IN (:albumIds)")
    suspend fun getAlbumsByIds(albumIds: List<String>): List<AlbumEntity>

    @Query("SELECT * FROM albums WHERE artist_id = :artistId")
    suspend fun getAlbumsByArtistId(artistId: String): List<AlbumEntity>

    @Query("SELECT * FROM albums ORDER BY created_at DESC LIMIT 10")
    suspend fun getRecentAlbums(): List<AlbumEntity>

    @Query("SELECT * FROM albums WHERE title LIKE '%' || :query || '%' OR genre LIKE '%' || :query || '%' LIMIT 20")
    suspend fun searchAlbums(query: String): List<AlbumEntity>

    @Query("SELECT * FROM albums WHERE title LIKE '%' || :prefix || '%' LIMIT 20")
    suspend fun searchAlbumsByPrefix(prefix: String): List<AlbumEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAlbum(album: AlbumEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAlbums(albums: List<AlbumEntity>)

    @Query("DELETE FROM albums WHERE id = :albumId")
    suspend fun deleteAlbum(albumId: String)

    @Query("UPDATE albums SET local_image_path = NULL WHERE image_path = :imagePath")
    suspend fun clearLocalImagePathByImagePath(imagePath: String)

    @Query("""
        SELECT COUNT(*) FROM albums a
        LEFT JOIN saved_albums sa ON a.id = sa.album_id
        LEFT JOIN downloaded_collections dc ON dc.parent_type = 'album' AND dc.parent_id = a.id
        WHERE a.image_path = :imagePath
          AND (
              sa.is_downloaded = 1
              OR dc.id IS NOT NULL
              OR EXISTS(SELECT 1 FROM songs s WHERE s.album_id = a.id AND s.is_downloaded = 1)
              OR EXISTS(
                  SELECT 1 FROM songs s
                  INNER JOIN download_queue dq ON dq.song_id = s.id
                  WHERE s.album_id = a.id AND dq.status IN ('QUEUED', 'DOWNLOADING', 'PAUSED')
              )
          )
    """)
    suspend fun countActiveDownloadedReferencesForAlbumImage(imagePath: String): Int
}

@Dao
interface ArtistDao {
    @Query("SELECT * FROM artists WHERE id = :artistId")
    suspend fun getArtistById(artistId: String): ArtistEntity?

    @Query("SELECT * FROM artists WHERE id IN (:artistIds)")
    suspend fun getArtistsByIds(artistIds: List<String>): List<ArtistEntity>

    @Query("SELECT * FROM artists WHERE name LIKE '%' || :query || '%' LIMIT 15")
    suspend fun searchArtists(query: String): List<ArtistEntity>

    @Query("SELECT * FROM artists WHERE name LIKE '%' || :prefix || '%' LIMIT 15")
    suspend fun searchArtistsByPrefix(prefix: String): List<ArtistEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArtist(artist: ArtistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArtists(artists: List<ArtistEntity>)
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists WHERE sync_status != ${SyncStatus.PENDING_DELETE} ORDER BY last_accessed_at DESC")
    fun getUserPlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE sync_status != ${SyncStatus.PENDING_DELETE} ORDER BY last_accessed_at DESC")
    suspend fun getUserPlaylistsList(): List<PlaylistEntity>

    @Query("SELECT * FROM playlists WHERE id = :playlistId")
    suspend fun getPlaylistById(playlistId: String): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE is_downloaded = 1 AND sync_status != ${SyncStatus.PENDING_DELETE}")
    fun getDownloadedPlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT DISTINCT * FROM playlists WHERE sync_status != ${SyncStatus.PENDING_DELETE} ORDER BY last_accessed_at DESC")
    suspend fun getAllAvailablePlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlists WHERE title LIKE '%' || :query || '%' OR description LIKE '%' || :query || '%' LIMIT 15")
    suspend fun searchPlaylists(query: String): List<PlaylistEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylists(playlists: List<PlaylistEntity>)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: String)

    @Query("UPDATE playlists SET sync_status = :status WHERE id = :playlistId")
    suspend fun updatePlaylistSyncStatus(playlistId: String, status: Int)

    @Query("UPDATE playlists SET last_accessed_at = :lastAccessedAt, sync_status = :syncStatus WHERE id = :playlistId")
    suspend fun updateLastAccessed(playlistId: String, lastAccessedAt: String, syncStatus: Int = SyncStatus.PENDING_UPDATE)

    @Query("UPDATE playlists SET is_downloaded = :isDownloaded WHERE id = :playlistId")
    suspend fun updatePlaylistDownloaded(playlistId: String, isDownloaded: Boolean)

    @Query("UPDATE playlists SET is_downloaded = 0")
    suspend fun markAllPlaylistsUnDownloaded()

    // Playlist Songs
    @Query("SELECT * FROM playlist_songs WHERE playlist_id = :playlistId ORDER BY song_order ASC")
    fun getPlaylistSongs(playlistId: String): Flow<List<PlaylistSongEntity>>

    @Query("SELECT s.* FROM songs s INNER JOIN playlist_songs ps ON s.id = ps.song_id WHERE ps.playlist_id = :playlistId ORDER BY ps.song_order ASC")
    fun getSongsForPlaylist(playlistId: String): Flow<List<SongEntity>>

    @Query("SELECT s.* FROM songs s INNER JOIN playlist_songs ps ON s.id = ps.song_id WHERE ps.playlist_id = :playlistId ORDER BY ps.song_order ASC")
    suspend fun getSongsForPlaylistOnce(playlistId: String): List<SongEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistSong(playlistSong: PlaylistSongEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistSongs(playlistSongs: List<PlaylistSongEntity>)

    @Query("DELETE FROM playlist_songs WHERE playlist_id = :playlistId AND song_id = :songId")
    suspend fun removePlaylistSong(playlistId: String, songId: String)

    @Query("DELETE FROM playlist_songs WHERE playlist_id = :playlistId")
    suspend fun clearPlaylistSongs(playlistId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM playlist_songs WHERE playlist_id = :playlistId AND song_id = :songId)")
    suspend fun isSongInPlaylist(playlistId: String, songId: String): Boolean

    @Query("UPDATE playlists SET local_image_path = NULL WHERE id = :playlistId")
    suspend fun clearLocalImagePath(playlistId: String)

    @Query("""
        SELECT COUNT(*) FROM playlists p
        LEFT JOIN downloaded_collections dc ON dc.parent_type = 'playlist' AND dc.parent_id = p.id
        WHERE p.image_path = :imagePath
          AND (p.is_downloaded = 1 OR dc.id IS NOT NULL)
    """)
    suspend fun countDownloadedPlaylistsByImagePath(imagePath: String): Int

    @Query("UPDATE playlist_songs SET playlist_id = :newPlaylistId WHERE playlist_id = :oldPlaylistId")
    suspend fun updatePlaylistIdForSongs(oldPlaylistId: String, newPlaylistId: String)

    // Sync outbox
    @Query("SELECT * FROM playlists WHERE sync_status != ${SyncStatus.SYNCED}")
    suspend fun getPendingPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_songs WHERE sync_status != ${SyncStatus.SYNCED}")
    suspend fun getPendingPlaylistSongs(): List<PlaylistSongEntity>
}

@Dao
interface LikedSongDao {
    @Query("SELECT DISTINCT song_id FROM liked_songs WHERE sync_status != ${SyncStatus.PENDING_DELETE}")
    fun getLikedSongIds(): Flow<List<String>>

    @Query("SELECT DISTINCT song_id FROM liked_songs WHERE sync_status != ${SyncStatus.PENDING_DELETE}")
    fun getAllLikedSongIds(): Flow<List<String>>

    @Query("SELECT s.* FROM songs s INNER JOIN liked_songs ls ON s.id = ls.song_id WHERE ls.sync_status != ${SyncStatus.PENDING_DELETE} GROUP BY s.id ORDER BY MAX(ls.created_at) DESC")
    fun getLikedSongs(): Flow<List<SongEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM liked_songs WHERE song_id = :songId AND sync_status != ${SyncStatus.PENDING_DELETE})")
    suspend fun isSongLiked(songId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLikedSong(likedSong: LikedSongEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLikedSongs(likedSongs: List<LikedSongEntity>)

    @Query("DELETE FROM liked_songs WHERE song_id = :songId")
    suspend fun deleteLikedSong(songId: String)

    @Query("SELECT * FROM liked_songs WHERE sync_status != ${SyncStatus.SYNCED}")
    suspend fun getPendingLikedSongs(): List<LikedSongEntity>

    @Query("SELECT * FROM liked_songs WHERE song_id = :songId LIMIT 1")
    suspend fun getLikedSong(songId: String): LikedSongEntity?

    @Query("DELETE FROM liked_songs WHERE sync_status = ${SyncStatus.SYNCED} AND song_id NOT IN (:remoteSongIds)")
    suspend fun deleteSyncedLikesNotIn(remoteSongIds: List<String>)

    @Query("DELETE FROM liked_songs WHERE sync_status = ${SyncStatus.SYNCED}")
    suspend fun deleteAllSyncedLikes()
}

data class SavedAlbumAccessItem(
    val id: String,
    val title: String?,
    val image_path: String?,
    val last_accessed_at: String?
)

data class AvailableAlbumItem(
    val id: String,
    val title: String?,
    val image_path: String?,
    val local_image_path: String?,
    val artist_id: String?,
    val last_accessed_at: String?,
    val created_at: String,
    val is_downloaded: Boolean,
    val is_saved: Boolean = false
)

data class SavedArtistAccessItem(
    val id: String,
    val name: String?,
    val image_path: String?,
    val last_accessed_at: String?
)

data class AvailableArtistItem(
    val id: String,
    val name: String?,
    val image_path: String?,
    val local_image_path: String?,
    val last_accessed_at: String?,
    val created_at: String
)

@Dao
interface SavedAlbumDao {
    @Query("SELECT DISTINCT album_id FROM saved_albums WHERE sync_status != ${SyncStatus.PENDING_DELETE}")
    fun getSavedAlbumIds(): Flow<List<String>>

    @Query("SELECT a.* FROM albums a INNER JOIN saved_albums sa ON a.id = sa.album_id WHERE sa.sync_status != ${SyncStatus.PENDING_DELETE} GROUP BY a.id ORDER BY MAX(sa.last_accessed_at) DESC")
    fun getSavedAlbums(): Flow<List<AlbumEntity>>

    @Query("SELECT a.* FROM albums a INNER JOIN saved_albums sa ON a.id = sa.album_id WHERE sa.sync_status != ${SyncStatus.PENDING_DELETE} GROUP BY a.id ORDER BY MAX(sa.last_accessed_at) DESC LIMIT 6")
    suspend fun getSavedAlbumsList(): List<AlbumEntity>

    @Query("SELECT a.id, a.title, a.image_path, MAX(sa.last_accessed_at) AS last_accessed_at FROM albums a INNER JOIN saved_albums sa ON a.id = sa.album_id WHERE sa.sync_status != ${SyncStatus.PENDING_DELETE} GROUP BY a.id ORDER BY last_accessed_at DESC LIMIT 6")
    suspend fun getSavedAlbumsWithAccessList(): List<SavedAlbumAccessItem>

    @Query("""
        SELECT DISTINCT a.* FROM albums a 
        INNER JOIN song_downloads sd ON a.id = sd.parent_id AND sd.parent_type = 'album'
        ORDER BY a.title ASC
    """)
    fun getDownloadedAlbums(): Flow<List<AlbumEntity>>

    @Query("""
        SELECT a.* FROM albums a 
        LEFT JOIN saved_albums sa ON a.id = sa.album_id AND sa.sync_status != ${SyncStatus.PENDING_DELETE}
        LEFT JOIN song_downloads sd ON a.id = sd.parent_id AND sd.parent_type = 'album'
        WHERE sa.album_id IS NOT NULL OR sd.id IS NOT NULL
        GROUP BY a.id
        ORDER BY MAX(COALESCE(sa.last_accessed_at, a.created_at)) DESC
    """)
    suspend fun getAllAvailableAlbums(): List<AlbumEntity>

    @Query("""
        SELECT a.id, a.title, a.image_path, a.local_image_path, a.artist_id, a.created_at,
               MAX(COALESCE(sa.last_accessed_at, a.created_at)) AS last_accessed_at,
               MAX(CASE WHEN sd.id IS NOT NULL THEN 1 ELSE 0 END) AS is_downloaded,
               MAX(CASE WHEN sa.album_id IS NOT NULL THEN 1 ELSE 0 END) AS is_saved
        FROM albums a 
        LEFT JOIN saved_albums sa ON a.id = sa.album_id AND sa.sync_status != ${SyncStatus.PENDING_DELETE}
        LEFT JOIN song_downloads sd ON a.id = sd.parent_id AND sd.parent_type = 'album'
        WHERE sa.album_id IS NOT NULL OR sd.id IS NOT NULL
        GROUP BY a.id
        ORDER BY last_accessed_at DESC
    """)
    suspend fun getAllAvailableAlbumsWithAccess(): List<AvailableAlbumItem>

    @Query("UPDATE saved_albums SET is_downloaded = :isDownloaded WHERE album_id = :albumId")
    suspend fun updateSavedAlbumDownloaded(albumId: String, isDownloaded: Boolean)

    @Query("SELECT EXISTS(SELECT 1 FROM saved_albums WHERE album_id = :albumId AND sync_status != ${SyncStatus.PENDING_DELETE})")
    suspend fun isAlbumSaved(albumId: String): Boolean

    @Query("SELECT * FROM saved_albums WHERE album_id = :albumId LIMIT 1")
    suspend fun getSavedAlbum(albumId: String): SavedAlbumEntity?

    @Query("UPDATE saved_albums SET last_accessed_at = :lastAccessedAt, sync_status = :syncStatus WHERE album_id = :albumId")
    suspend fun updateLastAccessed(albumId: String, lastAccessedAt: String, syncStatus: Int = SyncStatus.PENDING_INSERT)

    @Query("UPDATE saved_albums SET is_downloaded = 0")
    suspend fun markAllAlbumsUnDownloaded()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavedAlbum(savedAlbum: SavedAlbumEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavedAlbums(savedAlbums: List<SavedAlbumEntity>)

    @Query("DELETE FROM saved_albums WHERE album_id = :albumId")
    suspend fun deleteSavedAlbum(albumId: String)

    @Query("SELECT * FROM saved_albums WHERE sync_status != ${SyncStatus.SYNCED}")
    suspend fun getPendingSavedAlbums(): List<SavedAlbumEntity>
}

@Dao
interface SavedArtistDao {
    @Query("SELECT DISTINCT artist_id FROM saved_artists WHERE sync_status != ${SyncStatus.PENDING_DELETE}")
    fun getSavedArtistIds(): Flow<List<String>>

    @Query("SELECT a.* FROM artists a INNER JOIN saved_artists sa ON a.id = sa.artist_id WHERE sa.sync_status != ${SyncStatus.PENDING_DELETE} GROUP BY a.id ORDER BY MAX(sa.last_accessed_at) DESC")
    fun getSavedArtists(): Flow<List<ArtistEntity>>

    @Query("""
        SELECT a.* FROM artists a 
        INNER JOIN saved_artists sa ON a.id = sa.artist_id 
        WHERE sa.sync_status != ${SyncStatus.PENDING_DELETE}
        GROUP BY a.id
        ORDER BY MAX(sa.last_accessed_at) DESC
    """)
    suspend fun getAllAvailableArtists(): List<ArtistEntity>

    @Query("""
        SELECT a.id, a.name, a.image_path, a.local_image_path, a.created_at,
               MAX(COALESCE(sa.last_accessed_at, a.created_at)) AS last_accessed_at
        FROM artists a 
        INNER JOIN saved_artists sa ON a.id = sa.artist_id 
        WHERE sa.sync_status != ${SyncStatus.PENDING_DELETE}
        GROUP BY a.id
        ORDER BY last_accessed_at DESC
    """)
    suspend fun getAllAvailableArtistsWithAccess(): List<AvailableArtistItem>

    @Query("SELECT a.* FROM artists a INNER JOIN saved_artists sa ON a.id = sa.artist_id WHERE sa.sync_status != ${SyncStatus.PENDING_DELETE} GROUP BY a.id ORDER BY MAX(sa.last_accessed_at) DESC LIMIT 6")
    suspend fun getSavedArtistsList(): List<ArtistEntity>

    @Query("SELECT a.id, a.name, a.image_path, MAX(sa.last_accessed_at) AS last_accessed_at FROM artists a INNER JOIN saved_artists sa ON a.id = sa.artist_id WHERE sa.sync_status != ${SyncStatus.PENDING_DELETE} GROUP BY a.id ORDER BY last_accessed_at DESC LIMIT 6")
    suspend fun getSavedArtistsWithAccessList(): List<SavedArtistAccessItem>

    @Query("SELECT EXISTS(SELECT 1 FROM saved_artists WHERE artist_id = :artistId AND sync_status != ${SyncStatus.PENDING_DELETE})")
    suspend fun isArtistSaved(artistId: String): Boolean

    @Query("SELECT * FROM saved_artists WHERE artist_id = :artistId LIMIT 1")
    suspend fun getSavedArtist(artistId: String): SavedArtistEntity?

    @Query("UPDATE saved_artists SET last_accessed_at = :lastAccessedAt, sync_status = :syncStatus WHERE artist_id = :artistId")
    suspend fun updateLastAccessed(artistId: String, lastAccessedAt: String, syncStatus: Int = SyncStatus.PENDING_INSERT)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavedArtist(savedArtist: SavedArtistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavedArtists(savedArtists: List<SavedArtistEntity>)

    @Query("DELETE FROM saved_artists WHERE artist_id = :artistId")
    suspend fun deleteSavedArtist(artistId: String)

    @Query("DELETE FROM saved_artists WHERE artist_id = :artistId")
    suspend fun deleteSavedArtistEverywhere(artistId: String)

    @Query("SELECT * FROM saved_artists WHERE sync_status != ${SyncStatus.SYNCED}")
    suspend fun getPendingSavedArtists(): List<SavedArtistEntity>
}

@Dao
interface GeneratedPlaylistDao {
    @Query("SELECT * FROM generated_playlists ORDER BY created_at DESC")
    fun getUserMixes(): Flow<List<GeneratedPlaylistEntity>>

    @Query("SELECT * FROM generated_playlists ORDER BY created_at DESC LIMIT 5")
    suspend fun getUserMixesList(): List<GeneratedPlaylistEntity>

    @Query("SELECT * FROM generated_playlists ORDER BY created_at DESC")
    suspend fun getAllAvailableMixes(): List<GeneratedPlaylistEntity>

    @Query("SELECT * FROM generated_playlists WHERE id = :mixId")
    suspend fun getMixById(mixId: String): GeneratedPlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMix(mix: GeneratedPlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMixes(mixes: List<GeneratedPlaylistEntity>)

    @Query("UPDATE generated_playlists SET is_downloaded = 0")
    suspend fun markAllMixesUnDownloaded()

    @Query("UPDATE generated_playlists SET is_downloaded = :isDownloaded WHERE id = :mixId")
    suspend fun updateMixDownloaded(mixId: String, isDownloaded: Boolean)

    @Query("""
        SELECT COUNT(*) FROM generated_playlists gp
        LEFT JOIN downloaded_collections dc ON dc.parent_type = 'mix' AND dc.parent_id = gp.id
        WHERE gp.image_url = :imageUrl
          AND (gp.is_downloaded = 1 OR dc.id IS NOT NULL)
    """)
    suspend fun countDownloadedMixesByImageUrl(imageUrl: String): Int

    @Query("DELETE FROM generated_playlists WHERE id = :mixId")
    suspend fun deleteMix(mixId: String)
}

@Dao
interface PlaybackStateDao {
    @Query("SELECT * FROM playback_state ORDER BY updated_at DESC LIMIT 1")
    suspend fun getPlaybackState(): PlaybackStateEntity?

    @Query("SELECT * FROM playback_state ORDER BY updated_at DESC LIMIT 1")
    suspend fun getLatestPlaybackState(): PlaybackStateEntity?

    @Query("SELECT * FROM playback_state WHERE user_id = :userId LIMIT 1")
    suspend fun getPlaybackStateForUser(userId: String): PlaybackStateEntity?

    @Query("SELECT * FROM playback_state WHERE sync_status != ${SyncStatus.SYNCED} ORDER BY updated_at DESC LIMIT 1")
    suspend fun getPendingPlaybackState(): PlaybackStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePlaybackState(playbackState: PlaybackStateEntity)

    @Query("UPDATE playback_state SET sync_status = ${SyncStatus.SYNCED} WHERE user_id = :userId AND updated_at = :updatedAt")
    suspend fun markPlaybackStateSynced(userId: String, updatedAt: String)

    @Query("DELETE FROM playback_state WHERE user_id != :userId")
    suspend fun deleteOtherUsersPlaybackState(userId: String)

    @Query("DELETE FROM playback_state")
    suspend fun clearAllPlaybackState()
}

@Dao
interface UserContextSettingsDao {
    @Query("SELECT * FROM user_context_settings WHERE context_id = :contextId LIMIT 1")
    suspend fun getContextSetting(contextId: String): UserContextSettingEntity?

    @Query("SELECT * FROM user_context_settings WHERE context_id = :contextId LIMIT 1")
    suspend fun getContextSettingByContextId(contextId: String): UserContextSettingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveContextSetting(setting: UserContextSettingEntity)

    @Query("DELETE FROM user_context_settings WHERE context_id = :contextId")
    suspend fun deleteContextSetting(contextId: String)

    @Query("SELECT * FROM user_context_settings WHERE sync_status != ${SyncStatus.SYNCED}")
    suspend fun getPendingContextSettings(): List<UserContextSettingEntity>
}

@Dao
interface ListeningHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistory(item: ListeningHistoryEntity)

    @Query("SELECT * FROM listening_history WHERE sync_status != ${SyncStatus.SYNCED} ORDER BY played_at ASC")
    suspend fun getPendingHistory(): List<ListeningHistoryEntity>

    @Query("UPDATE listening_history SET sync_status = ${SyncStatus.SYNCED} WHERE id = :id")
    suspend fun markHistorySynced(id: String)

    @Query("DELETE FROM listening_history WHERE id = :id")
    suspend fun deleteHistory(id: String)
}

@Dao
interface SearchHistoryDao {
    @Query("SELECT * FROM search_history ORDER BY updated_at DESC LIMIT 20")
    fun getRecentSearches(): Flow<List<SearchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSearch(item: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE id = :id")
    suspend fun deleteSearch(id: String)

    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()
}

@Dao
interface SongDownloadDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDownloadReference(ref: SongDownloadEntity)

    @Query("SELECT * FROM song_downloads WHERE song_id = :songId")
    suspend fun getReferencesForSong(songId: String): List<SongDownloadEntity>

    @Query("SELECT COUNT(*) FROM song_downloads WHERE song_id = :songId")
    suspend fun getReferenceCount(songId: String): Int

    @Query("DELETE FROM song_downloads WHERE song_id = :songId AND parent_type = :parentType AND parent_id = :parentId")
    suspend fun removeDownloadReference(songId: String, parentType: String, parentId: String)

    @Query("DELETE FROM song_downloads WHERE song_id = :songId")
    suspend fun removeAllReferencesForSong(songId: String)

    @Query("DELETE FROM song_downloads WHERE parent_type = :parentType AND parent_id = :parentId")
    suspend fun removeParentReferences(parentType: String, parentId: String)

    @Query("DELETE FROM song_downloads")
    suspend fun clearAllDownloads()

    @Query("SELECT EXISTS(SELECT 1 FROM song_downloads WHERE song_id = :songId)")
    suspend fun isSongReferenced(songId: String): Boolean

    @Query("SELECT DISTINCT file_path FROM song_downloads")
    suspend fun getAllDownloadedFilePaths(): List<String>

    @Query("SELECT song_id FROM song_downloads WHERE parent_type = :parentType AND parent_id = :parentId")
    suspend fun getSongIdsForParent(parentType: String, parentId: String): List<String>

    @Query("SELECT DISTINCT song_id FROM song_downloads")
    suspend fun getDownloadedSongIdsForUser(): List<String>

    @Query("SELECT DISTINCT parent_type || ':' || parent_id FROM song_downloads")
    suspend fun getDownloadedParentKeys(): List<String>

    @Query("SELECT DISTINCT parent_type || ':' || parent_id FROM song_downloads")
    suspend fun getAllDownloadedParentKeys(): List<String>

    @Query("UPDATE song_downloads SET parent_id = :newParentId WHERE parent_type = 'playlist' AND parent_id = :oldParentId")
    suspend fun updatePlaylistParentId(oldParentId: String, newParentId: String)
}

@Dao
interface DownloadQueueDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueue(item: DownloadQueueEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueueAll(items: List<DownloadQueueEntity>)

    @Query("SELECT * FROM download_queue WHERE status = 'QUEUED' ORDER BY created_at ASC LIMIT 1")
    suspend fun getNextQueuedItem(): DownloadQueueEntity?

    @Query("SELECT * FROM download_queue WHERE song_id = :songId AND parent_type = :parentType AND parent_id = :parentId LIMIT 1")
    suspend fun getItem(songId: String, parentType: String, parentId: String): DownloadQueueEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM download_queue WHERE song_id = :songId AND parent_type = :parentType AND parent_id = :parentId)")
    suspend fun exists(songId: String, parentType: String, parentId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM download_queue WHERE song_id = :songId AND status IN ('QUEUED', 'DOWNLOADING', 'PAUSED') AND NOT (parent_type = :excludeParentType AND parent_id = :excludeParentId))")
    suspend fun hasOtherPendingEntriesForSong(songId: String, excludeParentType: String, excludeParentId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM download_queue WHERE song_id = :songId AND status IN ('QUEUED', 'DOWNLOADING', 'PAUSED'))")
    suspend fun hasAnyPendingEntryForSong(songId: String): Boolean

    @Query("SELECT * FROM download_queue")
    fun getAllQueueFlow(): Flow<List<DownloadQueueEntity>>

    @Query("SELECT * FROM download_queue WHERE parent_type = :parentType AND parent_id = :parentId")
    fun getQueueForParentFlow(parentType: String, parentId: String): Flow<List<DownloadQueueEntity>>

    @Query("SELECT * FROM download_queue WHERE parent_type = :parentType AND parent_id = :parentId")
    suspend fun getQueueForParent(parentType: String, parentId: String): List<DownloadQueueEntity>

    @Query("UPDATE download_queue SET status = :status, bytes_downloaded = :bytesDownloaded, total_bytes = :totalBytes WHERE song_id = :songId AND parent_type = :parentType AND parent_id = :parentId")
    suspend fun updateProgress(songId: String, parentType: String, parentId: String, status: String, bytesDownloaded: Long, totalBytes: Long)

    @Query("UPDATE download_queue SET status = :status, error_message = :error WHERE song_id = :songId AND parent_type = :parentType AND parent_id = :parentId")
    suspend fun updateStatus(songId: String, parentType: String, parentId: String, status: String, error: String? = null)

    @Query("DELETE FROM download_queue WHERE song_id = :songId AND parent_type = :parentType AND parent_id = :parentId")
    suspend fun remove(songId: String, parentType: String, parentId: String)

    @Query("DELETE FROM download_queue WHERE parent_type = :parentType AND parent_id = :parentId")
    suspend fun removeForParent(parentType: String, parentId: String)

    @Query("DELETE FROM download_queue WHERE status = 'COMPLETED'")
    suspend fun clearCompleted()

    @Query("SELECT COUNT(*) FROM download_queue WHERE parent_type = :parentType AND parent_id = :parentId AND status NOT IN ('COMPLETED', 'FAILED')")
    suspend fun getRemainingCountForParent(parentType: String, parentId: String): Int

    @Query("SELECT COUNT(*) FROM download_queue WHERE status = 'QUEUED'")
    suspend fun getTotalPendingCount(): Int

    @Query("UPDATE download_queue SET status = 'QUEUED' WHERE status = 'DOWNLOADING'")
    suspend fun resetDownloadingToQueued()

    @Query("UPDATE download_queue SET status = 'PAUSED' WHERE parent_type = :parentType AND parent_id = :parentId AND status IN ('QUEUED', 'DOWNLOADING')")
    suspend fun pauseQueueForParent(parentType: String, parentId: String)

    @Query("UPDATE download_queue SET status = 'QUEUED' WHERE parent_type = :parentType AND parent_id = :parentId AND status = 'PAUSED'")
    suspend fun resumeQueueForParent(parentType: String, parentId: String)
}

@Dao
interface DownloadedCollectionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCollection(collection: DownloadedCollectionEntity)

    @Query("SELECT * FROM downloaded_collections WHERE id = :id")
    suspend fun getCollection(id: String): DownloadedCollectionEntity?

    @Query("SELECT * FROM downloaded_collections WHERE parent_type = :parentType AND parent_id = :parentId")
    suspend fun getCollectionByParent(parentType: String, parentId: String): DownloadedCollectionEntity?

    @Query("SELECT * FROM downloaded_collections")
    fun getAllCollectionsFlow(): Flow<List<DownloadedCollectionEntity>>

    @Query("SELECT * FROM downloaded_collections")
    suspend fun getAllCollections(): List<DownloadedCollectionEntity>

    @Query("UPDATE downloaded_collections SET status = :status WHERE parent_type = :parentType AND parent_id = :parentId")
    suspend fun updateStatus(parentType: String, parentId: String, status: String)

    @Query("DELETE FROM downloaded_collections WHERE parent_type = :parentType AND parent_id = :parentId")
    suspend fun removeCollection(parentType: String, parentId: String)

    @Query("DELETE FROM downloaded_collections")
    suspend fun clearAll()
}

