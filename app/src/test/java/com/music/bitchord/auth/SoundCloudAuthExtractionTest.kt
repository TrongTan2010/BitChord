package com.music.bitchord.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SoundCloudAuthExtractionTest {

    @Test
    fun extractSoundCloudOAuthTokenFromCookieHeader_handlesStandardEncodedAndQuotedTokens() {
        val standard = "sc_anonymous_id=123; oauth_token=2-298451-12345678-abcdef123456; path=/"
        assertEquals("2-298451-12345678-abcdef123456", extractSoundCloudOAuthTokenFromCookieHeader(standard))

        val quotedAndEncoded = "foo=bar; oauth_token=%222-298451-99999999-xyz789%22; bar=baz"
        assertEquals("2-298451-99999999-xyz789", extractSoundCloudOAuthTokenFromCookieHeader(quotedAndEncoded))

        val altName = "sc_oauth_token=2-111111-22222222-tokenvalue"
        assertEquals("2-111111-22222222-tokenvalue", extractSoundCloudOAuthTokenFromCookieHeader(altName))

        assertNull(extractSoundCloudOAuthTokenFromCookieHeader("sc_anonymous_id=12345"))
        assertNull(extractSoundCloudOAuthTokenFromCookieHeader("oauth_token=null"))
        assertNull(extractSoundCloudOAuthTokenFromCookieHeader("oauth_token=\"\""))
    }

    @Test
    fun extractSoundCloudTokenFromAuthHeader_handlesOAuthAndBearer() {
        assertEquals(
            "2-298451-12345678-abcdef123456",
            extractSoundCloudTokenFromAuthHeader("OAuth 2-298451-12345678-abcdef123456"),
        )
        assertEquals(
            "2-298451-12345678-bearer999",
            extractSoundCloudTokenFromAuthHeader("Bearer 2-298451-12345678-bearer999"),
        )
        assertNull(extractSoundCloudTokenFromAuthHeader("Basic dXNlcjpwYXNz"))
        assertNull(extractSoundCloudTokenFromAuthHeader("OAuth short"))
    }
}
