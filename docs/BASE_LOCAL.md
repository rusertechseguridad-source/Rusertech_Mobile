# Base local del teléfono (Room / SQLite)

Archivo `rusertech_db` en el almacenamiento privado de la app (solo la app lo
lee). Room, versión 7 del esquema. Tres tablas, todas colas: lo que se guarda
sale al servidor por `/ingest` y se borra según la regla de cada tabla.

Las horas son milisegundos UTC (epoch). Cada fila tiene un `id` propio
(autoincremental): ordena y marca lo enviado dentro del teléfono; **no se manda
al servidor**.

## `pending_locations` — posiciones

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

Se borra: lo enviado de recorridos ya cerrados, y lo enviado de más de 7 días.
Se conserva siempre la última posición (sirve para los eventos sin GPS).

## `tracking_events` — eventos

| Columna | Tipo | Qué es |
|---|---|---|
| `id` | entero | Id interno |
| `type` | texto | Código del evento (`MOB_SOS`, `MOB_CHKPT`...; tabla de `eventID` en `CONTRATO_SERVIDOR.md`) |
| `latitude`, `longitude` | real | Dónde ocurrió |
| `timestamp` | entero | Cuándo ocurrió |
| `notes` | texto | Nota del conductor (todavía no viaja: falta el campo en `/ingest`, P-84) |
| `metadataJson` | texto | Detalle (categoría del incidente, distancia del teléfono al vehículo...); tampoco viaja todavía |
| `tripId` | texto | Viaje (versión anterior de la API) |
| `isSynced` | 0/1 | 1 = el servidor respondió 200 |
| `awaitingFix` | 0/1 | 1 = se creó sin ninguna posición; no sale hasta el primer fix |
| `plate`, `authorizationId`, `documentId`, `driverState` | texto | Igual que en posiciones |

El evento no guarda velocidad ni rumbo: al enviarlo se toman de la posición
GPS más cercana en el tiempo (hasta 60 s). Sin una cercana, no se mandan.

Se borra: lo enviado de más de 7 días (las notas y el detalle todavía no
llegan al servidor).

## `pending_attachments` — fotos de carga

| Columna | Tipo | Qué es |
|---|---|---|
| `id` | entero | Id interno |
| `localPath` | texto | Ruta del JPEG comprimido (hasta ~500 KB) |
| `type` | texto | `CARGO_START`, `CARGO_END`, `INCIDENT`, `OTHER` (eventID 16 a 19) |
| `notes` | texto | Nota de la foto (todavía no viaja, P-84) |
| `latitude`, `longitude` | real | Dónde se sacó (0,0 = sin posición; se manda la última conocida) |
| `timestamp` | entero | Cuándo se sacó |
| `tripId` | texto | Viaje (versión anterior de la API) |
| `isUploaded` | 0/1 | 1 = el servidor respondió 200 |
| `remoteUrl` | texto | URL de la foto en la API anterior (vacío con el servidor propio) |
| `plate`, `authorizationId`, `documentId` | texto | Igual que en posiciones |

Se borra: con el 200 se borra el archivo y la fila queda como "Subida" en la
lista de "Fotos de carga"; la fila se borra al cerrar el recorrido.

## Fuera de Room (DataStore)

Configuración y estado, no cola: identidad del teléfono (activación, token,
`assetID`), recorrido en curso, configuración operativa, último envío con 200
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
