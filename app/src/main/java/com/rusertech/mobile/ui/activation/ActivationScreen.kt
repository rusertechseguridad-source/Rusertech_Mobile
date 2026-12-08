package com.rusertech.mobile.ui.activation

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rusertech.mobile.BuildConfig
import com.rusertech.mobile.R
import com.rusertech.mobile.ui.common.GradientButton
import com.rusertech.mobile.ui.common.RusertechTextField
import com.rusertech.mobile.ui.common.contactOperator
import com.rusertech.mobile.ui.theme.*
import kotlinx.coroutines.delay

/** Paso 1 (datos) y paso 2 (espera) de la activación del teléfono. */
@Composable
fun ActivationScreen(
    onActivated: () -> Unit,
    viewModel: ActivationViewModel = hiltViewModel()
) {
    val waiting = viewModel.waiting
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    // Consulta solo con la pantalla visible; al volver a la app, en el acto.
    LaunchedEffect(waiting) {
        if (waiting != true) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val next = viewModel.checkOnce()
                if (viewModel.approved || viewModel.waiting != true) break
                delay(next * 1000)
            }
        }
    }
    LaunchedEffect(viewModel.approved) {
        if (viewModel.approved) {
            delay(1200)  // el conductor alcanza a leer "Activada"
            onActivated()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(deepSpaceGradient())
            .padding(24.dp).systemBarsPadding().imePadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            painterResource(R.drawable.rusertech_logo),
            contentDescription = stringResource(R.string.app_name),
            modifier = Modifier.size(88.dp).clip(RoundedCornerShape(20.dp))
        )
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.app_name_branded), fontSize = 24.sp, fontWeight = FontWeight.W500, color = TextPrimary)
        Spacer(Modifier.height(24.dp))

        when (waiting) {
            null -> CircularProgressIndicator(color = TechGlowCyan)
            true -> WaitingContent(viewModel)
            false -> FormContent(viewModel)
        }

        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.app_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            fontSize = 12.sp, color = TextSecondary, textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun FormContent(viewModel: ActivationViewModel) {
    Text("Paso 1 de 3 · Activar este teléfono", fontSize = 15.sp, fontWeight = FontWeight.W600, color = TextPrimary)
    Spacer(Modifier.height(6.dp))
    Text(
        "Se hace una sola vez. Después tu operador te da un código para cada viaje.",
        fontSize = 13.sp, color = TextSecondary, textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(20.dp))
    RusertechTextField(viewModel.documentId, viewModel::onDocumentChange,
        stringResource(R.string.register_dni_label), stringResource(R.string.register_dni_placeholder),
        error = viewModel.documentError, keyboardType = KeyboardType.Text)
    Spacer(Modifier.height(12.dp))
    RusertechTextField(viewModel.name, viewModel::onNameChange,
        "Nombre y apellido", "Como figura en tu documento",
        error = viewModel.nameError, capitalization = KeyboardCapitalization.Words)
    Spacer(Modifier.height(12.dp))
    RusertechTextField(viewModel.cuit, viewModel::onCuitChange,
        "CUIT de tu empresa", "11 números, con o sin guiones",
        error = viewModel.cuitError, keyboardType = KeyboardType.Number, imeAction = ImeAction.Done)
    Spacer(Modifier.height(16.dp))
    viewModel.message?.let {
        Text(it, color = SOSRed, fontSize = 14.sp, fontWeight = FontWeight.W500, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
    }
    // Siempre habilitado: al tocarlo se muestran los errores de cada campo.
    GradientButton("Enviar solicitud", true, viewModel.isLoading) { viewModel.submit() }
}

@Composable
private fun WaitingContent(viewModel: ActivationViewModel) {
    val context = LocalContext.current
    val operatorPhone = stringResource(R.string.operator_contact_phone)
    val appName = stringResource(R.string.app_name_branded)

    // Reloj de pantalla para "Última verificación hace N s".
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }

    if (viewModel.approved) {
        Text("Paso 2 de 3 · Activada", fontSize = 18.sp, fontWeight = FontWeight.W600, color = TechGlowCyan)
        Spacer(Modifier.height(8.dp))
        Text("Ahora ingresá el código del viaje.", fontSize = 14.sp, color = TextSecondary)
        return
    }
    Text("Paso 2 de 3", fontSize = 14.sp, color = TextSecondary)
    Spacer(Modifier.height(8.dp))
    Text(
        "Aguarde a que se active su cuenta",
        fontSize = 20.sp, fontWeight = FontWeight.W600, color = TextPrimary, textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(10.dp))
    Text(
        "Tu operador tiene que aprobar este teléfono. Podés dejar la app abierta o volver más tarde.",
        fontSize = 14.sp, color = TextSecondary, textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(20.dp))
    CircularProgressIndicator(color = TechGlowCyan, modifier = Modifier.size(36.dp))
    Spacer(Modifier.height(14.dp))
    val seconds = ((now - viewModel.lastCheckAt) / 1000).coerceAtLeast(0)
    Text(
        when {
            viewModel.offline && viewModel.retryAfterSeconds != null -> "Verificando, esperá un momento…"
            viewModel.offline -> "Sin conexión, reintentando…"
            viewModel.lastCheckAt == 0L -> "Verificando…"
            else -> "Última verificación hace $seconds s"
        },
        fontSize = 13.sp, color = if (viewModel.offline) WarningAmber else TextMuted
    )
    Spacer(Modifier.height(10.dp))
    Text(
        "¿Te equivocaste en un dato? Avisale al operador para que rechace la solicitud y enviá otra.",
        fontSize = 12.sp, color = TextMuted, textAlign = TextAlign.Center
    )
    if (operatorPhone.isNotBlank()) {
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = {
            contactOperator(
                context, operatorPhone,
                buildString {
                    append("Hola, envié la activación del teléfono en $appName.")
                    if (viewModel.name.isNotBlank()) append(" Nombre: ${viewModel.name.trim()}.")
                    if (viewModel.documentId.isNotBlank()) append(" Documento: ${viewModel.documentId.trim()}.")
                    append(" ¿Me la podés aprobar?")
                }
            )
        }) { Text("Avisar al operador por WhatsApp", fontSize = 14.sp, color = TechGlowCyan) }
    }
}
