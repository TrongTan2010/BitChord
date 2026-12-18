package com.music.bitchord

import com.music.bitchord.data.model.CatalogSource
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import com.music.bitchord.ui.MainViewModel

class HomeCatalogIdentityTest {
    @Test
    fun `soundcloud identity follows connected account`() {
        assertEquals(
            "soundcloud:user:alice",
            MainViewModel.homeCatalogIdentity(
                CatalogSource.SOUNDCLOUD,
                listenerKey = "youtube:user",
                soundcloudUsername = "alice",
                spotifyToken = "",
            ),
        )
        assertNotEquals(
            MainViewModel.homeCatalogIdentity(
                CatalogSource.SOUNDCLOUD,
                listenerKey = "youtube:user",
                soundcloudUsername = "alice",
                spotifyToken = "",
            ),
            MainViewModel.homeCatalogIdentity(
                CatalogSource.SOUNDCLOUD,
                listenerKey = "youtube:user",
                soundcloudUsername = "bob",
                spotifyToken = "",
            ),
        )
    }

    @Test
    fun `spotify identity follows connected session`() {
        val first = MainViewModel.homeCatalogIdentity(
            CatalogSource.SPOTIFY,
            listenerKey = null,
            soundcloudUsername = "",
            spotifyToken = "session-a",
        )
        val second = MainViewModel.homeCatalogIdentity(
            CatalogSource.SPOTIFY,
            listenerKey = null,
            soundcloudUsername = "",
            spotifyToken = "session-b",
        )
        assertNotEquals(first, second)
        assertNull(
            MainViewModel.homeCatalogIdentity(
                CatalogSource.SPOTIFY,
                listenerKey = null,
                soundcloudUsername = "",
                spotifyToken = "",
            ),
        )
    }
}
