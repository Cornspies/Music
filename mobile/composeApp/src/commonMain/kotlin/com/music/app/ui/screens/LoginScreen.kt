package com.music.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import com.music.app.DeepLinks
import com.music.app.LocalAppModel
import com.music.app.api.defaultBaseUrl
import com.music.app.api.friendlyError
import com.music.app.api.privacyPolicyUrl
import com.music.app.state.InsecureServerException
import com.music.app.state.insecureServerWarning
import com.music.app.ui.theme.Emerald
import kotlinx.coroutines.launch

@Composable
fun LoginScreen() {
    val model = LocalAppModel.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    val linkedInvite = remember { DeepLinks.consumeInvite() }
    var registerMode by remember { mutableStateOf(linkedInvite != null) }
    val savedServer = remember { model.api.baseUrl }
    val linkServer = DeepLinks.linkServer
    val otherServer = linkServer?.takeIf { savedServer.isNotBlank() && !DeepLinks.sameServer(it, savedServer) }
    var serverUrl by remember { mutableStateOf(if (otherServer == null) linkServer ?: savedServer else savedServer) }
    LaunchedEffect(linkServer) {
        if (linkServer != null && otherServer == null) serverUrl = linkServer
    }
    var username by remember { mutableStateOf("") }
    val passwordState = rememberTextFieldState()
    var inviteCode by remember { mutableStateOf(linkedInvite ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var forgotHint by remember { mutableStateOf(false) }
    val insecureWarning = insecureServerWarning(serverUrl)
    var acceptInsecure by remember(serverUrl) { mutableStateOf(false) }

    LaunchedEffect(serverUrl) {
        if (serverUrl.isNotBlank()) model.loadAuthConfig(serverUrl)
    }
    val authConfig = model.authConfig

    fun submit() {
        if (busy) return
        if (serverUrl.isBlank()) {
            error = "Enter the address of your Music server."
            return
        }
        scope.launch {
            busy = true
            error = null
            val password = passwordState.text.toString()
            try {
                if (registerMode) {
                    if (authConfig.inviteRequired && inviteCode.isBlank()) {
                        error = "An invite code is required to sign up on this server."
                        busy = false
                        return@launch
                    }
                    if (password.length < authConfig.minPasswordLength) {
                        error = "Password must be at least ${authConfig.minPasswordLength} characters."
                        busy = false
                        return@launch
                    }
                    model.register(serverUrl, username, password, inviteCode, acceptInsecure)
                }
                else model.login(serverUrl, username, password, acceptInsecure)
            } catch (e: InsecureServerException) {
                error = e.message
            } catch (e: Exception) {
                error = friendlyError(e)
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(48.dp))
        Text(
            "Music",
            style = MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.Bold,
            color = Emerald,
        )
        Spacer(Modifier.height(40.dp))

        OutlinedTextField(
            value = serverUrl,
            onValueChange = { serverUrl = it },
            label = { Text("Server URL") },
            placeholder = { Text(defaultBaseUrl.ifEmpty { "https://music.example.com" }) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (otherServer != null && !DeepLinks.sameServer(otherServer, serverUrl)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "The link you opened is for ${otherServer.substringAfter("://").substringBefore('/')}, a different server.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { serverUrl = otherServer }) {
                    Text("Use it", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("Username") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedSecureTextField(
            state = passwordState,
            label = { Text("Password") },
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        if (!registerMode) {
            if (forgotHint) {
                Text(
                    "Ask an admin of this server for a password reset link.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
            } else {
                TextButton(
                    onClick = { forgotHint = true },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(
                        "Forgot password?",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (registerMode) {
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = inviteCode,
                onValueChange = { inviteCode = it },
                label = { Text(if (authConfig.inviteRequired || !authConfig.registrationOpen) "Invite code" else "Invite code (optional)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (insecureWarning != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                insecureWarning,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = acceptInsecure, onCheckedChange = { acceptInsecure = it })
                Text("Connect anyway", style = MaterialTheme.typography.bodyMedium)
            }
        }

        error?.let { message ->
            Spacer(Modifier.height(12.dp))
            Text(
                message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        Spacer(Modifier.height(28.dp))
        Button(
            onClick = { submit() },
            enabled = !busy && username.isNotBlank() && passwordState.text.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Text(if (registerMode) "Create account" else "Sign in")
            }
        }
        TextButton(
            onClick = {
                registerMode = !registerMode
                error = null
            },
        ) {
            Text(if (registerMode) "Sign in" else "Create an account")
        }
        Spacer(Modifier.height(16.dp))
        privacyPolicyUrl(serverUrl)?.let { privacyUrl ->
            TextButton(onClick = { uriHandler.openUri(privacyUrl) }) {
                Text(
                    "Privacy policy",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
