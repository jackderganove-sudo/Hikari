package dev.emil.hikari.anilist

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import dev.emil.hikari.MainActivity
import dev.emil.hikari.core.data.anilist.AuthRedirect
import dev.emil.hikari.core.data.anilist.parseAuthRedirect
import org.koin.android.ext.android.inject

/**
 * Receives `hikari://anilist#access_token=…&expires_in=…&state=…` from the browser.
 * Accepts nothing by itself: the service only stores the token if `state` matches the
 * single-use nonce of a login started in Hikari within the last 10 minutes.
 * Nothing of the URL is logged.
 */
class AniListAuthActivity : Activity() {
    private val coordinator: AniListCoordinator by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        coordinator.deliverRedirect(redirectFrom(intent?.dataString))
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    companion object {
        /** Pure parser for the redirect URI (unit-tested); only `hikari://anilist` is accepted. */
        fun redirectFrom(uri: String?): AuthRedirect {
            if (uri == null) return AuthRedirect.Invalid
            val lower = uri.lowercase()
            if (!lower.startsWith("hikari://anilist")) return AuthRedirect.Invalid
            val rest = uri.substring("hikari://anilist".length)
            if (rest.isNotEmpty() && rest[0] !in "/#?") return AuthRedirect.Invalid // e.g. hikari://anilistevil
            val fragment = rest.substringAfter('#', "")
            val query = rest.substringAfter('?', "").substringBefore('#')
            return parseAuthRedirect(fragment.ifEmpty { query })
        }
    }
}
