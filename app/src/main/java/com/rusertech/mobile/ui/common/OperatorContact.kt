package com.rusertech.mobile.ui.common

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Abre WhatsApp al operador con un mensaje cargado; sin WhatsApp ni
 * navegador, el marcador con el número. El número vive en el bloque MARCA de
 * strings.xml (`operator_contact_phone`).
 */
fun contactOperator(context: Context, phone: String, message: String) {
    if (phone.isBlank()) return
    val whatsapp = Intent(
        Intent.ACTION_VIEW,
        Uri.parse("https://wa.me/$phone?text=${Uri.encode(message)}")
    )
    runCatching { context.startActivity(whatsapp) }.onFailure {
        runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:+$phone"))) }
    }
}
