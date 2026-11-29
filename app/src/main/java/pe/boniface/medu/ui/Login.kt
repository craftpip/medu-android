package pe.boniface.medu.ui

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.drawBehind
import pe.boniface.medu.ui.design.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.R
import pe.boniface.medu.api.JellyfinAuth

@Composable
fun LoginScreen(app: AppContainer, initialError: String? = null) {
    var server by remember { mutableStateOf(app.store.lastServer.removePrefix("https://")) }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(initialError) }
    var shown by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val fm = LocalFocusManager.current
    LaunchedEffect(Unit) { shown = true }
    val rise by animateFloatAsState(if (shown) 0f else 24f, tween(450), label = "rise")
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(380), label = "fade")

    fun submit() {
        if (busy) return
        fm.clearFocus()
        busy = true
        error = null
        scope.launch {
            try {
                app.signedIn(JellyfinAuth.signIn(server, user, pass, app.store.deviceId, app.deviceName()))
            } catch (e: Exception) {
                error = e.message ?: "Sign-in failed"
            }
            busy = false
        }
    }

    Box(Modifier.fillMaxSize().background(C.p.bg)) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = Gutter),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(
                Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .graphicsLayer { translationY = rise * density; this.alpha = alpha },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painterResource(R.drawable.logo_mark), "MĒDU",
                    Modifier.size(72.dp),
                    colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(C.p.text),
                )
                Spacer(Modifier.height(16.dp))
                Text("Welcome to MĒDU", color = C.p.text, style = Typo.headlineSmall)
                Text("Sign in to your Jellyfin server", color = C.p.textDim, style = Typo.bodyMedium)
                Spacer(Modifier.height(22.dp))
                Field("Server", server, { server = it }, "music.example.com", KeyboardType.Uri) { fm.moveFocus(FocusDirection.Down) }
                Field("Username", user, { user = it }, "Your username", KeyboardType.Text) { fm.moveFocus(FocusDirection.Down) }
                Field("Password", pass, { pass = it }, "Password", KeyboardType.Password, password = true, last = true) { submit() }
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(14.dp))
                        .background(if (busy) C.p.accent.copy(alpha = 0.6f) else C.p.accent).clickable(onClick = ::submit),
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) Dots(C.p.onAccent) else Text("Sign In", color = C.p.onAccent, style = Typo.labelLarge)
                }
                Spacer(Modifier.height(14.dp))
                // One two-line slot under the button: the note, or the error in its place. The card
                // keeps its height, so the fields never move when sign-in fails (UI-SPEC V17).
                val err = error
                Text(
                    err ?: "Your password is sent only to your own server.",
                    color = if (err != null) C.p.danger else C.p.textFaint, style = Typo.labelMedium, textAlign = TextAlign.Center,
                    minLines = 2, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().testTag("login-note"),
                )
            }
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    type: KeyboardType,
    password: Boolean = false,
    last: Boolean = false,
    onNext: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val border by animateColorAsState(if (focused) C.p.accent else Color.Transparent, tween(150), label = "border")
    val bg by animateColorAsState(if (focused) C.p.bg else C.p.raised, tween(150), label = "bg")
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("login-field-$label")) {
        Text(label, color = if (focused) C.p.accentInk else C.p.textDim, style = Typo.labelMedium, modifier = Modifier.padding(bottom = Space.s, start = Space.xxs))
        Box(
            Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(14.dp)).background(bg)
                .border(1.5.dp, border, RoundedCornerShape(14.dp)).padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) Text(hint, color = C.p.textFaint, style = Typo.bodyLarge)
            BasicTextField(
                value, onChange, singleLine = true, interactionSource = source,
                textStyle = Typo.bodyLarge.copy(color = C.p.text),
                cursorBrush = SolidColor(C.p.accent),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = if (last) ImeAction.Go else ImeAction.Next, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onNext = { onNext() }, onGo = { onNext() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Three dots pulsing in turn while waiting for the server. */
@Composable
fun Dots(color: Color) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(180)
            step = (step + 1) % 3
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        repeat(3) { i ->
            val a by animateFloatAsState(if (i == step) 1f else 0.35f, tween(160), label = "dot")
            Box(Modifier.size(8.dp).alpha(a).clip(CircleShape).background(color))
        }
    }
}
