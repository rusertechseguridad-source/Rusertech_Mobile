# Base local del teléfono (Room / SQLite)

Archivo `rusertech_db` en el almacenamiento privado de la app (solo la app lo
lee). Room, versión 8 del esquema (26/12/2026, diseño acordado con Matías).

| Tabla | Para qué | Cuándo se borra |
|---|---|---|
| `events` | Cola de envío: un registro por fila, como sale por `/ingest` | Cada fila, con su 200 |
| `config` | Datos y constantes de la app | Al dar de baja el teléfono |
| `pending_locations`, `tracking_events`, `pending_attachments` | Internas: mapa, métricas e historial | Lo enviado, al cerrar el recorrido o a las 24 h |

Cada registro se guarda a la vez en `events` y en su tabla interna (una sola
transacción). Lo que falta enviar no se borra nunca.

## `events` — cola de envío

| Columna | Tipo | Qué es |
|---|---|---|
| `id` | entero | Autoincremental. No se manda al servidor |
| `epoch` | entero | Hora UTC en **segundos** (Unix). Se manda como `datetime` |
| `eventID` | entero | Tabla de `CONTRATO_SERVIDOR.md` (0 posición, 1 SOS, 11 latido, 16 a 19 fotos...) |
| `posAge` | entero | Segundos desde la última posición, 0 a 255. 0 = posición nueva; 255 = 255 s o más, o nunca hubo |
| `lat`, `lon` | real | 5 decimales; vacías si el teléfono nunca tuvo una posición |
| `speed` | entero | km/h |
| `course` | entero | Grados, 0 a 359 |
| `bat` | entero | Batería en negativo, 0 a -100 |
| `message` | texto | Detalle y nota del evento o de la foto |
| `photo` | BLOB | JPEG crudo (hasta ~500 KB); a base64 solo al enviarlo |

`posAge` y `message` se guardan, pero **todavía no viajan**: se activan cuando
`/ingest` los acepte (`IngestMapper.SEND_POS_AGE_AND_MESSAGE`).

Nunca pasan más de 30 s sin una fila nueva mientras se hace el seguimiento,
haya o no GPS. Con el teléfono dormido por Android puede estirarse a 1 minuto
o, sin el permiso de alarmas exactas, a unos 9.

## `config` — datos de la app

| Columna | Tipo | Qué es |
|---|---|---|
| `name` | texto | `activationID`, `assetID`, `token` |
| `value` | texto | El valor, **cifrado** con el Android Keystore |

## Tablas internas

Las horas son milisegundos UTC. `queueId` es el `id` de su fila en `events`.

### `pending_locations` — posiciones

| Columna | Tipo | Qué es |
|---|---|---|
| `id` | entero | Id interno |
| `latitude`, `longitude` | real | Posición GPS |
| `accuracy` | real | Precisión del fix, en metros |
| `speed` | real | Velocidad en m/s (se manda en km/h) |
| `heading` | real | Rumbo en grados (se manda como `course`) |
| `altitude` | real | Altura en metros (no se manda) |
| `battery` | entero | Batería en % al guardar el punto (se manda en negativo) |
| `timestamp` | entero | Hora del fix GPS (en un latido, la hora en que se emitió) |
| `tripId` | texto | Viaje (versión anterior de la API) |
| `isSynced` | 0/1 | 1 = el servidor respondió 200 |
| `isHeartbeat` | 0/1 | 1 = latido de presencia (eventID 11), con la última posición conocida |
| `fixAgeSeconds` | entero | En un latido: antigüedad del fix que reutiliza |
| `plate` | texto | Patente vigente al guardar |
| `authorizationId` | texto | Recorrido (código por viaje o libre) al que pertenece |
| `documentId` | texto | DNI del conductor al guardar |
| `driverState` | texto | Estado declarado (en viaje, descanso...) |

Se conserva siempre la última posición (sirve para los eventos sin GPS).

### `tracking_events` — eventos

| Columna | Tipo | Qué es |
|---|---|---|
| `id` | entero | Id interno |
| `type` | texto | Código del evento (`MOB_SOS`, `MOB_CHKPT`...; tabla de `eventID` en `CONTRATO_SERVIDOR.md`) |
| `latitude`, `longitude` | real | Dónde ocurrió |
| `timestamp` | entero | Cuándo ocurrió |
| `notes` | texto | Nota del conductor (va en `events.message`) |
| `metadataJson` | texto | Detalle; a `events.message` pasa la categoría o el lugar |
| `tripId` | texto | Viaje (versión anterior de la API) |
| `isSynced` | 0/1 | 1 = el servidor respondió 200 |
| `awaitingFix` | 0/1 | 1 = se creó sin ninguna posición; sale igual, sin `lat`/`lon` |
| `plate`, `authorizationId`, `documentId`, `driverState` | texto | Igual que en posiciones |

La velocidad y el rumbo del evento salen de la última posición GPS (hasta 60 s
antes) al guardarlo. Sin una cercana, no se mandan.

### `pending_attachments` — fotos de carga

| Columna | Tipo | Qué es |
|---|---|---|
| `id` | entero | Id interno |
| `localPath` | texto | Vacío: la imagen está en `events.photo` (con ruta, es de una versión anterior y pasa a la cola en el primer envío) |
| `type` | texto | `CARGO_START`, `CARGO_END`, `INCIDENT`, `OTHER` (eventID 16 a 19) |
| `notes` | texto | Nota de la foto (va en `events.message`) |
| `latitude`, `longitude` | real | Dónde se sacó (0,0 = sin posición, no se manda) |
| `timestamp` | entero | Cuándo se sacó |
| `tripId` | texto | Viaje (versión anterior de la API) |
| `isUploaded` | 0/1 | 1 = el servidor respondió 200 |
| `remoteUrl` | texto | URL de la foto en la API anterior (vacío con el servidor propio) |
| `plate`, `authorizationId`, `documentId` | texto | Igual que en posiciones |

Con el 200 se borra la imagen; el renglón queda como "Subida" en "Fotos de
carga" hasta cerrar el recorrido o 24 h.

## Fuera de Room (DataStore)

Estado de la app, no cola: conductor, recorrido en curso, configuración operativa, último envío con 200
y el medidor de datos. Está en `UserPreferences.kt`.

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
