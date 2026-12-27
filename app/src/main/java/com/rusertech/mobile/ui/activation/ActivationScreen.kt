package com.rusertech.mobile.ui.activation

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import com.rusertech.mobile.BuildConfig
import com.rusertech.mobile.R
import com.rusertech.mobile.ui.activation.ActivationViewModel.Stage
import com.rusertech.mobile.ui.common.GradientButton
import com.rusertech.mobile.ui.common.RusertechTextField
import com.rusertech.mobile.ui.common.contactOperator
import com.rusertech.mobile.ui.theme.*
import java.io.File

/** Óvalo de la cara: la guía y la vista previa usan la misma forma. */
private val OvalShape = GenericShape { size, _ -> addOval(Rect(Offset.Zero, size)) }

/**
 * Pide la cámara frontal. Android no lo garantiza: cada fabricante decide si
 * respeta estos extras (MIUI suele hacerlo); si no, el conductor la gira.
 */
private class FrontCameraTakePicture : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: Context, input: Uri): Intent =
        super.createIntent(context, input).apply {
            putExtra("android.intent.extras.CAMERA_FACING", 1)
            putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
            putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
        }
}

/** 1.3.0: código de activación + selfie → ACTIVAR. Se hace una sola vez. */
@Composable
fun ActivationScreen(
    onActivated: () -> Unit,
    viewModel: ActivationViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    // Uri de la foto en curso: sobrevive a que el sistema cierre la app
    // mientras la cámara está abierta.
    var captureUri by rememberSaveable { mutableStateOf<Uri?>(null) }

    // En la guía o la vista previa, "atrás" vuelve al formulario (no cierra la app).
    androidx.activity.compose.BackHandler(enabled = viewModel.registered == false && viewModel.stage != Stage.FORM) {
        viewModel.backToForm()
    }

    val cameraLauncher = rememberLauncherForActivityResult(FrontCameraTakePicture()) { ok ->
        val uri = captureUri
        if (ok && uri != null) viewModel.onPhotoTaken(uri)
        // Cancelada: se borra el archivo que la cámara pudo haber creado.
        else if (uri != null) runCatching { context.contentResolver.delete(uri, null, null) }
    }
    fun launchCamera() {
        val uri = runCatching { createSelfieUri(context) }.getOrNull()
        if (uri == null) { viewModel.onCameraError("No se pudo preparar la cámara. Probá de nuevo."); return }
        captureUri = uri
        runCatching { cameraLauncher.launch(uri) }
            .onFailure { viewModel.onCameraError("No se encontró una app de cámara en el teléfono.") }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera()
        else viewModel.onCameraError(
            "Sin permiso de cámara no se puede sacar la selfie. Habilitalo en los ajustes de la app.",
            permissionDenied = true
        )
    }
    val openCamera = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(deepSpaceGradient())
            .padding(24.dp).systemBarsPadding().imePadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when {
            viewModel.registered == null -> CircularProgressIndicator(color = TechGlowCyan)
            viewModel.registered == true -> RegisteredContent(viewModel, onActivated)
            viewModel.stage == Stage.GUIDE -> GuideContent(viewModel, openCamera)
            viewModel.stage == Stage.PREVIEW -> PreviewContent(viewModel)
            else -> FormContent(viewModel, onActivated)
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.app_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            fontSize = 12.sp, color = TextSecondary, textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun Header() {
    Image(
        painterResource(R.drawable.rusertech_logo),
        contentDescription = stringResource(R.string.app_name),
        modifier = Modifier.size(72.dp).clip(RoundedCornerShape(18.dp))
    )
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.app_name_branded), fontSize = 22.sp, fontWeight = FontWeight.W500, color = TextPrimary)
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun ColumnScope.FormContent(viewModel: ActivationViewModel, onActivated: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Header()
    Text("Activar este teléfono", fontSize = 16.sp, fontWeight = FontWeight.W600, color = TextPrimary)
    Spacer(Modifier.height(6.dp))
    Text(
        "Se hace una sola vez. Pegá el código que te dio tu operador y sacate una selfie.",
        fontSize = 13.sp, color = TextSecondary, textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(20.dp))
    // Dos líneas: el código (36 caracteres) se lee entero aun con letra grande.
    RusertechTextField(
        viewModel.code, viewModel::onCodeChange,
        "Código de activación", "Pegalo acá",
        error = viewModel.codeError, singleLine = false, maxLines = 2, imeAction = ImeAction.Done
    )
    TextButton(
        onClick = {
            val text = clipboard.getText()?.text
            if (text.isNullOrBlank()) viewModel.onPasteEmpty() else viewModel.onCodeChange(text)
        },
        modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)
    ) { Text("Pegar código", fontSize = 14.sp, color = TechGlowCyan) }
    Spacer(Modifier.height(8.dp))

    val thumb = viewModel.selfieThumb
    if (thumb != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Image(
                thumb.asImageBitmap(), contentDescription = "Tu selfie",
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(64.dp).clip(CircleShape).border(1.dp, TechGlowCyan, CircleShape)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Selfie lista", fontSize = 14.sp, color = TextPrimary, fontWeight = FontWeight.W500)
                TextButton(onClick = viewModel::openGuide, contentPadding = PaddingValues(0.dp)) {
                    Text("Sacarla de nuevo", fontSize = 14.sp, color = TechGlowCyan)
                }
            }
        }
    } else {
        OutlinedButton(
            onClick = viewModel::openGuide,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            border = BorderStroke(1.dp, TechGlowCyan),
            shape = RoundedCornerShape(12.dp)
        ) {
            if (viewModel.processingPhoto) CircularProgressIndicator(Modifier.size(20.dp), color = TechGlowCyan, strokeWidth = 2.dp)
            else Text("Sacarme la selfie", fontSize = 15.sp, color = TechGlowCyan)
        }
    }
    Spacer(Modifier.height(20.dp))
    viewModel.message?.let {
        Text(it, color = SOSRed, fontSize = 14.sp, fontWeight = FontWeight.W500, textAlign = TextAlign.Center)
        if (viewModel.cameraDenied) {
            val context = LocalContext.current
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("Abrir ajustes de la app", fontSize = 14.sp, color = TechGlowCyan) }
        }
        Spacer(Modifier.height(12.dp))
    }
    GradientButton("ACTIVAR", viewModel.canActivate, viewModel.isLoading) { viewModel.activate(onActivated) }
    OperatorHelp(
        if (viewModel.missingAsset) "Hola, la activación del teléfono quedó incompleta. Necesito un código NUEVO: el anterior ya no sirve."
        else "Hola, necesito el código de activación del teléfono."
    )
}

@Composable
private fun GuideContent(viewModel: ActivationViewModel, openCamera: () -> Unit) {
    Text("Selfie para validar tu identidad", fontSize = 18.sp, fontWeight = FontWeight.W600, color = TextPrimary, textAlign = TextAlign.Center)
    Spacer(Modifier.height(16.dp))
    // Óvalo de referencia: así tiene que quedar la cara en la foto.
    Box(Modifier.size(200.dp, 250.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawOval(color = SurfaceElevated, topLeft = Offset.Zero, size = Size(size.width, size.height))
            drawOval(
                color = TechGlowCyan, topLeft = Offset.Zero, size = Size(size.width, size.height),
                style = Stroke(width = 3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f)))
            )
        }
        Text("Tu cara\nacá adentro", fontSize = 14.sp, color = TextSecondary, textAlign = TextAlign.Center)
    }
    Spacer(Modifier.height(18.dp))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Tip("Luz de frente: que la luz te dé en la cara, no detrás (sin contraluz).")
        Tip("Teléfono a la altura de los ojos, con la cara entera dentro del óvalo.")
        Tip("Sin anteojos de sol, gorra ni barbijo.")
        Tip("Mirá a la cámara. Si podés, con una pared lisa de fondo.")
    }
    Spacer(Modifier.height(20.dp))
    viewModel.message?.let {
        Text(it, color = SOSRed, fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
    }
    if (viewModel.processingPhoto) {
        CircularProgressIndicator(color = TechGlowCyan)
    } else {
        GradientButton("Abrir cámara", true, false) { openCamera() }
        TextButton(onClick = viewModel::backToForm, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Volver", fontSize = 14.sp, color = TextSecondary)
        }
    }
}

@Composable
private fun Tip(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text("•", fontSize = 14.sp, color = TechGlowCyan)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 14.sp, color = TextPrimary)
    }
}

@Composable
private fun PreviewContent(viewModel: ActivationViewModel) {
    val photo = viewModel.preview ?: return
    Text("¿Se te ve bien la cara?", fontSize = 18.sp, fontWeight = FontWeight.W600, color = TextPrimary)
    Spacer(Modifier.height(16.dp))
    Image(
        photo.asImageBitmap(), contentDescription = "Vista previa de la selfie",
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(200.dp, 250.dp).clip(OvalShape).border(2.dp, TechGlowCyan, OvalShape)
    )
    if (!viewModel.previewFaceFound) {
        Spacer(Modifier.height(12.dp))
        Text(
            "No encontramos bien tu cara. Probá de nuevo de frente, más cerca, con más luz y sin nada que la tape.",
            fontSize = 14.sp, color = WarningAmber, textAlign = TextAlign.Center
        )
    }
    Spacer(Modifier.height(20.dp))
    if (viewModel.previewFaceFound) {
        GradientButton("Usar esta foto", true, false) { viewModel.acceptPhoto() }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = viewModel::retakePhoto, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Repetir", fontSize = 15.sp, color = TechGlowCyan)
        }
    } else {
        GradientButton("Repetir", true, false) { viewModel.retakePhoto() }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = viewModel::acceptPhoto, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Usar esta foto igual", fontSize = 15.sp, color = TextSecondary)
        }
    }
}

@Composable
private fun RegisteredContent(viewModel: ActivationViewModel, onActivated: () -> Unit) {
    Header()
    Text("Teléfono registrado", fontSize = 18.sp, fontWeight = FontWeight.W600, color = TechGlowCyan)
    Spacer(Modifier.height(8.dp))
    Text(
        viewModel.message ?: "Falta validar el ingreso con el servidor.",
        fontSize = 14.sp, color = TextSecondary, textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(20.dp))
    GradientButton("Reintentar", true, viewModel.isLoading) { viewModel.retryAuth(onActivated) }
    TextButton(onClick = viewModel::useAnotherCode, modifier = Modifier.heightIn(min = 48.dp)) {
        Text("Cargar otro código", fontSize = 14.sp, color = TextSecondary)
    }
    OperatorHelp("Hola, registré el teléfono pero no puedo ingresar.")
}

@Composable
private fun OperatorHelp(text: String) {
    val context = LocalContext.current
    val operatorPhone = stringResource(R.string.operator_contact_phone)
    val appName = stringResource(R.string.app_name_branded)
    if (operatorPhone.isBlank()) return
    Spacer(Modifier.height(10.dp))
    TextButton(
        onClick = { contactOperator(context, operatorPhone, "$text ($appName)") },
        modifier = Modifier.heightIn(min = 48.dp)
    ) { Text("Avisar al operador por WhatsApp", fontSize = 14.sp, color = TechGlowCyan) }
}

/** Archivo temporal donde la cámara escribe la selfie (se borra al procesarla). */
private fun createSelfieUri(context: Context): Uri {
    val dir = File(context.cacheDir, "cargo_photos").apply { mkdirs() }
    val file = File(dir, "selfie_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}
