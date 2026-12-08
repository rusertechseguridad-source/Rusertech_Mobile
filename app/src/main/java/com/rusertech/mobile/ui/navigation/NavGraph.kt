package com.rusertech.mobile.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.rusertech.mobile.ui.activation.ActivationScreen
import com.rusertech.mobile.ui.attachments.AttachmentsScreen
import com.rusertech.mobile.ui.events.EventsScreen
import com.rusertech.mobile.ui.splash.SplashRoute
import com.rusertech.mobile.ui.splash.StartDestination
import com.rusertech.mobile.ui.tracking.TrackingScreen
import com.rusertech.mobile.ui.tripcode.TripCodeScreen
import com.rusertech.mobile.ui.tripcode.TripCodeViewModel

/**
 * 1.3.0: activación del teléfono (código + selfie) → menú con código → seguimiento. Cada fin
 * de etapa vuelve a "splash", que decide el destino con el estado guardado.
 */
@Composable
fun RusertechNavHost(navController: NavHostController = rememberNavController()) {
    // Reemplaza todo el back stack: no se vuelve a una etapa anterior.
    fun go(route: String) = navController.navigate(route) { popUpTo(0) { inclusive = true } }

    NavHost(navController, startDestination = "splash") {
        composable("splash") {
            SplashRoute(onDestination = { dest ->
                when (dest) {
                    StartDestination.TRACKING -> go("tracking")
                    StartDestination.ACTIVATION -> go("activation")
                    StartDestination.TRIP_CODE -> go("trip_code")
                    StartDestination.CREATE_TRIP -> go("create_trip")
                    StartDestination.LOADING -> Unit
                }
            })
        }
        composable("activation") { ActivationScreen(onActivated = { go("splash") }) }
        composable("trip_code") {
            TripCodeScreen(onNext = { next ->
                when (next) {
                    TripCodeViewModel.Next.Tracking -> go("tracking")
                    TripCodeViewModel.Next.CreateTrip -> go("create_trip")
                    TripCodeViewModel.Next.Activation -> go("splash")
                }
            })
        }
        composable("create_trip") {
            val hasPrevious = navController.previousBackStackEntry != null
            com.rusertech.mobile.ui.mode.CreateTripScreen(
                onCodeCancelled = if (hasPrevious) null else ({ go("splash") }),
                onTripCreated = { go("tracking") },
                // Desde el código o el arranque no hay pantalla anterior: el
                // viaje autorizado se crea acá, no se vuelve atrás.
                onBack = { if (navController.previousBackStackEntry != null) navController.popBackStack() }
            )
        }
        composable("tracking") {
            TrackingScreen(
                onLogout = { go("splash") },
                onTripFinished = { go("splash") },
                onNavigateToEvents = { navController.navigate("events") },
                onNavigateToAttachments = { navController.navigate("attachments") },
                onNavigateToMap = { navController.navigate("map") },
                onNavigateToCreateTrip = { navController.navigate("create_trip") }
            )
        }
        composable("events") { EventsScreen(onBack = { navController.popBackStack() }) }
        composable("attachments") { AttachmentsScreen(onBack = { navController.popBackStack() }) }
        composable("map") { com.rusertech.mobile.ui.map.MapScreen(onBack = { navController.popBackStack() }) }
    }
}
