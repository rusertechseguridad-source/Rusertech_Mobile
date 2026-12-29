package com.rusertech.mobile.util

import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * Ajustes propios de cada fabricante que deciden si la app puede trabajar en
 * segundo plano y volver a arrancar sola.
 */
object OemUtil {
    fun getManufacturer(): String = android.os.Build.MANUFACTURER.lowercase()

    /**
     * Fabricantes que cierran apps en segundo plano de forma agresiva. Honor
     * se separó de Huawei; tecno, infinix e itel (Transsion) son comunes en
     * LATAM.
     */
    fun needsSpecialSetup(): Boolean =
        getManufacturer() in listOf(
            "xiaomi", "samsung", "huawei", "honor", "oppo", "vivo", "realme", "oneplus",
            "tecno", "infinix", "itel"
        )

    /**
     * Xiaomi, Redmi y POCO reportan "Xiaomi". Su permiso de autoencendido (se
     * llama «Autoencendido en segundo plano» o «Inicio automático» según la
     * versión) viene apagado y, sin él, el sistema no le avisa a la app que
     * el teléfono arrancó.
     */
    fun isXiaomi(): Boolean = getManufacturer() == "xiaomi"

    /** Número de la operación de autoencendido en el AppOps de MIUI. */
    private const val MIUI_OP_AUTO_START = 10008

    /**
     * Estado del permiso de autoencendido de Xiaomi: null en otras marcas o
     * si el sistema no deja leerlo. No hay API pública: se consulta el AppOps
     * de MIUI por reflexión y cualquier falla cuenta como "no se sabe".
     */
    fun autostartAllowed(context: Context): Boolean? {
        if (!isXiaomi()) return null
        return try {
            val check = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java
            )
            val mode = check.invoke(
                context.getSystemService(AppOpsManager::class.java),
                MIUI_OP_AUTO_START, android.os.Process.myUid(), context.packageName
            ) as Int
            when (mode) {
                AppOpsManager.MODE_ALLOWED -> true
                AppOpsManager.MODE_IGNORED -> false
                else -> null
            }
        } catch (e: Exception) {
            android.util.Log.w("OemUtil", "No se pudo leer el permiso de autoencendido", e)
            null
        }
    }

    /**
     * Abre la lista de autoencendido de Xiaomi; si el modelo no la tiene, los
     * ajustes de la app. El permiso solo lo puede dar la persona.
     */
    fun openAutostartSettings(context: Context) {
        val opened = isXiaomi() && listOf(
            Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
            Intent().setComponent(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
            )
        ).any { open(context, it) }
        if (!opened) openAppSettings(context)
    }

    /** Ajustes de la app; si el sistema no los abre, los generales. Nunca cierra la app. */
    fun openAppSettings(context: Context) {
        val details = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)
        )
        if (!open(context, details)) open(context, Intent(Settings.ACTION_SETTINGS))
    }

    private fun open(context: Context, intent: Intent): Boolean =
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}
