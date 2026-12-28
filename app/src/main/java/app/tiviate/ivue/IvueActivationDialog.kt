package app.tiviate.ivue

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.launch

@Composable
fun IvueActivationDialog(onClose: () -> Unit) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var registered by remember { mutableStateOf(graph.ivue.registered()) }
    var note by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }

    fun perform(remove: Boolean = false) {
        if (busy) return
        busy = true
        note = "Please wait…"
        // The app scope persists registration even if the activity closes during redemption.
        graph.appScope.launch {
            val result = when {
                remove -> graph.ivue.disconnect()
                registered -> graph.ivue.refresh()
                else -> graph.ivue.redeem(code)
            }
            busy = false
            registered = graph.ivue.registered()
            code = ""
            note = result.message
            if (result.removedActive) {
                onClose()
                nav.replaceAll(if (graph.db.playlists().all().isEmpty()) Screen.Welcome else Screen.Player)
            } else if (result.playlistId != null) {
                onClose()
                nav.push(Screen.Syncing(result.playlistId, isEdit = true))
            }
        }
    }

    Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = false)) {
        Column(Modifier.widthIn(max = 480.dp).background(Tokens.Surface, Tokens.Shape).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Code Management", style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize))
            Text(if (registered) "This device is registered with iVUE." else "Enter the six-digit code provided by your administrator.",
                style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            if (!registered) TvTextField("Management code", code, { if (!busy) code = it.filter { c -> c in '0'..'9' }.take(6) },
                modifier = Modifier.fillMaxWidth().focusRequester(first), tag = "ivue_code", keyboardType = KeyboardType.Number)
            if (note.isNotEmpty()) Text(note, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            if (!busy) {
                ActionButton(if (registered) "Refresh registration" else "Register", { perform() },
                    modifier = if (registered) Modifier.focusRequester(first) else Modifier, primary = true, tag = "ivue_register")
                if (registered) ActionButton("Disconnect device", { perform(true) }, danger = true)
                ActionButton("Close", onClose)
            }
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    }
}
