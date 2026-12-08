package com.rusertech.mobile.domain.model

/**
 * Identidad con la que el teléfono manda datos.
 *
 * App 1.2.0 (teléfono activado, [deviceActivated] = true):
 *  - la credencial es el Bearer propio del teléfono (lo agrega AuthInterceptor),
 *    [apiKey] queda vacío;
 *  - [plate] y [authorizationId] son los de la autorización abierta, vacíos
 *    entre viajes: la cola se sigue vaciando igual (R3), con la patente
 *    guardada en cada fila de Room (R1).
 *
 * Identidad 1.1.x (anterior a la activación): [apiKey] compartida y [plate] del
 * login. Se conserva solo hasta que el teléfono se activa (migración).
 *
 * documentId: DNI (AR), CPF (BR), RUT (CL), Cédula (CO), INE (MX), etc.
 * avlUserCode: avl_user compartido de ingesta mobile del tenant.
 */
data class UserIdentity(
    val documentId: String,
    val plate: String,
    val activationCode: String = "",
    val avlUserCode: String = "",
    val apiKey: String = "",
    val deviceActivated: Boolean = false,
    val authorizationId: String? = null,
    /** Viaje `free` creado al canjear un código de seguimiento libre. */
    val freeTripId: String? = null
) {
    /** Hay una credencial con la que mandar datos (Bearer o key 1.1.x). */
    val canSync: Boolean get() = deviceActivated || apiKey.isNotBlank()

    /** Header X-Hub-Api-Key: solo la 1.1.x; con Bearer no se manda. */
    val apiKeyHeader: String? get() = apiKey.takeIf { it.isNotBlank() && !deviceActivated }

    /** 1.2.0: un teléfono activado solo hace seguimiento con un código canjeado. */
    val canTrack: Boolean get() = !(deviceActivated && authorizationId == null)
}
