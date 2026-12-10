package com.rusertech.mobile.ui.navigation

import androidx.lifecycle.ViewModel
import com.rusertech.mobile.data.local.prefs.UserPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/** Estado del registro que decide la navegación global (vuelta a la activación). */
@HiltViewModel
class SessionViewModel @Inject constructor(prefs: UserPreferences) : ViewModel() {
    /** false cuando el servidor rechazó el código y se borró el registro. */
    val hasActivation: Flow<Boolean> = prefs.hasActivation
}
