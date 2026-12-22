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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.surfy.actionrecorder.AppContainer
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
fun OnboardingScreen(container: AppContainer, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resumeTick by rememberResumeTick()
    val hasMic by rememberPermissionGranted(Manifest.permission.RECORD_AUDIO)
    val hasNotif by rememberPermissionGranted(Manifest.permission.POST_NOTIFICATIONS)
    val batteryExempt = remember(resumeTick) { isIgnoringBatteryOptimizations(context) }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Úvodní nastavení") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Vítej v Action Recorder", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Pár kroků, aby nahrávání přežilo i 90minutovou přednášku s vypnutou obrazovkou.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            StepCard(
                number = 1,
                title = "Mikrofon",
                done = hasMic,
                description = "Bez mikrofonu nejde nahrávat. Oprávnění se aplikace zeptá jen jednou.",
                buttonText = if (hasMic) "Povoleno" else "Povolit mikrofon",
                buttonEnabled = !hasMic,
                onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            )

            StepCard(
                number = 2,
                title = "Oznámení",
                done = hasNotif || !needsNotificationPermission(),
                description = "Aby byl průběh nahrávání vidět v oznamovací liště (Android 13+).",
                buttonText = if (hasNotif || !needsNotificationPermission()) "Povoleno" else "Povolit oznámení",
                buttonEnabled = !hasNotif && needsNotificationPermission(),
                onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            )

            StepCard(
                number = 3,
                title = "Běh na pozadí (baterie)",
                done = batteryExempt,
                description = "Vypni optimalizaci baterie, aby systém nahrávání neukončil při vypnuté obrazovce.",
                buttonText = if (batteryExempt) "Výjimka aktivní" else "Povolit výjimku",
                buttonEnabled = !batteryExempt,
                onClick = { requestIgnoreBatteryOptimization(context) }
            )

            StepCard(
                number = 4,
                title = "Samsung „Never sleeping apps“",
                done = false,
                showDoneIcon = false,
                description = "One UI umí aplikace uspávat. Nastavení → Baterie → Omezení využití baterie na pozadí → Aplikace, které nikdy nespí → přidej Action Recorder. Vypni také „Uspávat nepoužívané aplikace“. V přehledu posledních aplikací můžeš Action Recorder zamknout.",
                buttonText = "Otevřít nastavení baterie",
                buttonEnabled = true,
                onClick = { openBatterySettings(context) }
            )

            InfoCard(title = "Server a device token") {
                Text(
                    "Adresu serveru (Tailscale URL) a device token zadáš v Nastavení. Bez nich se nahrávky ukládají lokálně a odešlou se, až je nastavíš.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Button(
                onClick = {
                    scope.launch {
                        container.settings.setOnboardingDone(true)
                        onDone()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
            ) {
                Text("Pokračovat do aplikace", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun StepCard(
    number: Int,
    title: String,
    done: Boolean,
    description: String,
    buttonText: String,
    buttonEnabled: Boolean,
    onClick: () -> Unit,
    showDoneIcon: Boolean = true
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showDoneIcon && done) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shape = CircleShape,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) { Text("✓", fontWeight = FontWeight.Bold) }
                    }
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        shape = CircleShape,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) { Text("$number", fontWeight = FontWeight.Bold) }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(6.dp))
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = onClick, enabled = buttonEnabled) { Text(buttonText) }
        }
    }
}
