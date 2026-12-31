package com.rusertech.mobile.util

/**
 * Números de `eventID` que viajan a `/ingest`.
 *
 * - 1 a 28: tabla del protocolo CERSAT (Argentina), pasada por Matías el
 *   31/12/2026. No se cambia ni se reutiliza ningún número.
 * - 100 en adelante: eventos propios de la app que CERSAT no contempla
 *   (checkpoint, paradas, fotos...).
 *
 * 100, 101 y 111 quedan sin usar (eran posición, SOS y latido en la tabla
 * anterior); 112 a 115, reservados para custodia. El próximo libre es 120.
 *
 * Un número asignado no cambia nunca de significado: uno nuevo toma el
 * siguiente libre de su bloque. Contrato en `docs/CONTRATO_SERVIDOR.md`.
 */
object Evento {
    // ── Protocolo CERSAT ────────────────────────────────────────────────
    const val EVENTO_POSICION = 1
    const val EVENTO_PANICO = 2
    const val EVENTO_APERTURA_PUERTA_CHOFER = 3
    const val EVENTO_APERTURA_PUERTA_ACOMPANANTE = 4
    const val EVENTO_APERTURA_PUERTA_TRASERA = 5
    const val EVENTO_ANTIVANDALICO = 6
    const val EVENTO_REDUCCION_VELOCIDAD = 7
    const val EVENTO_ENCENDIDO_MOTOR = 8
    const val EVENTO_APAGADO_MOTOR = 9
    const val EVENTO_CORTE_COMBUSTIBLE = 10
    const val EVENTO_ENGANCHE = 11
    const val EVENTO_DESENGANCHE = 12
    const val EVENTO_FRENADA_BRUSCA = 13
    const val EVENTO_ACELERACION_BRUSCA = 14
    const val EVENTO_GIRO_BRUSCO = 15
    const val EVENTO_ALIMENTACION_CONECTADA = 16
    const val EVENTO_ALIMENTACION_DESCONECTADA = 17
    const val EVENTO_BATERIA_AUXILIAR_BAJA = 18
    const val EVENTO_EXCESO_VELOCIDAD = 19
    const val EVENTO_LECTURA_TEMPERATURA = 20
    const val EVENTO_TEMPERATURA_FUERA_DE_RANGO = 21
    const val EVENTO_TEMPERATURA_NORMAL = 22
    const val EVENTO_INICIO_RALENTI = 23
    const val EVENTO_FIN_RALENTI = 24
    const val EVENTO_CIERRE_PUERTA_CHOFER = 25
    const val EVENTO_CIERRE_PUERTA_ACOMPANANTE = 26
    const val EVENTO_CIERRE_PUERTA_TRASERA = 27
    const val EVENTO_DETECCION_JAMMING = 28

    // ── Propios de la app ───────────────────────────────────────────────
    const val EVENTO_SOLICITUD_CONTACTO = 102
    const val EVENTO_CHECKPOINT = 103
    const val EVENTO_INCIDENTE = 104
    const val EVENTO_PARADA_NO_DECLARADA = 105
    const val EVENTO_PARADA_AUTORIZADA = 106
    const val EVENTO_PARADA_SANITARIA = 107
    const val EVENTO_DESTINO_INTERMEDIO = 108
    const val EVENTO_REANUDACION = 109
    /** Batería del teléfono; la 18 de CERSAT es la del equipo del vehículo. */
    const val EVENTO_BATERIA_TELEFONO_BAJA = 110
    // 112 a 115: reservados para custodia (coacción, sin respuesta, check-in, silencio).
    const val EVENTO_FOTO_INICIO_CARGA = 116
    const val EVENTO_FOTO_ENTREGA_CARGA = 117
    const val EVENTO_FOTO_INCIDENTE = 118
    const val EVENTO_FOTO_OTRA = 119
}
