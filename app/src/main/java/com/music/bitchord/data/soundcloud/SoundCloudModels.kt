package com.music.bitchord.data.soundcloud

/** Page browse prefix for SoundCloud playlists and sets in DetailScreen. */
const val SOUNDCLOUD_PAGE_PREFIX = "soundcloud:playlist:"

/** Page browse prefix for SoundCloud artists/users in DetailScreen. */
const val SOUNDCLOUD_ARTIST_PREFIX = "soundcloud:artist:"

data class SoundCloudTrack(
    val rawId: Long,
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Int,
    val artworkUrl: String?,
    val permalinkUrl: String?,
    val genre: String?,
    val isPreviewOnly: Boolean = false,
)

data class SoundCloudPlaylist(
    val id: Long,
    val title: String,
    val artist: String?,
    val artworkUrl: String?,
    val trackCount: Int,
)

data class SoundCloudStream(
    val streamUrl: String,
    val mimeType: String,
    val isHls: Boolean,
    val codec: String,
    val bitrateKbps: Int,
)

data class SoundCloudUser(
    val id: Long,
    val username: String,
    val avatarUrl: String?,
    val trackCount: Int = 0,
    val followersCount: Int = 0,
)
