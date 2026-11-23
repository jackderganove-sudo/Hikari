package dev.emil.hikari.ui.login

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.emil.hikari.R
import dev.emil.hikari.core.api.ApiException
import dev.emil.hikari.core.data.session.SessionManager
import dev.emil.hikari.ui.components.ErrorInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LoginUiState(
    val busy: Boolean = false,
    @param:StringRes val error: Int? = null,
    /** Increments on each failure so the form can shake again. */
    val errorTick: Int = 0,
)

class LoginViewModel(private val session: SessionManager) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    /** [password] is wiped here after use; the caller clears its text field. */
    fun login(email: String, password: CharArray) {
        if (_state.value.busy) return
        if (email.isBlank() || password.isEmpty()) {
            fail(R.string.login_fields_required)
            password.fill('\u0000')
            return
        }
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                session.login(email, password)
                _state.update { it.copy(busy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException.InvalidCredentials) {
                fail(R.string.login_error_credentials)
            } catch (e: ApiException.ClientRejected) {
                fail(R.string.login_error_client)
            } catch (e: ApiException.CredentialsUnavailable) {
                fail(R.string.login_error_credentials_unavailable)
            } catch (e: Exception) {
                fail(ErrorInfo.from(e).body)
            } finally {
                password.fill('\u0000')
            }
        }
    }

    fun startDemo() {
        viewModelScope.launch { session.startDemo() }
    }

    private fun fail(@StringRes message: Int) =
        _state.update { it.copy(busy = false, error = message, errorTick = it.errorTick + 1) }
}
