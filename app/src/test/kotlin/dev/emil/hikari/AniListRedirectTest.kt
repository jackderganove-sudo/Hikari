package dev.emil.hikari

import dev.emil.hikari.anilist.AniListAuthActivity.Companion.redirectFrom
import dev.emil.hikari.core.data.anilist.AuthRedirect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class AniListRedirectTest {
    @Test
    fun validFragmentYieldsTokenWithStateAndExpiry() {
        val r = redirectFrom("hikari://anilist#access_token=abc.def%2Bg&token_type=Bearer&expires_in=31536000&state=n0nce")
        val t = assertIs<AuthRedirect.Token>(r)
        assertEquals("abc.def+g", t.accessToken)
        assertEquals(31_536_000L, t.expiresInSeconds)
        assertEquals("n0nce", t.state)
        assertFalse(t.toString().contains("abc"), "token never in toString/logs")
    }

    @Test
    fun errorRedirectIsReported() {
        val r = redirectFrom("hikari://anilist?error=access_denied&error_description=denied")
        assertEquals(AuthRedirect.Error("access_denied"), r)
    }

    @Test
    fun foreignHostsAndMissingTokenAreRejected() {
        assertEquals(AuthRedirect.Invalid, redirectFrom(null))
        assertEquals(AuthRedirect.Invalid, redirectFrom("hikari://anilist"))
        assertEquals(AuthRedirect.Invalid, redirectFrom("hikari://anilistevil#access_token=x&state=s"))
        assertEquals(AuthRedirect.Invalid, redirectFrom("https://evil.example/#access_token=x&state=s"))
        assertEquals(AuthRedirect.Invalid, redirectFrom("hikari://anilist#token_type=Bearer"))
    }

    @Test
    fun foreignNonceIsPassedOnSoTheServiceCanRejectIt() {
        // the parser does not judge the state; AniListService compares it with its stored nonce
        val t = assertIs<AuthRedirect.Token>(redirectFrom("hikari://anilist/#access_token=x&state=forged"))
        assertEquals("forged", t.state)
    }
}
