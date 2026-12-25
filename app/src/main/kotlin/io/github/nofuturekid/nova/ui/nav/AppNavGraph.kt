package io.github.nofuturekid.nova.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dagger.hilt.android.EntryPointAccessors
import io.github.nofuturekid.nova.data.alerts.AlertsEntryPoint
import io.github.nofuturekid.nova.data.model.Server
import io.github.nofuturekid.nova.ui.screens.demo.DemoEntryViewModel
import io.github.nofuturekid.nova.ui.screens.demo.DemoServerSheet
import io.github.nofuturekid.nova.ui.screens.demo.LocalDemoEntry
import io.github.nofuturekid.nova.ui.screens.main.MainScreen
import io.github.nofuturekid.nova.ui.screens.network.NetworkScreen
import io.github.nofuturekid.nova.ui.screens.plugins.PluginsScreen
import io.github.nofuturekid.nova.ui.screens.server.AddEditServerSheet
import io.github.nofuturekid.nova.ui.screens.server.ServerListScreen
import io.github.nofuturekid.nova.ui.screens.settings.AboutLibrariesScreen
import io.github.nofuturekid.nova.ui.screens.settings.SettingsScreen
import io.github.nofuturekid.nova.ui.screens.webui.WebUiScreen
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.serialization.Serializable

object Routes {
    const val Main       = "main"
    const val ServerList = "server_list"
    const val Settings   = "settings"
    const val AboutLibraries = "about_libraries"
    const val Plugins    = "plugins"
    const val Network    = "network"
}

/** A container's web UI, opened inside the app. */
@Serializable
data class WebUiRoute(val title: String, val url: String)

@Composable
fun AppNavGraph() {
    val navController = rememberNavController()
    var sheetServer by remember { mutableStateOf<SheetTarget?>(null) }

    val demo: DemoEntryViewModel = hiltViewModel()

    // A tap on an alert notification lands on the main screen, whichever screen is open (ADR-0048).
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(Unit) {
        EntryPointAccessors.fromApplication(appContext, AlertsEntryPoint::class.java)
            .pendingNavigation().request.filterNotNull()
            .collect { navController.popBackStack(Routes.Main, inclusive = false) }
    }

    CompositionLocalProvider(LocalDemoEntry provides demo::enter) {
    NavHost(navController = navController, startDestination = Routes.Main) {
        composable(Routes.Main) {
            MainScreen(
                onOpenServerList = { navController.navigate(Routes.ServerList) },
                onOpenSettings = { navController.navigate(Routes.Settings) },
                onAddServer = { sheetServer = SheetTarget.New },
                onOpenWebUi = { title, url -> navController.navigate(WebUiRoute(title, url)) },
            )
        }
        composable(Routes.ServerList) {
            ServerListScreen(
                onBack = { navController.popBackStack() },
                onAdd = { sheetServer = SheetTarget.New },
                onEdit = { sheetServer = SheetTarget.Edit(it) },
            )
        }
        composable(Routes.Settings) {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onOpenAboutLibraries = { navController.navigate(Routes.AboutLibraries) },
                onOpenPlugins = { navController.navigate(Routes.Plugins) },
                onOpenNetwork = { navController.navigate(Routes.Network) },
            )
        }
        composable(Routes.AboutLibraries) {
            AboutLibrariesScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.Plugins) {
            PluginsScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.Network) {
            NetworkScreen(onBack = { navController.popBackStack() })
        }
        composable<WebUiRoute> { entry ->
            val route = entry.toRoute<WebUiRoute>()
            WebUiScreen(title = route.title, url = route.url, onClose = { navController.popBackStack() })
        }
    }
    }

    when (val target = sheetServer) {
        SheetTarget.New -> AddEditServerSheet(
            server = null,
            onDismiss = { sheetServer = null },
            onSaved = { sheetServer = null },
            onDeleted = { sheetServer = null },
        )
        is SheetTarget.Edit -> if (target.server.isDemo) DemoServerSheet(
            onDismiss = { sheetServer = null },
            onRemoved = { sheetServer = null },
            vm = demo,
        ) else AddEditServerSheet(
            server = target.server,
            onDismiss = { sheetServer = null },
            onSaved = { sheetServer = null },
            onDeleted = { sheetServer = null },
        )
        null -> Unit
    }
}

private sealed interface SheetTarget {
    data object New : SheetTarget
    data class Edit(val server: Server) : SheetTarget
}
