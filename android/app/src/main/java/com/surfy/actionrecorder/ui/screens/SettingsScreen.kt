package com.surfy.actionrecorder.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.surfy.actionrecorder.ui.components.InfoCard
import com.surfy.actionrecorder.ui.components.isIgnoringBatteryOptimizations
import com.surfy.actionrecorder.ui.components.needsNotificationPermission
import com.surfy.actionrecorder.ui.components.openBatterySettings
import com.surfy.actionrecorder.ui.components.rememberPermissionGranted
import com.surfy.actionrecorder.ui.components.rememberResumeTick
import com.surfy.actionrecorder.ui.components.requestIgnoreBatteryOptimization
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onOpenOnboarding: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val subjectsCount by viewModel.subjectsCount.collectAsStateWithLifecycle()
    val pendingCount by viewModel.pendingCount.collectAsStateWithLifecycle()
    val resumeTick by rememberResumeTick()
    val batteryExempt = remember(resumeTick) { isIgnoringBatteryOptimizations(context) }
    val hasMic by rememberPermissionGranted(Manifest.permission.RECORD_AUDIO)
    val hasNotif by rememberPermissionGranted(Manifest.permission.POST_NOTIFICATIONS)
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(viewModel.message) {
        viewModel.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Box(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Nastavení", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)

            InfoCard(title = "Server a device token") {
                OutlinedTextField(
                    value = viewModel.serverUrlInput,
                    onValueChange = viewModel::onServerUrlChange,
                    label = { Text("Adresa serveru") },
                    placeholder = { Text("https://notes.example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = viewModel.tokenInput,
                    onValueChange = viewModel::onTokenChange,
                    label = { Text("Device token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Adresa: tvá HTTPS proxy URL nebo LAN adresa http://192.168.x.x:8000. Token je uložen šifrovaně (Android Keystore) a nikdy se nezapisuje do logů.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::save) { Text("Uložit") }
                    OutlinedButton(
                        onClick = viewModel::testHealth,
                        enabled = viewModel.health !is HealthUi.Testing
                    ) {
                        Text(if (viewModel.health is HealthUi.Testing) "Testuji…" else "Otestovat připojení")
                    }
                }
                val h = viewModel.health
                if (h is HealthUi.Result) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        (if (h.ok) "✓ " else "✗ ") + h.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (h.ok) Color(0xFF1B8A55) else MaterialTheme.colorScheme.error
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Otestování nic neukládá – po úspěšném testu klepni na Uložit.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            InfoCard(title = "Nahrávání") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Odesílat jen přes Wi-Fi", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Na mobilních datech budou segmenty čekat ve frontě.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = settings.wifiOnly, onCheckedChange = viewModel::setWifiOnly)
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                Text("Délka segmentu", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Aktuálně ${settings.segmentMinutes} min (výchozí 5). Kratší segment = menší ztráta při pádu, více souborů. Projeví se u dalšího nahrávání.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 5, 10).forEach { minutes ->
                        FilterChip(
                            selected = settings.segmentMinutes == minutes,
                            onClick = { viewModel.setSegmentMinutes(minutes) },
                            label = { Text("$minutes min") }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                Text(
                    "Souhlas s nahráváním: ${if (settings.consentAcknowledged) "potvrzen" else "nepotvrzen"}",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            InfoCard(title = "Baterie a spolehlivost") {
                StatusRow(label = "Mikrofon", ok = hasMic) {
                    if (!hasMic) {
                        OutlinedButton(onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Povolit") }
                    }
                }
                StatusRow(label = "Oznámení", ok = hasNotif || !needsNotificationPermission()) {
                    if (!hasNotif && needsNotificationPermission()) {
                        OutlinedButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Povolit") }
                    }
                }
                StatusRow(label = "Výjimka z optimalizace baterie", ok = batteryExempt) {
                    if (!batteryExempt) {
                        OutlinedButton(onClick = { requestIgnoreBatteryOptimization(context) }) { Text("Povolit") }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { openBatterySettings(context) }) { Text("Nastavení baterie") }
                    OutlinedButton(onClick = { requestIgnoreBatteryOptimization(context) }) { Text("Požádat o výjimku") }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Samsung / One UI: Nastavení → Baterie → Omezení využití baterie na pozadí → Aplikace, které nikdy nespí → přidej Action Recorder. Vypni také „Uspávat nepoužívané aplikace“ a v přehledu posledních aplikací můžeš Action Recorder zamknout.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            InfoCard(title = "Předměty a synchronizace") {
                Text("Předměty v zařízení: $subjectsCount", style = MaterialTheme.typography.bodyMedium)
                Text("Neodeslané segmenty: $pendingCount", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::refreshSubjects) { Text("Aktualizovat předměty") }
                    OutlinedButton(onClick = viewModel::syncNow) { Text("Odeslat vše") }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    viewModel.resetOnboarding()
                    onOpenOnboarding()
                }) { Text("Znovu otevřít úvodního průvodce") }
            }

            Text(
                "Action Recorder 1.0.2 • osobní nahrávač přednášek pro homelab",
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp)
        )
    }
}

@Composable
private fun StatusRow(label: String, ok: Boolean, action: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (ok) "✓" else "✗",
            modifier = Modifier.width(22.dp),
            color = if (ok) Color(0xFF1B8A55) else MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.Bold
        )
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        action()
    }
}
