package com.rusertech.mobile.ui.mode

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.rusertech.mobile.ui.common.GradientButton
import com.rusertech.mobile.ui.common.RusertechTextField
import com.rusertech.mobile.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateTripScreen(
    onTripCreated: () -> Unit,
    onBack: () -> Unit,
    /** 1.2.0: sin pantalla anterior (se llegó con un código) se ofrece cancelar el código. */
    onCodeCancelled: (() -> Unit)? = null,
    viewModel: CreateTripViewModel = hiltViewModel()
) {
    var confirmCancel by remember { mutableStateOf(false) }
    if (confirmCancel && onCodeCancelled != null) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("Cancelar código", color = TextPrimary) },
            text = { Text("Se cierra el código ingresado y volvés al ingreso de código. Vas a necesitar uno nuevo del operador.", color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = { confirmCancel = false; viewModel.cancelCode(onCodeCancelled) }) {
                    Text("Cancelar código", color = SOSRed)
                }
            },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("Seguir", color = TextPrimary) } },
            containerColor = DeepSpaceTop
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Generar Viaje", fontSize = 18.sp, color = TextPrimary) },
                navigationIcon = {
                    if (onCodeCancelled == null) {
                        IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Volver", tint = TextPrimary) }
                    }
                },
                actions = {
                    if (onCodeCancelled != null) {
                        TextButton(onClick = { confirmCancel = true }) { Text("Cancelar código", color = TextSecondary) }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DeepSpaceTop)
            )
        },
        containerColor = DeepSpaceBottom
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(deepSpaceGradient())
                .padding(padding)
                .consumeWindowInsets(padding)
                .padding(horizontal = 24.dp)
                .imePadding()
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(Modifier.height(16.dp))
            
            Text(
                "Ingresá los detalles del viaje. El origen y destino son obligatorios.",
                color = TextSecondary,
                fontSize = 14.sp
            )
            Spacer(Modifier.height(24.dp))
            
            RusertechTextField(
                value = viewModel.origin,
                onValueChange = viewModel::onOriginChange,
                label = "Origen",
                placeholder = "Ej: Calle Falsa 123, Ciudad",
                error = viewModel.originError,
                capitalization = KeyboardCapitalization.Sentences
            )
            Spacer(Modifier.height(16.dp))
            
            RusertechTextField(
                value = viewModel.destination,
                onValueChange = viewModel::onDestinationChange,
                label = "Destino",
                placeholder = "Ej: Av. Siempreviva 742, Ciudad",
                error = viewModel.destinationError,
                capitalization = KeyboardCapitalization.Sentences
            )
            Spacer(Modifier.height(16.dp))
            
            RusertechTextField(
                value = viewModel.cargoType,
                onValueChange = viewModel::onCargoTypeChange,
                label = "Tipo de Carga (Opcional)",
                placeholder = "Ej: Refrigerado, Seco, Peligroso",
                capitalization = KeyboardCapitalization.Words
            )
            Spacer(Modifier.height(16.dp))
            
            RusertechTextField(
                value = viewModel.notes,
                onValueChange = viewModel::onNotesChange,
                label = "Notas (Opcional)",
                placeholder = "Ej: Instrucciones de entrega",
                capitalization = KeyboardCapitalization.Sentences,
                singleLine = false,
                maxLines = 4,
                modifier = Modifier.heightIn(min = 100.dp)
            )
            Spacer(Modifier.height(20.dp))

            // FIX-2: duración planificada del viaje. Chips con opciones
            // cerradas — sin texto libre. El backend calcula planned_end.
            Text("Duración estimada", color = TextSecondary, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CreateTripViewModel.PLANNED_HOURS_OPTIONS.forEach { hours ->
                    val selected = viewModel.plannedHours == hours
                    FilterChip(
                        selected = selected,
                        onClick = { viewModel.onPlannedHoursChange(hours) },
                        label = {
                            Text(
                                "+${hours} h",
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.W600 else FontWeight.Normal
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = SurfaceInput,
                            labelColor = TextSecondary,
                            selectedContainerColor = TechGlowCyan.copy(alpha = 0.2f),
                            selectedLabelColor = TechGlowCyan
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = SurfaceBorder,
                            selectedBorderColor = TechGlowCyan
                        )
                    )
                }
            }
            Spacer(Modifier.height(32.dp))
            
            if (viewModel.networkError != null) {
                Text(viewModel.networkError!!, color = SOSRed, fontSize = 13.sp, fontWeight = FontWeight.W500)
                Spacer(Modifier.height(16.dp))
            }
            
            GradientButton(
                text = "Iniciar Viaje", 
                enabled = viewModel.isValid, 
                loading = viewModel.isLoading
            ) {
                viewModel.createTrip(onTripCreated)
            }
            
            Spacer(Modifier.height(32.dp))
        }
    }
}
