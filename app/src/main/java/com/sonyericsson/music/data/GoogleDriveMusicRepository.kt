package com.sonyericsson.music.data

import android.content.Context
import android.net.Uri
import com.sonyericsson.music.model.Track
import com.sonyericsson.music.model.TrackSource
import com.sonyericsson.sync.SonyAuthManager
import com.sonyericsson.sync.SonyDriveApiClient
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.zip.CRC32
import kotlin.coroutines.resume

class GoogleDriveMusicRepository(private val context: Context) {

    private val walkmanPrefs = WalkmanPreferences(context)

    suspend fun loadCloudTracks(): List<Track> = suspendCancellableCoroutine { cont ->
        val auth = SonyAuthManager.getInstance(context)
        if (!auth.isSignedIn) {
            cont.resume(emptyList())
            return@suspendCancellableCoroutine
        }
        SonyDriveApiClient.getInstance().listAudioFiles(
            context,
            object : SonyDriveApiClient.DriveCallback<List<SonyDriveApiClient.DriveAudioFile>> {
                override fun onSuccess(result: List<SonyDriveApiClient.DriveAudioFile>?) {
                    val overrides = walkmanPrefs.trackOverrides
                    val tracks = result.orEmpty().map { file ->
                        val displayName = file.name.substringBeforeLast('.')
                            .ifBlank { file.name }
                        val rawTrack = Track(
                            id = stableDriveTrackId(file.id),
                            title = displayName,
                            artist = "Google Drive",
                            album = "Cloud Library",
                            albumId = -1L,
                            durationMs = 0L,
                            contentUri = Uri.parse("https://www.googleapis.com/drive/v3/files/${file.id}?alt=media"),
                            artworkUri = null,
                            folderPath = "/Google Drive",
                            folderName = "Google Drive",
                            source = TrackSource.GOOGLE_DRIVE,
                            driveFileId = file.id,
                            originalTitle = displayName,
                        )
                        walkmanPrefs.applyTrackOverride(rawTrack, overrides)
                    }
                    if (cont.isActive) cont.resume(tracks)
                }

                override fun onError(error: String) {
                    if (cont.isActive) cont.resume(emptyList())
                }
            }
        )
    }

    private fun stableDriveTrackId(fileId: String): Long {
        val crc = CRC32().apply { update(fileId.toByteArray(Charsets.UTF_8)) }.value
        return -100_000L - crc
    }
}
