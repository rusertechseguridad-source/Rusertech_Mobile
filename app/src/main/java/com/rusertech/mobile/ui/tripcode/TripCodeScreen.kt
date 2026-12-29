package com.rusertech.mobile.ui.tripcode

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rusertech.mobile.BuildConfig
import com.rusertech.mobile.R
import com.rusertech.mobile.ui.common.BackgroundNoticeBanner
import com.rusertech.mobile.ui.common.DriverBadge
import com.rusertech.mobile.ui.common.GradientButton
import com.rusertech.mobile.ui.common.RusertechTextField
import com.rusertech.mobile.ui.common.contactOperator
import com.rusertech.mobile.ui.common.rememberAutostartAllowed
import com.rusertech.mobile.ui.theme.*
import com.rusertech.mobile.ui.tripcode.TripCodeViewModel.Mode
import com.rusertech.mobile.util.BackgroundNotice

/** Menú: "Generar viaje" o "Seguimiento libre"; los dos piden código. Requiere red. */
@Composable
fun TripCodeScreen(
    onNext: (TripCodeViewModel.Next) -> Unit,
    viewModel: TripCodeViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val driverName by viewModel.driverName.collectAsStateWithLifecycle()
    val photoAt by viewModel.driverPhotoAt.collectAsStateWithLifecycle()
    val operatorPhone = stringResource(R.string.operator_contact_phone)
    val appName = stringResource(R.string.app_name_branded)
    val mode = viewModel.mode

    // Con un modo elegido, "atrás" vuelve al menú.
    BackHandler(enabled = mode != null && viewModel.mismatch == null) { viewModel.choose(null) }

    Column(
        modifier = Modifier.fillMaxSize().background(deepSpaceGradient())
            .padding(24.dp).systemBarsPadding().imePadding()
    ) {
        DriverBadge(driverName, photoAt)
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Se pide acá, antes del primer viaje: es cuando se instala el teléfono.
            val autostart = rememberAutostartAllowed()
            if (mode == null && autostart == false) {
                Spacer(Modifier.height(12.dp))
                BackgroundNoticeBanner(BackgroundNotice.AUTOSTART_OFF, autostart, cut = null, onDismiss = null)
            }
            Image(
                painterResource(R.drawable.rusertech_logo),
                contentDescription = stringResource(R.string.app_name),
                modifier = Modifier.size(88.dp).clip(RoundedCornerShape(20.dp))
            )
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.app_name_branded), fontSize = 24.sp, fontWeight = FontWeight.W500, color = TextPrimary)
            Spacer(Modifier.height(20.dp))
            if (viewModel.pendingClose) {
                Text(
                    "Viaje anterior finalizado. El cierre está guardado y se envía apenas haya señal.",
                    fontSize = 13.sp, color = WarningAmber, textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(14.dp))
            }

            if (mode == null) {
                Text("¿Qué vas a hacer?", fontSize = 16.sp, fontWeight = FontWeight.W600, color = TextPrimary)
                Spacer(Modifier.height(16.dp))
                GradientButton("Generar viaje", true, false) { viewModel.choose(Mode.TRIP) }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { viewModel.choose(Mode.FREE) },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    border = BorderStroke(1.dp, TechGlowCyan),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("Seguimiento libre", fontSize = 15.sp, color = TechGlowCyan) }
            } else {
                Text(
                    if (mode == Mode.TRIP) "Código del viaje" else "Código del seguimiento libre",
                    fontSize = 16.sp, fontWeight = FontWeight.W600, color = TextPrimary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Ingresá el código que te dio tu operador. Sirve para una sola vez. Necesitás conexión.",
                    fontSize = 13.sp, color = TextSecondary, textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(20.dp))
                RusertechTextField(
                    viewModel.code, viewModel::onCodeChange,
                    "Código", "8 letras y números",
                    error = viewModel.error, capitalization = KeyboardCapitalization.Characters,
                    imeAction = ImeAction.Done
                )
                Spacer(Modifier.height(16.dp))
                if (viewModel.mismatch != null) {
                    // El código ya quedó canjeado: solo se puede seguir con lo que abrió.
                    GradientButton("Continuar así", true, false) { viewModel.continueAfterMismatch(onNext) }
                } else {
                    GradientButton("Comenzar", viewModel.isValid, viewModel.isLoading) { viewModel.submit(onNext) }
                }
                if (viewModel.mismatch == null) {
                    TextButton(onClick = { viewModel.choose(null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Volver", fontSize = 14.sp, color = TextSecondary)
                    }
                }
            }
            if (operatorPhone.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = {
                    contactOperator(context, operatorPhone, "Hola, necesito un código de viaje para $appName.")
                }) { Text(stringResource(R.string.register_request_code), fontSize = 14.sp, color = TechGlowCyan) }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.app_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                fontSize = 12.sp, color = TextSecondary, textAlign = TextAlign.Center
            )
        }
    }
}
