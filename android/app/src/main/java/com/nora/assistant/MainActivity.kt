package com.nora.assistant

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.nora.assistant.assistant.AssistantService
import com.nora.assistant.assistant.ChatLine
import com.nora.assistant.assistant.RunState
import com.nora.assistant.assistant.StatusBus
import com.nora.assistant.assistant.UiState
import com.nora.assistant.settings.Settings
import com.nora.assistant.settings.SettingsStore
import com.nora.assistant.ui.Mono
import com.nora.assistant.ui.NoraTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    private val notifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsStore.init(this)
        setContent {
            NoraTheme {
                val settings by SettingsStore.settings.collectAsState()
                val ui by StatusBus.ui.collectAsState()
                val lines by StatusBus.lines.collectAsState()
                val serviceRunning = remember { mutableStateOf(false) }
                lifecycleScope.launch {
                    repeatOnLifecycle(Lifecycle.State.STARTED) {
                        StatusBus.ui.collect { serviceRunning.value = it.runState != RunState.OFF }
                    }
                }
                Screen(
                    settings = settings,
                    ui = ui,
                    lines = lines,
                    serviceRunning = serviceRunning.value,
                    hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED,
                    notifAsked = getSharedPreferences("flags", MODE_PRIVATE)
                        .getBoolean("notif_asked", false),
                    onApiKey = { SettingsStore.setApiKey(it) },
                    onModel = { SettingsStore.setModel(it) },
                    onWakeWord = {
                        if (serviceRunning.value) return@Screen
                        SettingsStore.setWakeWord(it)
                    },
                    onMic = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                    onNotif = {
                        getSharedPreferences("flags", MODE_PRIVATE).edit()
                            .putBoolean("notif_asked", true).apply()
                        if (Build.VERSION.SDK_INT >= 33) {
                            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onAccessibility = {
                        startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onOverlay = {
                        startActivity(
                            Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                        )
                    },
                    onStart = {
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            StatusBus.clearLines()
                            ContextCompat.startForegroundService(
                                this, Intent(this, AssistantService::class.java)
                            )
                        }
                    },
                    onStop = {
                        startService(
                            Intent(this, AssistantService::class.java)
                                .setAction(AssistantService.ACTION_STOP)
                        )
                    },
                )
            }
        }
    }
}

private fun accessibilityEnabled(ctx: Context): Boolean {
    val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .any { it.resolveInfo.serviceInfo.packageName == ctx.packageName }
}

@Composable
fun Screen(
    settings: Settings,
    ui: UiState,
    lines: List<ChatLine>,
    serviceRunning: Boolean,
    hasMic: Boolean,
    notifAsked: Boolean,
    onApiKey: (String) -> Unit,
    onModel: (String) -> Unit,
    onWakeWord: (String) -> Unit,
    onMic: () -> Unit,
    onNotif: () -> Unit,
    onAccessibility: () -> Unit,
    onOverlay: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val hasKey = settings.apiKey.isNotBlank()
    val a11y = accessibilityEnabled(ctx)
    val overlayOk = android.provider.Settings.canDrawOverlays(ctx)
    val notifOk = notifAsked

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(28.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("NORA", style = MaterialTheme.typography.titleMedium, letterSpacing = 3.sp)
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier
                    .size(9.dp)
                    .background(
                        when (ui.runState) {
                            RunState.ACTIVE -> Color(0xFF3F7A3C)
                            RunState.WAKE -> Color(0xFFC29A3F)
                            RunState.OFF -> cs.outline
                        },
                        RoundedCornerShape(50)
                    )
            )
            Spacer(Modifier.weight(1f))
            Text(
                when (ui.runState) {
                    RunState.ACTIVE -> "ACTIVE"
                    RunState.WAKE -> "WAKE STANDBY"
                    RunState.OFF -> "OFF"
                },
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
                fontFamily = Mono,
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 14.dp), color = cs.outline)

        if (!hasKey) {
            ApiKeyPane(onApiKey)
            return@Column
        }

        if (!serviceRunning) {
            SetupPane(
                hasMic = hasMic,
                notifOk = notifOk,
                a11y = a11y,
                overlayOk = overlayOk,
                settings = settings,
                onMic = onMic,
                onNotif = onNotif,
                onAccessibility = onAccessibility,
                onOverlay = onOverlay,
                onModel = onModel,
                onWakeWord = onWakeWord,
                onStart = onStart,
            )
            if (ui.error.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "error: ${ui.error}",
                    color = cs.error,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = Mono,
                )
            }
        } else {
            Text(
                when (ui.runState) {
                    RunState.ACTIVE -> "Listening. Say \"stop listening\" to end the session, or press Stop below."
                    else -> "Standing by. Say the wake word to start a session."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "wake score %.2f".format(ui.score),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = Mono,
                color = cs.onSurfaceVariant,
            )
            if (ui.notice.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    ui.notice,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = Mono,
                    color = cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = cs.outline)
            Box(Modifier.weight(1f)) { Transcript(lines) }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onStop,
                colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.background),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Stop assistant") }
        }
    }
}

@Composable
private fun ApiKeyPane(onApiKey: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var key by remember { mutableStateOf("") }
    Spacer(Modifier.height(8.dp))
    Text(
        "Paste a Gemini API key to begin. It is stored encrypted on this device and sent only to Google's Live API.",
        style = MaterialTheme.typography.bodyMedium,
        color = cs.onSurfaceVariant,
    )
    Spacer(Modifier.height(16.dp))
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        label = { Text("Gemini API key") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(12.dp))
    Button(
        onClick = { onApiKey(key) },
        enabled = key.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Save key") }
    Spacer(Modifier.height(10.dp))
    Text(
        "Get one at aistudio.google.com/apikey",
        style = MaterialTheme.typography.labelMedium,
        fontFamily = Mono,
        color = cs.onSurfaceVariant,
    )
}

@Composable
private fun SetupPane(
    hasMic: Boolean,
    notifOk: Boolean,
    a11y: Boolean,
    overlayOk: Boolean,
    settings: Settings,
    onMic: () -> Unit,
    onNotif: () -> Unit,
    onAccessibility: () -> Unit,
    onOverlay: () -> Unit,
    onModel: (String) -> Unit,
    onWakeWord: (String) -> Unit,
    onStart: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onMic)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckMark(hasMic)
        Spacer(Modifier.width(12.dp))
        Column {
            Text("Microphone", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (hasMic) "Granted" else "Tap to grant — required for wake word and voice",
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(color = cs.outline)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onNotif)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckMark(notifOk)
        Spacer(Modifier.width(12.dp))
        Column {
            Text("Notifications", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (notifOk) "Done" else "Tap to allow the listening notification",
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(color = cs.outline)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onAccessibility)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckMark(a11y)
        Spacer(Modifier.width(12.dp))
        Column {
            Text("Control the phone", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (a11y) "Nora's accessibility service is on" else "Tap, then enable \"Nora Assistant\"",
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(color = cs.outline)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOverlay)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckMark(overlayOk)
        Spacer(Modifier.width(12.dp))
        Column {
            Text("Floating status pill", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (overlayOk) "Allowed" else "Optional — shows wake status over other apps",
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(color = cs.outline)

    Spacer(Modifier.height(14.dp))
    PickerRow("Model", settings.modelId, Settings.MODELS, onModel)
    PickerRow("Wake word", wakeWordLabel(settings.wakeWord), Settings.WAKE_WORDS.map { wakeWordLabel(it) }, { picked ->
        Settings.WAKE_WORDS.firstOrNull { wakeWordLabel(it) == picked }?.let(onWakeWord)
    })

    Spacer(Modifier.height(18.dp))
    val ready = hasMic && a11y
    Button(
        onClick = onStart,
        enabled = ready,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = cs.primary,
            disabledContainerColor = cs.surfaceVariant,
        ),
    ) {
        Text(if (ready) "Start listening" else "Grant microphone + control first")
    }
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun CheckMark(ok: Boolean) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(18.dp)
            .border(
                width = if (ok) 0.dp else 1.5.dp,
                color = if (ok) cs.primary else cs.outline,
                shape = RoundedCornerShape(50),
            )
            .background(if (ok) cs.primary else Color.Transparent, RoundedCornerShape(50))
    )
}

private fun wakeWordLabel(id: String) = when (id) {
    "hey_jarvis" -> "\u201CHey Jarvis\u201D"
    "alexa" -> "\u201CAlexa\u201D"
    else -> id
}

@Composable
private fun PickerRow(label: String, current: String, options: List<String>, onPick: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { open = true }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.weight(1f))
        Text(current, style = MaterialTheme.typography.labelMedium, fontFamily = Mono, color = cs.primary)
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        for (o in options) {
            DropdownMenuItem(text = { Text(o) }, onClick = { onPick(o); open = false })
        }
    }
    HorizontalDivider(color = cs.outline)
}

@Composable
private fun Transcript(lines: List<ChatLine>) {
    val cs = MaterialTheme.colorScheme
    if (lines.isEmpty()) {
        Text(
            "transcript empty",
            fontFamily = Mono,
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurfaceVariant,
        )
    } else {
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(lines) { line ->
                val color = when (line.role) {
                    "you" -> cs.onBackground
                    "nora" -> cs.primary
                    else -> cs.onSurfaceVariant
                }
                Text(
                    (if (line.role == "you") "you " else if (line.role == "nora") "nora " else "") + line.text,
                    color = color,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
