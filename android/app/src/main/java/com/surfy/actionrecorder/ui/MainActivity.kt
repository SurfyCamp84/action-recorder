package com.surfy.actionrecorder.ui

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.surfy.actionrecorder.ActionRecorderApp
import com.surfy.actionrecorder.AppContainer
import com.surfy.actionrecorder.R
import com.surfy.actionrecorder.ui.screens.HodinyLectureScreen
import com.surfy.actionrecorder.ui.screens.HodinyLectureViewModel
import com.surfy.actionrecorder.ui.screens.LectureDetailScreen
import com.surfy.actionrecorder.ui.screens.LectureDetailViewModel
import com.surfy.actionrecorder.ui.screens.LibraryScreen
import com.surfy.actionrecorder.ui.screens.LibraryViewModel
import com.surfy.actionrecorder.ui.screens.NotesScreen
import com.surfy.actionrecorder.ui.screens.NotesViewModel
import com.surfy.actionrecorder.ui.screens.OnboardingScreen
import com.surfy.actionrecorder.ui.screens.RecordScreen
import com.surfy.actionrecorder.ui.screens.RecordViewModel
import com.surfy.actionrecorder.ui.screens.SettingsScreen
import com.surfy.actionrecorder.ui.screens.SettingsViewModel
import com.surfy.actionrecorder.ui.theme.ActionRecorderTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as ActionRecorderApp).container
        setContent {
            ActionRecorderTheme {
                ActionRecorderRoot(container)
            }
        }
    }
}

@Composable
fun ActionRecorderRoot(container: AppContainer) {
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
    val factory = remember(container) { AppViewModelFactory(container) }
    val current = settings

    if (current == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    // Fixed after the first settings emission so toggling onboardingDone never rebuilds the graph.
    val startDestination = remember { if (current.onboardingDone) "main" else "onboarding" }
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = startDestination) {
        composable("onboarding") {
            OnboardingScreen(
                container = container,
                onDone = {
                    if (!navController.popBackStack()) {
                        navController.navigate("main") {
                            popUpTo("onboarding") { inclusive = true }
                        }
                    }
                }
            )
        }
        composable("main") {
            MainScaffold(
                factory = factory,
                onOpenLecture = { id -> navController.navigate("lecture/${Uri.encode(id)}") },
                onOpenHodinyLecture = { id -> navController.navigate("hodiny/${Uri.encode(id)}") },
                onOpenOnboarding = { navController.navigate("onboarding") }
            )
        }
        composable(
            route = "lecture/{localId}",
            arguments = listOf(navArgument("localId") { type = NavType.StringType })
        ) { entry ->
            val localId = entry.arguments?.getString("localId").orEmpty()
            val vm: LectureDetailViewModel = viewModel(factory = factory)
            LectureDetailScreen(
                viewModel = vm,
                localId = localId,
                onBack = { navController.popBackStack() }
            )
        }
        composable(
            route = "hodiny/{localId}",
            arguments = listOf(navArgument("localId") { type = NavType.StringType })
        ) { entry ->
            val localId = entry.arguments?.getString("localId").orEmpty()
            val vm: HodinyLectureViewModel = viewModel(factory = factory)
            HodinyLectureScreen(
                viewModel = vm,
                localId = localId,
                onBack = { navController.popBackStack() },
                onOpenLecture = { id -> navController.navigate("hodiny/${Uri.encode(id)}") }
            )
        }
    }
}

@Composable
private fun MainScaffold(
    factory: AppViewModelFactory,
    onOpenLecture: (String) -> Unit,
    onOpenHodinyLecture: (String) -> Unit,
    onOpenOnboarding: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val recordVm: RecordViewModel = viewModel(factory = factory)
    val libraryVm: LibraryViewModel = viewModel(factory = factory)
    val notesVm: NotesViewModel = viewModel(factory = factory)
    val settingsVm: SettingsViewModel = viewModel(factory = factory)

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_mic),
                            contentDescription = null
                        )
                    },
                    label = { Text("Nahrávat") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.List, contentDescription = null) },
                    label = { Text("Knihovna") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Edit, contentDescription = null) },
                    label = { Text("Výpisky") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Nastavení") }
                )
            }
        }
    ) { padding ->
        Box(
            Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            when (selectedTab) {
                0 -> RecordScreen(viewModel = recordVm)
                1 -> LibraryScreen(viewModel = libraryVm, onOpenLecture = onOpenLecture)
                2 -> NotesScreen(viewModel = notesVm, onOpenHodinyLecture = onOpenHodinyLecture)
                else -> SettingsScreen(viewModel = settingsVm, onOpenOnboarding = onOpenOnboarding)
            }
        }
    }
}
