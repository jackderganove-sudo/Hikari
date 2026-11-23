package dev.emil.hikari.ui.login

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.emil.hikari.R
import dev.emil.hikari.core.data.session.SignOutReason
import dev.emil.hikari.ui.components.hikariGlow
import dev.emil.hikari.ui.components.pressScale
import dev.emil.hikari.ui.components.staggeredEntrance
import dev.emil.hikari.ui.theme.LocalHikariMotion
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun LoginScreen(reason: SignOutReason?, vm: LoginViewModel = koinViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val motion = LocalHikariMotion.current
    val focus = LocalFocusManager.current

    var email by rememberSaveable { mutableStateOf("") }
    // Deliberately not saveable: the password must never land in the saved-instance bundle.
    val password = remember { TextFieldState() }
    var showPassword by remember { mutableStateOf(false) }

    val shake = remember { Animatable(0f) }
    LaunchedEffect(state.errorTick) {
        if (state.errorTick > 0 && !motion.isReduced) {
            shake.animateTo(0f, spring(dampingRatio = 0.25f, stiffness = 900f), initialVelocity = 2400f)
        }
    }

    fun submit() {
        focus.clearFocus()
        val text = password.text
        val chars = CharArray(text.length) { text[it] }
        vm.login(email, chars)
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            LogoMark(Modifier.staggeredEntrance(0))
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.login_title),
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.staggeredEntrance(1),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.login_subtitle),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.staggeredEntrance(2),
            )

            reason?.takeIf { it != SignOutReason.UserLogout }?.let {
                Spacer(Modifier.height(16.dp))
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(16.dp)) {
                    Text(
                        stringResource(if (it == SignOutReason.ClientChanged) R.string.login_client_changed else R.string.login_session_expired),
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            Spacer(Modifier.height(28.dp))
            Column(
                Modifier
                    .widthIn(max = 440.dp)
                    .fillMaxWidth()
                    .graphicsLayer { translationX = shake.value * 0.15f * density }
                    .staggeredEntrance(3),
            ) {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.login_email)) },
                    leadingIcon = { Icon(Icons.Rounded.Mail, null) },
                    singleLine = true,
                    enabled = !state.busy,
                    isError = state.error != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onNext = { focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.EmailAddress + ContentType.Username },
                )
                Spacer(Modifier.height(12.dp))
                OutlinedSecureTextField(
                    state = password,
                    label = { Text(stringResource(R.string.login_password)) },
                    leadingIcon = { Icon(Icons.Rounded.Lock, null) },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            AnimatedContent(showPassword, label = "eye") { shown ->
                                Icon(
                                    if (shown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    stringResource(if (shown) R.string.login_hide_password else R.string.login_show_password),
                                )
                            }
                        }
                    },
                    textObfuscationMode = if (showPassword) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                    enabled = !state.busy,
                    isError = state.error != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    onKeyboardAction = { submit() },
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
                )

                AnimatedVisibility(
                    visible = state.error != null,
                    enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
                    exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effects()),
                ) {
                    Text(
                        state.error?.let { stringResource(it) }.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 10.dp, start = 4.dp),
                    )
                }

                Spacer(Modifier.height(20.dp))
                val interaction = remember { MutableInteractionSource() }
                Button(
                    onClick = ::submit,
                    enabled = !state.busy,
                    interactionSource = interaction,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ButtonDefaults.MediumContainerHeight)
                        .pressScale(interaction)
                        .hikariGlow(RoundedCornerShape(50), active = !state.busy, pulse = true),
                ) {
                    AnimatedContent(
                        targetState = state.busy,
                        transitionSpec = { fadeIn(motion.effects()).togetherWith(fadeOut(motion.effects())) },
                        label = "submit",
                    ) { busy ->
                        if (busy) {
                            LoadingIndicator(Modifier.size(32.dp), color = MaterialTheme.colorScheme.onPrimary)
                        } else {
                            Text(stringResource(R.string.login_submit), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = vm::startDemo, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.login_demo))
                }
            }

            Spacer(Modifier.height(24.dp))
            Text(
                stringResource(R.string.login_privacy) + "\n" + stringResource(R.string.unofficial_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 440.dp),
            )
        }
    }

    // Clear the password field once the screen is left (successful sign-in).
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { password.clearText() } }
}

@Composable
private fun LogoMark(modifier: Modifier = Modifier) {
    val motion = LocalHikariMotion.current
    val rotation = if (motion.isFull) {
        rememberInfiniteTransition(label = "logo").animateFloat(-6f, 6f, infiniteRepeatable(tween(2600), RepeatMode.Reverse), label = "r").value
    } else 0f
    Box(
        modifier
            .size(104.dp)
            .hikariGlow(RoundedCornerShape(32.dp), radius = 28.dp, pulse = true)
            .graphicsLayer { rotationZ = rotation },
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize().clipRounded())
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.fillMaxSize())
    }
}

private fun Modifier.clipRounded() = this.then(Modifier.graphicsLayer { clip = true; shape = RoundedCornerShape(32.dp) })
