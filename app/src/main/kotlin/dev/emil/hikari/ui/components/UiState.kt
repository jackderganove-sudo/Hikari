package dev.emil.hikari.ui.components

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Storm
import androidx.compose.ui.graphics.vector.ImageVector
import dev.emil.hikari.R
import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.data.repository.Snapshot
import dev.emil.hikari.core.model.FailureKind

/** Screen state derived from a repository [Snapshot]. */
sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>

    /** [staleError] is set when cached data is shown because the refresh failed. */
    data class Content<T>(val value: T, val refreshing: Boolean = false, val staleError: ErrorInfo? = null) : UiState<T>
    data object Empty : UiState<Nothing>
    data class Error(val info: ErrorInfo) : UiState<Nothing>
}

fun <T> Snapshot<T>.toUiState(isEmpty: (T) -> Boolean = { false }): UiState<T> {
    val v = value
    return when {
        v != null && isEmpty(v) && !refreshing && error == null -> UiState.Empty
        v != null -> UiState.Content(v, refreshing, error?.let { ErrorInfo.from(it) })
        error != null -> UiState.Error(ErrorInfo.from(error!!))
        else -> UiState.Loading
    }
}

enum class ErrorKind { Offline, Timeout, SignedOut, NotFound, Forbidden, RateLimited, Server, Unknown }

data class ErrorInfo(
    val kind: ErrorKind,
    @param:StringRes val title: Int,
    @param:StringRes val body: Int,
    val icon: ImageVector,
) {
    val isOffline: Boolean get() = kind == ErrorKind.Offline || kind == ErrorKind.Timeout

    companion object {
        fun from(kind: FailureKind): ErrorInfo = when (kind) {
            FailureKind.Offline -> from(ApiException.Offline())
            FailureKind.Forbidden -> from(ApiException.Forbidden(null))
            FailureKind.Server -> from(ApiException.Server(500))
            FailureKind.Other -> from(ApiException.Decoding())
        }

        fun from(t: Throwable): ErrorInfo = when (t) {
            is ApiException.Offline -> ErrorInfo(ErrorKind.Offline, R.string.state_offline_title, R.string.state_offline_body, Icons.Rounded.CloudOff)
            is ApiException.Timeout -> ErrorInfo(ErrorKind.Timeout, R.string.state_offline_title, R.string.state_timeout_body, Icons.Rounded.HourglassEmpty)
            is ApiException.SessionExpired, is ApiException.Unauthorized ->
                ErrorInfo(ErrorKind.SignedOut, R.string.state_unauthorized_title, R.string.state_unauthorized_body, Icons.Rounded.Lock)
            is ApiException.NotFound -> ErrorInfo(ErrorKind.NotFound, R.string.state_notfound_title, R.string.state_notfound_body, Icons.Rounded.SearchOff)
            is ApiException.ProfilePinRequired ->
                ErrorInfo(ErrorKind.Forbidden, R.string.state_pin_title, R.string.state_pin_body, Icons.Rounded.Lock)
            is ApiException.Forbidden -> ErrorInfo(ErrorKind.Forbidden, R.string.state_unknown_title, R.string.state_forbidden_body, Icons.Rounded.Lock)
            is ApiException.RateLimited -> ErrorInfo(ErrorKind.RateLimited, R.string.state_server_title, R.string.state_ratelimit_body, Icons.Rounded.HourglassEmpty)
            is ApiException.Server -> ErrorInfo(ErrorKind.Server, R.string.state_server_title, R.string.state_server_body, Icons.Rounded.Storm)
            else -> ErrorInfo(ErrorKind.Unknown, R.string.state_unknown_title, R.string.state_unknown_body, Icons.Rounded.ErrorOutline)
        }
    }
}
