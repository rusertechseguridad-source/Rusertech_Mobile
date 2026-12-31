# Tablas de la app (base local del teléfono)

SQLite, archivo `rusertech_db` en el almacenamiento privado de la app (solo la
app lo lee). Versión 10 del esquema, app 1.3.1, 31/12/2026.

| Tabla | Para qué | Columnas | Cuándo se borra |
|---|---|---|---|
| `events` | Cola de envío: lo que falta mandar a `/ingest` | 11 | Cada fila, con su 200 |
| `config` | Claves del teléfono, cifradas | 2 | Al dar de baja el teléfono (menos `queueOwner`) |
| `pending_locations` | Recorrido: mapa y métricas | 18 | Lo enviado, al cerrar el recorrido o a las 24 h |
| `tracking_events` | Eventos: historial | 15 | Ídem |
| `pending_attachments` | Fotos de carga: historial | 14 | Ídem |
| `held_events` | Lo que quedó sin enviar de otro cliente | 12 | Cuando el teléfono vuelve a ese cliente y pasa a `events` |

- `events` y `config` son el diseño acordado con Matías. Las demás son
  internas: el servidor no las conoce.
- **Al terminar el viaje** se borra lo ya enviado de las tres internas. `events`
  no espera al viaje: cada fila se borra con su propio 200.
- En marcha, el recorrido guarda un punto cada 5 s solo para el teléfono; a
  `events` va un registro cada 30 s.
- La versión 10 no cambia ninguna tabla: pasa lo que falta enviar a los números
  de `eventID` nuevos.
- Cada registro se guarda a la vez en `events` y en su tabla interna, en una
  sola transacción. **Lo que falta enviar no se borra nunca.**
- "Oblig." = la columna no puede quedar vacía. "Clave" = identifica la fila.
- No hay valores por defecto ni claves foráneas en la base: los completa la app.

## 1. `events` — cola de envío

| Columna | Tipo | Oblig. | Qué es | Campo en `/ingest` |
|---|---|---|---|---|
| `id` | entero | sí, clave | Autoincremental | no se manda |
| `epoch` | entero | sí | Hora UTC en **segundos** (Unix) | `datetime` (texto ISO) |
| `eventID` | entero | sí | Tipo de registro (tabla de abajo) | `eventID` |
| `posAge` | entero | no | Segundos desde la última posición, 0 a 255. 0 = posición nueva; 255 = 255 s o más, o nunca hubo. Vacío solo en filas que venían de la versión 7 | `posAge` |
| `lat` | real | no | Latitud, 5 decimales. Vacía si no había ninguna posición | `lat` |
| `lon` | real | no | Longitud, ídem | `lon` |
| `speed` | entero | no | km/h. Vacía en fotos y sin una posición nueva o si el GPS no la midió | `speed` |
| `course` | entero | no | Rumbo en grados, 0 a 359. Vacío en fotos y sin una posición nueva. No se manda si `speed` es 0 | `course` |
| `bat` | entero | no | Batería en negativo, 0 a -100 | `bat` |
| `message` | texto | no | Detalle y nota del evento o de la foto | `message` |
| `photo` | BLOB | no | JPEG crudo (hasta ~500 KB), solo en fotos | `photo` (en base64) |

El `assetID` no está en la fila: se agrega al enviar, desde `config`.

Hay una fila de posición cada 30 s mientras se hace el seguimiento, haya o no
GPS; un evento reinicia la cuenta. Con el teléfono dormido por Android puede estirarse a 1 minuto
o, sin el permiso de alarmas exactas, a unos 9.

### Valores de `eventID`

| `eventID` | Qué es | `type` en la tabla interna |
|---|---|---|
| 1 | Posición. Sin GPS nuevo repite la última conocida, con su `posAge` | (`pending_locations`) |
| 2 | SOS (pánico) | `MOB_SOS` |
| 102 | Solicitud de contacto | `MOB_COMM` |
| 103 | Checkpoint | `MOB_CHKPT` |
| 104 | Incidente | `MOB_INCIDENT` |
| 105 | Parada no declarada | `MOB_STOP` |
| 106 | Parada autorizada | `MOB_STOP_AUTH` |
| 107 | Parada sanitaria | `MOB_STOP_SANIT` |
| 108 | Destino intermedio | `MOB_WAYPOINT` |
| 109 | Reanudación | `MOB_RESUME` |
| 110 | Batería baja del teléfono | `MOB_LOWBAT` |
| 112 a 115 | Reservados para custodia | — |
| 116 | Foto: inicio de carga | `CARGO_START` |
| 117 | Foto: entrega | `CARGO_END` |
| 118 | Foto: incidente | `INCIDENT` |
| 119 | Foto: otra | `OTHER` |

Del 1 al 28, tabla CERSAT; lo propio, desde el 100 (`util/Evento.kt`).

### Ejemplo (datos inventados)

| `id` | `epoch` | `eventID` | `posAge` | `lat` | `lon` | `speed` | `course` | `bat` | `message` | `photo` |
|---|---|---|---|---|---|---|---|---|---|---|
| 101 | 1798300800 | 1 | 0 | -34.60372 | -58.38159 | 62 | 184 | -80 | | |
| 102 | 1798300830 | 1 | 30 | -34.60372 | -58.38159 | | | -80 | | |
| 103 | 1798300841 | 2 | 41 | -34.60372 | -58.38159 | 62 | 184 | -79 | | |
| 104 | 1798300900 | 116 | 12 | -34.60401 | -58.38160 | | | -79 | Precinto colocado | (JPEG) |
| 105 | 1798300930 | 1 | 255 | | | | | -79 | | |

## 2. `config` — claves del teléfono

| Columna | Tipo | Oblig. | Qué es |
|---|---|---|---|
| `name` | texto | sí, clave | Nombre del dato |
| `value` | texto | sí | El valor, **cifrado** con el Android Keystore (`queueOwner`, como huella) |

| `name` | Qué guarda | De dónde sale |
|---|---|---|
| `activationID` | Código de activación, de un solo uso | Lo carga el conductor |
| `assetID` | Número del teléfono en el servidor; va en cada registro | Respuesta de `/activate` |
| `token` | Sesión vigente (Bearer) | Respuesta de `/auth` |
| `queueOwner` | Huella (SHA-256) del `assetID` al que pertenece lo que hay en `events` | Lo calcula la app; sigue después de una baja |

## 3. `pending_locations` — posiciones

Las horas de las tres tablas internas son **milisegundos** UTC.

| Columna | Tipo | Oblig. | Qué es |
|---|---|---|---|
| `id` | entero | sí, clave | Autoincremental |
| `latitude` | real | sí | Latitud del GPS, sin redondear |
| `longitude` | real | sí | Longitud del GPS, sin redondear |
| `accuracy` | real | sí | Precisión, en metros |
| `speed` | real | sí | Velocidad en **m/s** (se manda en km/h); -1 = el GPS no la midió, no se manda |
| `heading` | real | sí | Rumbo en grados (se manda como `course`) |
| `altitude` | real | sí | Altura en metros (no se manda) |
| `battery` | entero | sí | Batería en % (se manda en negativo). Fuera de 0 a 100 = no se conoce |
| `timestamp` | entero | sí | Hora del GPS. Sin una posición nueva, la hora en que se generó |
| `tripId` | texto | no | `tripID` del viaje abierto; vacío en seguimiento libre |
| `isSynced` | 0/1 | sí | 1 = el servidor respondió 200, o el punto no se envía |
| `isHeartbeat` | 0/1 | sí | 1 = sin una posición nueva: repite la última |
| `fixAgeSeconds` | entero | no | Antigüedad de la posición al generar el registro. Vacío en los puntos que no se envían |
| `plate` | texto | no | Patente al guardar |
| `authorizationId` | texto | no | Recorrido (viaje o libre) al que pertenece |
| `documentId` | texto | no | DNI (o id) del conductor al guardar |
| `driverState` | texto | no | `en_route`, `stopped_waypoint`, `stopped_authorized` o `stopped_sanitary` |
| `queueId` | entero | no | `id` de su fila en `events`. Al confirmarse el envío esa fila se borra y este número queda sin uso. Vacío = punto que no se envía |

Índices: `isSynced` + `timestamp`; `timestamp`; `queueId`.

La última fila se conserva siempre: da la posición de los eventos sin GPS. Un
registro sin ninguna posición conocida va solo a `events`.

## 4. `tracking_events` — eventos

| Columna | Tipo | Oblig. | Qué es |
|---|---|---|---|
| `id` | entero | sí, clave | Autoincremental |
| `type` | texto | sí | Código `MOB_...` (tabla de `eventID`) |
| `latitude` | real | sí | Dónde ocurrió. 0 si `awaitingFix` = 1 |
| `longitude` | real | sí | Ídem |
| `timestamp` | entero | sí | Cuándo ocurrió |
| `notes` | texto | sí | Nota del conductor (puede ser texto vacío). Va en `events.message` |
| `metadataJson` | texto | sí | Detalle en JSON (`{}` si no hay). A `events.message` pasa la categoría, el lugar o la referencia |
| `tripId` | texto | no | `tripID` del viaje abierto; vacío en seguimiento libre |
| `isSynced` | 0/1 | sí | 1 = el servidor respondió 200 |
| `awaitingFix` | 0/1 | sí | 1 = sin ninguna posición; sale igual, sin `lat`/`lon` |
| `plate` | texto | no | Patente al guardar |
| `authorizationId` | texto | no | Recorrido al que pertenece |
| `documentId` | texto | no | DNI (o id) del conductor al guardar |
| `driverState` | texto | no | Igual que en posiciones |
| `queueId` | entero | no | `id` de su fila en `events`. Al confirmarse el envío esa fila se borra y este número queda sin uso |

Índices: `isSynced` + `timestamp`; `timestamp`; `queueId`.

La velocidad y el rumbo que van a `events` salen de la posición GPS más cercana
(hasta 60 s). Sin una cercana, no se mandan. Un SOS enviado sin ubicación se
conserva hasta mandar una posición, como mucho 24 h.

## 5. `pending_attachments` — fotos de carga

| Columna | Tipo | Oblig. | Qué es |
|---|---|---|---|
| `id` | entero | sí, clave | Autoincremental |
| `localPath` | texto | sí | Texto vacío: la imagen está en `events.photo`. Con ruta, es de una versión anterior y pasa a la cola en el primer envío |
| `type` | texto | sí | `CARGO_START`, `CARGO_END`, `INCIDENT` u `OTHER` |
| `notes` | texto | sí | Nota de la foto (puede ser texto vacío). Va en `events.message` |
| `latitude` | real | sí | Dónde se guardó. 0 y 0 = sin posición, no se manda |
| `longitude` | real | sí | Ídem |
| `timestamp` | entero | sí | Cuándo se tocó "Enviar" |
| `tripId` | texto | no | `tripID` del viaje abierto; vacío en seguimiento libre |
| `isUploaded` | 0/1 | sí | 1 = el servidor respondió 200 |
| `remoteUrl` | texto | no | Dirección de la foto en la API anterior. Vacía con el servidor propio |
| `plate` | texto | no | Patente al guardar |
| `authorizationId` | texto | no | Recorrido al que pertenece |
| `documentId` | texto | no | DNI (o id) del conductor al guardar |
| `queueId` | entero | no | `id` de su fila en `events`. Al confirmarse el envío esa fila se borra y este número queda sin uso |

Índices: `isUploaded` + `timestamp`; `queueId`.

Con el 200 se borra la imagen; el renglón queda como "Subida" hasta cerrar el
recorrido o 24 h.

## 6. `held_events` — retenidos de otro cliente

Si el teléfono se activa con otro `assetID`, lo que faltaba enviar pasa de
`events` a esta tabla y se vacían las tres internas: el cliente nuevo no lo
recibe ni lo ve. No se manda a nadie. Si el teléfono vuelve a activarse con el
`assetID` original, las filas regresan a `events` y salen.

| Columna | Tipo | Oblig. | Qué es |
|---|---|---|---|
| `id` | entero | sí, clave | El mismo que tenía en `events` |
| `epoch` | entero | sí | Igual que en `events` |
| `eventID` | entero | sí | Igual que en `events` |
| `posAge` | entero | no | Igual que en `events` |
| `lat` | real | no | Igual que en `events` |
| `lon` | real | no | Igual que en `events` |
| `speed` | entero | no | Igual que en `events` |
| `course` | entero | no | Igual que en `events` |
| `bat` | entero | no | Igual que en `events` |
| `message` | texto | no | Igual que en `events` |
| `photo` | BLOB | no | Igual que en `events` |
| `owner` | texto | sí | Huella del `assetID` que lo registró |

## Tablas que agrega el sistema

Se ven al abrir el archivo y no son de la app: `android_metadata` (idioma),
`room_master_table` (control de versión del esquema) y `sqlite_sequence`
(último `id` usado en cada tabla).

## Lo que se guarda fuera de la base

No son tablas. Datos sueltos en `files/datastore/rusertech_prefs.preferences_pb`:

| Grupo | Claves |
|---|---|
| Teléfono | `installation_id` (se manda como `fcmUser`), `has_activation`, `has_token`, `activation_revoked`, `last_foreign_position` |
| Conductor | `driver_name`, `driver_id`, `document_id`, `driver_profile` (`truck` o `custody`), `driver_photo_at` |
| Recorrido en curso | `auth_id`, `auth_plate`, `auth_type` (`trip` o `free`), `auth_profile`, `auth_trip_id`, `is_tracking`, `driver_state`, `pending_auth_close` |
| Viaje | `trip_id`, `trip_origin`, `trip_destination`, `trip_cargo`, `trip_started_at`, `pending_trip_close` |
| Configuración operativa | `op_stop_threshold_minutes`, `op_interval_moving_seconds`, `op_interval_idle_seconds`, `op_min_displacement_meters`, `op_max_accuracy_meters`, `op_auto_resume_minutes` |
| Métricas y avisos | `last_ingest_ok_at`, `data_last_raw`, `data_total`, `data_run_key`, `data_run`, `trail_cleared_at`, `late_delivery_at`, `event_sync_auth_failed`, `tracked_boot`, `notified_boot`, `reboot_cut_from`, `reboot_cut_to`, `reboot_cut_blocked` |
| De versiones anteriores | `plate`, `activation_code`, `avl_user_code`, `api_key`, `activation_request_id`, `activation_id_enc`, `asset_id_enc`, `device_token_enc` (las tres últimas pasaron a `config`) |

La foto del conductor es el archivo `files/driver_photo`.

## Cómo mirarla

Con el teléfono por USB (APK de debug):

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$dir = "$env:USERPROFILE\Desktop\Rusertech_Auditoria\evidencia\base_local"
New-Item -ItemType Directory -Force $dir
cmd /c "$adb exec-out run-as com.rusertech.mobile cat databases/rusertech_db > $dir\rusertech_db"
cmd /c "$adb exec-out run-as com.rusertech.mobile cat databases/rusertech_db-wal > $dir\rusertech_db-wal"
```

La copia lleva DNI, patente y recorrido: fuera del repo, y se borra al
terminar. Va por `cmd` porque el `>` de PowerShell 5 daña archivos binarios.

Se abre con cualquier visor de SQLite (por ejemplo DB Browser for SQLite),
con los dos archivos en la misma carpeta.
