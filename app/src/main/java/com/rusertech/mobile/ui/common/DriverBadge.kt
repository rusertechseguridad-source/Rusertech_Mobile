package com.rusertech.mobile.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rusertech.mobile.ui.theme.SurfaceElevated
import com.rusertech.mobile.ui.theme.SurfaceBorder
import com.rusertech.mobile.ui.theme.TextSecondary
import com.rusertech.mobile.util.DriverPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Foto redonda y nombre del conductor, en chico: una línea de 24 dp que no
 * corre lo que ya hay en la pantalla. Sin nombre ni foto no ocupa lugar.
 *
 * @param photoAt cambia cada vez que se guarda una foto nueva (la recarga).
 */
@Composable
fun DriverBadge(name: String?, photoAt: Long?, modifier: Modifier = Modifier, reserveSpace: Boolean = false) {
    val context = LocalContext.current
    val photo by produceState<ImageBitmap?>(null, photoAt) {
        value = withContext(Dispatchers.IO) { DriverPhoto.load(context, 96)?.asImageBitmap() }
    }
    val label = name?.trim().orEmpty()
    if (label.isEmpty() && photo == null) {
        // Con reserveSpace el lugar queda tomado desde el inicio: cuando llegan
        // la foto y el nombre, la pantalla no salta.
        if (reserveSpace) Spacer(modifier.height(24.dp))
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        val bmp = photo
        if (bmp != null) {
            Image(
                bmp, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(24.dp).clip(CircleShape).border(0.5.dp, SurfaceBorder, CircleShape)
            )
        } else {
            Box(Modifier.size(24.dp).clip(CircleShape).background(SurfaceElevated))
        }
        if (label.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(label, fontSize = 12.sp, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
