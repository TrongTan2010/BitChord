package com.music.bitchord.data.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpotifyLibraryTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun playlistsIncludeFolderLeaves() {
        val root = json.parseToJsonElement(
            """
            {"data":{"me":{"libraryV3":{"totalCount":1,"items":[
              {"item":{"__typename":"PlaylistResponseWrapper","_uri":"spotify:playlist:abc","data":{
                "__typename":"Playlist","name":"Road","ownerV2":{"data":{"name":"Amit"}},
                "images":{"items":[{"sources":[{"url":"https://i.scdn.co/x"}]}]}
              }}}
            ]}}}}
            """.trimIndent(),
        ).jsonObject
        val (items, total) = parsePlaylistPage(root)
        assertEquals(1, total)
        assertEquals("abc", items.single().id)
        assertEquals("Road", items.single().name)
        assertEquals("Amit", items.single().owner)
        assertEquals("https://i.scdn.co/x", items.single().imageUrl)
    }

    @Test
    fun tracksReadTitleArtistAndDuration() {
        val root = json.parseToJsonElement(
            """
            {"data":{"playlistV2":{"content":{"totalCount":1,"items":[
              {"itemV2":{"data":{
                "name":"Song","uri":"spotify:track:t1",
                "artists":{"items":[{"uri":"spotify:artist:a","profile":{"name":"Artist"}}]},
                "albumOfTrack":{"name":"Album","coverArt":{"sources":[{"url":"https://img"}]}},
                "duration":{"totalMilliseconds":180000}
              }}}
            ]}}}}
            """.trimIndent(),
        ).jsonObject
        val track = parseTrackPage(root).first.single()
        assertEquals("t1", track.id)
        assertEquals("Song", track.title)
        assertEquals("Artist", track.artist)
        assertEquals("Album", track.album)
        assertEquals(180000, track.durationMs)
        assertEquals("https://img", track.imageUrl)
    }

    @Test
    fun playlistIdsComeFromLinksAndUris() {
        val id = "37i9dQZF1DXcBWIGoYBM5M"
        assertEquals(id, SpotifyImporter.extractPlaylistId("https://open.spotify.com/playlist/$id"))
        assertEquals(id, SpotifyImporter.extractPlaylistId("  https://open.spotify.com/playlist/$id?si=abc123  "))
        assertEquals(id, SpotifyImporter.extractPlaylistId("https://open.spotify.com/intl-id/playlist/$id"))
        assertEquals(id, SpotifyImporter.extractPlaylistId("spotify:playlist:$id"))
        assertNull(SpotifyImporter.extractPlaylistId("https://open.spotify.com/album/$id"))
        assertNull(SpotifyImporter.extractPlaylistId("https://notspotify.com/playlist/$id"))
        assertNull(SpotifyImporter.extractPlaylistId("ftp://open.spotify.com/playlist/$id"))
        assertNull(SpotifyImporter.extractPlaylistId("https://open.spotify.com/playlist/short"))
        assertNull(SpotifyImporter.extractPlaylistId(""))
    }

    @Test
    fun parseHomeFeedShelvesExtractsMusicAndSkipsPodcasts() {
        val root = json.parseToJsonElement(
            """
            {"data":{"home":{"sectionContainer":{"sections":{"items":[
              {"data":{"__typename":"HomeShortsSectionData","title":{"transformedLabel":""}},
               "sectionItems":{"items":[
                 {"content":{"__typename":"TrackResponseWrapper","data":{
                   "__typename":"Track","uri":"spotify:track:tr1","name":"Blinding Lights",
                   "artists":{"items":[{"profile":{"name":"The Weeknd"}}]},
                   "albumOfTrack":{"coverArt":{"sources":[{"url":"https://img/tr1_sm","width":64},{"url":"https://img/tr1_lg","width":640}]}}
                 }}},
                 {"content":{"__typename":"AlbumResponseWrapper","data":{
                   "__typename":"Album","uri":"spotify:album:al1","name":"After Hours",
                   "artists":{"items":[{"profile":{"name":"The Weeknd"}}]},
                   "coverArt":{"sources":[{"url":"https://img/al1","width":640}]}
                 }}},
                 {"content":{"__typename":"ArtistResponseWrapper","data":{
                   "__typename":"Artist","uri":"spotify:artist:ar1",
                   "profile":{"name":"The Weeknd"},
                   "visuals":{"avatarImage":{"sources":[{"url":"https://img/ar1","width":640}]}}
                 }}},
                 {"content":{"__typename":"PlaylistResponseWrapper","data":{
                   "__typename":"Playlist","uri":"spotify:playlist:pl1","name":"Daily Mix 1",
                   "ownerV2":{"data":{"name":"Spotify"}},
                   "images":{"items":[{"sources":[{"url":"https://img/pl1","width":640}]}]}
                 }}},
                 {"content":{"__typename":"PodcastOrAudiobookResponseWrapper","data":{
                   "__typename":"Podcast","uri":"spotify:show:sh1","name":"Some Podcast"
                 }}}
               ]}},
              {"data":{"__typename":"HomeGenericSectionData","title":{"transformedLabel":"Podcasts Only"}},
               "sectionItems":{"items":[
                 {"content":{"__typename":"PodcastOrAudiobookResponseWrapper","data":{
                   "__typename":"Podcast","uri":"spotify:show:sh2","name":"Another Podcast"
                 }}}
               ]}}
            ]}}}}}
            """.trimIndent(),
        ).jsonObject

        val shelves = parseHomeFeedShelves(root) { id -> "bitchord://source?s=spotify&t=$id" }
        assertEquals(1, shelves.size)
        val shelf = shelves.single()
        assertEquals("Jump back in", shelf.title)
        assertEquals(4, shelf.items.size)

        assertEquals("Blinding Lights", shelf.items[0].title)
        assertEquals("bitchord://source?s=spotify&t=tr1", shelf.items[0].videoId)
        assertNull(shelf.items[0].browseId)
        assertEquals("https://img/tr1_lg", shelf.items[0].thumbnailUrl)

        assertEquals("After Hours", shelf.items[1].title)
        assertNull(shelf.items[1].videoId)
        assertEquals("${SPOTIFY_ALBUM_PREFIX}al1", shelf.items[1].browseId)

        assertEquals("The Weeknd", shelf.items[2].title)
        assertEquals("${SPOTIFY_ARTIST_PREFIX}ar1", shelf.items[2].browseId)

        assertEquals("Daily Mix 1", shelf.items[3].title)
        assertEquals("${SPOTIFY_PAGE_PREFIX}pl1", shelf.items[3].browseId)
    }

    @Test
    fun parseAlbumTracksAndArtistOverviewTopTracks() {
        val albumRoot = json.parseToJsonElement(
            """
            {"data":{"albumUnion":{
              "__typename":"Album","name":"Dawn FM",
              "coverArt":{"sources":[{"url":"https://img/dawn","width":640}]},
              "tracksV2":{"items":[
                {"track":{
                  "uri":"spotify:track:t10","name":"Gasoline",
                  "artists":{"items":[{"profile":{"name":"The Weeknd"}}]},
                  "duration":{"totalMilliseconds":212000}
                }}
              ]}
            }}}
            """.trimIndent(),
        ).jsonObject
        val albumTracks = parseAlbumTracks(albumRoot)
        assertEquals(1, albumTracks.size)
        assertEquals("t10", albumTracks[0].id)
        assertEquals("Gasoline", albumTracks[0].title)
        assertEquals("Dawn FM", albumTracks[0].album)
        assertEquals("https://img/dawn", albumTracks[0].imageUrl)

        val artistRoot = json.parseToJsonElement(
            """
            {"data":{"artistUnion":{
              "__typename":"Artist","profile":{"name":"Daft Punk"},
              "discography":{"topTracks":{"items":[
                {"track":{
                  "uri":"spotify:track:t20","name":"Instant Crush",
                  "artists":{"items":[{"profile":{"name":"Daft Punk"}},{"profile":{"name":"Julian Casablancas"}}]},
                  "albumOfTrack":{"name":"RAM","coverArt":{"sources":[{"url":"https://img/ram","width":640}]}},
                  "duration":{"totalMilliseconds":337000}
                }}
              ]}}
            }}}
            """.trimIndent(),
        ).jsonObject
        val topTracks = parseArtistOverviewTopTracks(artistRoot)
        assertEquals(1, topTracks.size)
        assertEquals("t20", topTracks[0].id)
        assertEquals("Daft Punk, Julian Casablancas", topTracks[0].artist)
        assertEquals("RAM", topTracks[0].album)
    }
}
