package com.camoufox.browser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.camoufox.browser.UiDialogRequest

/**
 * Renders engine-routed page prompts (alert/confirm/prompt/auth) as native
 * Material dialogs. Each dialog completes exactly once through
 * [onResult], which resumes the GeckoResult the page is waiting on.
 */
@Composable
fun EngineDialog(request: UiDialogRequest, onResult: (Any?) -> Unit) {
    when (request.kind) {
        UiDialogRequest.Kind.ALERT -> AlertDialog(
            onDismissRequest = { onResult(false) },
            title = { Text(request.title) },
            text = { Text(request.message) },
            confirmButton = {
                TextButton(onClick = { onResult(true) }) { Text("OK") }
            },
        )

        UiDialogRequest.Kind.CONFIRM -> AlertDialog(
            onDismissRequest = { onResult(false) },
            title = { Text(request.title) },
            text = { Text(request.message) },
            confirmButton = {
                TextButton(onClick = { onResult(true) }) { Text("Continue") }
            },
            dismissButton = {
                TextButton(onClick = { onResult(false) }) { Text("Cancel") }
            },
        )

        UiDialogRequest.Kind.BUTTON -> AlertDialog(
            onDismissRequest = { onResult(false) },
            title = { Text(request.title) },
            text = { Text(request.message) },
            confirmButton = {
                TextButton(onClick = { onResult(true) }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { onResult(false) }) { Text("Cancel") }
            },
        )

        UiDialogRequest.Kind.TEXT -> {
            var value by remember(request) { mutableStateOf(request.defaultValue) }
            AlertDialog(
                onDismissRequest = { onResult(null) },
                title = { Text(request.title) },
                text = {
                    Column {
                        Text(request.message)
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = value,
                            onValueChange = { value = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onResult(value) }) { Text("OK") }
                },
                dismissButton = {
                    TextButton(onClick = { onResult(null) }) { Text("Cancel") }
                },
            )
        }

        UiDialogRequest.Kind.AUTH -> {
            var user by remember(request) { mutableStateOf("") }
            var pass by remember(request) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { onResult(null) },
                title = { Text(request.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(request.message)
                        OutlinedTextField(
                            value = user,
                            onValueChange = { user = it },
                            label = { Text("Username") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = pass,
                            onValueChange = { pass = it },
                            label = { Text("Password") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onResult(user to pass) }) { Text("Sign in") }
                },
                dismissButton = {
                    TextButton(onClick = { onResult(null) }) { Text("Cancel") }
                },
            )
        }
    }
}

@Composable
private fun RowScopeSpacer() {
    Spacer(Modifier.padding(4.dp))
}
