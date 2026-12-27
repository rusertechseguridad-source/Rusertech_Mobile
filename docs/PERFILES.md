# Perfiles del conductor (app 1.3.0)

Aceptados por Gustavo el 08/12/2026. El perfil lo carga el operador en la
base y llega en `/auth` (`perfil`). El conductor no lo elige ni lo ve. Sin
el campo, la app usa **camión**.

| | Camión / logística | Custodia física |
|---|---|---|
| Parámetros de seguimiento | Los del servidor o, si no llegan, los defaults de siempre: GPS cada 5 s en marcha y 25 s quieto, parada a los 5 min | Los del servidor o, si no llegan: GPS cada 5 s en marcha y **15 s** quieto, parada a los **3 min** |
| SOS | Vibra 300 ms y confirma en pantalla ("Guardado", con el detalle: enviando, sin señal o sin ubicación) | **Silencioso**: un "clic" corto de vibración, como el de una tecla, que el custodio siente en la mano. Nada en pantalla y sin sonido |
| Notificación del seguimiento | "Rusertech Mobile · Seguimiento activo · N km/h" | **Discreta**: título "Servicio activo" y texto "En funcionamiento", sin velocidad. Android igual muestra el nombre y el ícono de la app en la cabecera, el canal y el botón "Detener": no se puede ocultar del todo |

Notas:

- **Un registro cada 30 s como mucho**, en los dos perfiles, haya o no GPS.
  Con el teléfono quieto y la pantalla apagada (Doze), Android limita las
  alarmas: puede estirarse a 1 minuto o, sin el permiso de alarmas exactas
  (o hasta Android 11), a unos 9.
- **Batería:** el 0,66 %/h se midió antes del registro cada 30 s: hay
  que medirlo de nuevo en los dos perfiles antes de entregar (B2).
- **SOS silencioso:** la única señal es el "clic", y llega cuando el evento
  ya quedó guardado en el teléfono (decisión de Gustavo, 08/12/2026). Con el
  teléfono en un soporte, no lo va a sentir.
- **Al abrir el servicio** la notificación arranca neutra hasta leer el
  perfil; con camión pasa enseguida a la normal.
- **Cambio de perfil con el seguimiento en curso:** la notificación cambia
  al instante; los parámetros, al próximo inicio del seguimiento.

## Dónde está en el código

- Perfil guardado: `UserPreferences.driverProfile` (`"truck"` / `"custody"`).
- Defaults de custodia: `OperationalConfig.CUSTODY`; los elige
  `UserPreferences.operationalConfig` según el perfil.
- SOS silencioso: `TrackingViewModel.fireSos` y `EventsViewModel.fireSOS`
  (`UserPreferences.isCustodyProfile`).
- Notificación discreta: `TrackingService.buildNotification`.

## Pendiente

- Que el servidor mande `config` por perfil (los defaults de arriba son el
  respaldo).
- Bloque 2 (candidatos para custodia): GPS falso, SOS desde la notificación,
  avisos de manipulación, hombre muerto, conductor separado del vehículo.
