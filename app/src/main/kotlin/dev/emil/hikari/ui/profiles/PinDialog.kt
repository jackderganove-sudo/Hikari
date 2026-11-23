package dev.emil.hikari.ui.profiles

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.then
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.emil.hikari.R
import dev.emil.hikari.core.model.Profile
import dev.emil.hikari.ui.theme.LocalHikariMotion

/** Digits only, at most 8 (Crunchyroll profile PINs are 4 digits). */
private val PinInput = InputTransformation.maxLength(8).then {
    if (!asCharSequence().all(Char::isDigit)) revertAllChanges()
}

/**
 * Asks for a profile PIN. The PIN lives only in a non-saveable [TextFieldState]; it is handed
 * over as a CharArray on submit and cleared when the dialog closes. One submit = one attempt.
 */
@Composable
fun PinDialog(
    profile: Profile,
    busy: Boolean,
    errorText: String?,
    errorTick: Int,
    onSubmit: (CharArray) -> Unit,
    onDismiss: () -> Unit,
) {
    val motion = LocalHikariMotion.current
    val pin = remember { TextFieldState() } // deliberately not rememberSaveable
    val focus = remember { FocusRequester() }
    val shake = remember { Animatable(0f) }

    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(errorTick) {
        if (errorTick > 0) {
            pin.clearText()
            if (!motion.isReduced) shake.animateTo(0f, spring(dampingRatio = 0.25f, stiffness = 900f), initialVelocity = 2400f)
        }
    }
    DisposableEffect(Unit) { onDispose { pin.clearText() } }

    fun submit() {
        val text = pin.text
        if (text.length < 4 || busy) return
        onSubmit(CharArray(text.length) { text[it] })
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { Icon(Icons.Rounded.Lock, null) },
        title = {
            Text(
                if (profile.name.isNotBlank()) stringResource(R.string.pin_title_named, profile.name) else stringResource(R.string.pin_title),
                textAlign = TextAlign.Center,
            )
        },
        text = {
            Column(Modifier.graphicsLayer { translationX = shake.value * 0.15f * density }) {
                Text(stringResource(R.string.pin_body), style = MaterialTheme.typography.bodyMedium)
                OutlinedSecureTextField(
                    state = pin,
                    label = { Text(stringResource(R.string.pin_label)) },
                    inputTransformation = PinInput,
                    enabled = !busy,
                    isError = errorText != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    onKeyboardAction = { submit() },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp).focusRequester(focus),
                )
                AnimatedVisibility(errorText != null, enter = expandVertically() + fadeIn()) {
                    Text(
                        errorText.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = ::submit, enabled = !busy) {
                if (busy) LoadingIndicator(Modifier.size(24.dp)) else Text(stringResource(R.string.pin_submit))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) }
        },
    )
}
