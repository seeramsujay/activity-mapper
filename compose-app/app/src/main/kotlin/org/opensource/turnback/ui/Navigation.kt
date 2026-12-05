package org.opensource.turnback.ui

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import org.opensource.turnback.TurnBackApp
import org.opensource.turnback.ui.screens.EditorScreen
import org.opensource.turnback.ui.screens.HistoryScreen
import org.opensource.turnback.ui.screens.HomeScreen
import org.opensource.turnback.ui.screens.HudScreen
import org.opensource.turnback.ui.screens.OfflineMapsScreen
import org.opensource.turnback.ui.screens.SettingsScreen
import org.opensource.turnback.ui.screens.SummaryScreen

object Routes {
    const val HOME = "home"
    const val HUD = "hud"
    const val HISTORY = "history"
    const val SUMMARY = "summary/{id}"
    const val EDITOR = "editor/{id}"
    const val OFFLINE = "offline"
    const val SETTINGS = "settings"

    fun summary(id: Long) = "summary/$id"
    fun editor(id: Long) = "editor/$id"
}

@Composable
fun TurnBackNavHost(app: TurnBackApp) {
    val nav = rememberNavController()
    val idArg = listOf(navArgument("id") { type = NavType.LongType })

    NavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                app = app,
                onOpenHud = { nav.navigate(Routes.HUD) },
                onHistory = { nav.navigate(Routes.HISTORY) },
                onOfflineMaps = { nav.navigate(Routes.OFFLINE) },
                onSettings = { nav.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.HUD) {
            HudScreen(
                app = app,
                onBack = { nav.popBackStack() },
                onFinished = { id ->
                    nav.popBackStack(Routes.HOME, inclusive = false)
                    nav.navigate(Routes.summary(id))
                },
            )
        }
        composable(Routes.HISTORY) {
            HistoryScreen(app = app, onBack = { nav.popBackStack() }, onOpen = { nav.navigate(Routes.summary(it)) })
        }
        composable(Routes.SUMMARY, arguments = idArg) { entry ->
            val id = entry.arguments?.getLong("id") ?: return@composable
            SummaryScreen(
                app = app,
                sessionId = id,
                onBack = { nav.popBackStack() },
                onEdit = { nav.navigate(Routes.editor(id)) },
            )
        }
        composable(Routes.EDITOR, arguments = idArg) { entry ->
            val id = entry.arguments?.getLong("id") ?: return@composable
            EditorScreen(
                app = app,
                sessionId = id,
                onBack = { nav.popBackStack() },
                onSaved = { newId ->
                    // Back to History if we came from there, else Home; then show the result.
                    val inHistory = nav.popBackStack(Routes.HISTORY, inclusive = false)
                    if (!inHistory) nav.popBackStack(Routes.HOME, inclusive = false)
                    when {
                        newId != null -> nav.navigate(Routes.summary(newId))
                        !inHistory -> nav.navigate(Routes.HISTORY) // several results: list them
                    }
                },
            )
        }
        composable(Routes.OFFLINE) { OfflineMapsScreen(app = app, onBack = { nav.popBackStack() }) }
        composable(Routes.SETTINGS) { SettingsScreen(app = app, onBack = { nav.popBackStack() }) }
    }
}
