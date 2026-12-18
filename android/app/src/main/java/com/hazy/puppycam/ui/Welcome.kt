package com.hazy.puppycam.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.hazy.puppycam.App
import com.hazy.puppycam.camera.CameraService
import com.hazy.puppycam.push.Push
import kotlinx.coroutines.launch

@Composable
fun Welcome(done: () -> Unit) {
    val p = pal
    val ctx = LocalContext.current
    val a = App.it.account
    val scope = rememberCoroutineScope()
    val tablet = remember { ctx.resources.configuration.smallestScreenWidthDp >= 600 && ctx.packageManager.hasSystemFeature("android.hardware.sensor.hinge").not() }
    var role by remember { mutableStateOf(a.role.ifEmpty { if (tablet) "camera" else "viewer" }) }
    var name by remember { mutableStateOf(a.name.ifEmpty { if (tablet) "Tablet" else "" }) }
    var server by remember { mutableStateOf(a.server) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(CameraService.signedOutWhy.takeIf { a.role == "camera" }) }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        if (role == "camera") {
            if (CameraService.ready(ctx)) { CameraService.start(ctx); done() } else error = "Goose Cam needs the camera and microphone to work. Allow both and try again."
        } else { Push.wanted = true; scope.launch { runCatching { Push.register(ctx) } }; done() }
    }

    fun go() {
        error = null; busy = true
        scope.launch {
            runCatching { a.server = server; a.login(password, name.trim().ifEmpty { if (role == "camera") "Tablet" else "Phone" }, role) }
                .onSuccess {
                    password = ""; CameraService.signedOutWhy = null
                    perms.launch(if (role == "camera") arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS) else arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                }
                .onFailure { error = it.message ?: "Could not reach the server." }
            busy = false
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(focusedBorderColor = p.coral, unfocusedBorderColor = p.rule, focusedLabelColor = p.ink, unfocusedLabelColor = p.muted, cursorColor = p.coral, focusedContainerColor = p.surface, unfocusedContainerColor = p.surface)
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Spacer(Modifier.height(32.dp))
            GooseMark(64.dp)
            Text("Goose Cam", style = Type.title)
            Text("One tablet stays home as the camera. Phones look in, listen and talk.", style = Type.body, color = p.muted)
            Field("What is this device?") {
                Choice(listOf("camera" to "The camera at home", "viewer" to "A phone to watch"), role) { role = it; if (it == "camera" && name.isEmpty()) name = "Tablet" }
            }
            OutlinedTextField(name, { name = it.take(30) }, label = { Text("Name shown to the others") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go), keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { if (!busy) go() }))
            if (server.isEmpty() || a.server != com.hazy.puppycam.BuildConfig.SERVER || server != a.server)
                OutlinedTextField(server, { server = it.trim() }, label = { Text("Server address") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            error?.let { Text(it, style = Type.small, color = p.error, modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(p.surface).border(1.dp, p.rule, RoundedCornerShape(10.dp)).padding(12.dp).fillMaxWidth()) }
            BigButton(if (busy) "Signing in" else "Sign in", enabled = !busy && password.isNotEmpty() && server.startsWith("http")) { go() }
            Text(if (role == "camera") "Next, Android asks for the camera and microphone. The camera only turns on while someone watches or a clip is recorded." else "Next, Android asks to show notifications, so loud noises at home reach you.", style = Type.small, color = p.muted)
        }
    }
}
