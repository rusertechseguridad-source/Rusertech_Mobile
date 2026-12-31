# Rusertech Mobile 1.3.1 — métodos del servidor propio

Escrito a partir de `openapi.yaml` de esta carpeta (versión 1.3.1). Si hay diferencias, manda
`openapi.yaml`.

Servidor: `https://gps.rusertech.com:20779/` (código y base a cargo de Matías). Solo figuran
los métodos que **ya responden en producción**, verificados desde el teléfono el 08/12/2026.
Todas las llamadas mandan `X-App-Version` (versión de la app).

| # | Método de la app | HTTP | Ruta |
|---|---|---|---|
| 1 | `ActivationApi.activate` | POST | `/activate` |
| 2 | `ActivationApi.auth` | POST | `/auth` |
| 3 | `TrackingApi.ingestPoints` | POST | `/ingest` |

**Métodos que faltan en este servidor.** Los viajes: `GET /trip` (lista), `POST /trip`
(iniciar), `GET /trip/active` y `POST /trip/{authorizationID}/close`. La app 1.3.1 ya los llama; formato
propuesto en `docs/CONTRATO_SERVIDOR.md`. Reemplazan a `/code` (31/12/2026).
Posiciones, eventos, SOS y fotos van todos por `/ingest`: no hacen falta métodos aparte.
Tabla completa en la descripción de `openapi.yaml`; pendiente en P-84 de `docs/PENDIENTES.md`.
Todas las rutas de la app están en `data/remote/api/Routes.kt`.

## 1. Activar el teléfono (código + selfie)

`POST https://gps.rusertech.com:20779/activate`

**Método Kotlin:** `ActivationApi.activate(request: ActivateRequest): Response<ResponseBody>`

**Autenticación:** Sin credencial

**Cuándo:** la primera vez, en la pantalla "Activar este teléfono": el conductor pega el código
que le dio el operador, se saca la selfie con la guía del óvalo y toca ACTIVAR. Se hace **una
sola vez** por teléfono.

**Qué hace la app antes de mandarlo:**
1. Rescata el UUID aunque venga dentro de un mensaje pegado y lo pasa a minúsculas.
2. Usa su ID de instalación (`fcmUser`), un UUID que generó la primera vez que se abrió.
3. Achica la selfie a 640 px, busca la cara y recorta un óvalo alrededor de la cabeza con el
   resto en blanco (si no la encuentra, manda la foto entera), y la comprime a ~100 KB.

**Qué hace la app con la respuesta:**

| Código | Mensaje al conductor | Efecto |
|---|---|---|
| 201 | `{"assetID": 1234}` | Guarda el código cifrado (Keystore), el `assetID` y la selfie, y llama al método 2 |
| 401 | "Código inválido o vencido" | Queda en la pantalla de activación |
| 409 | — | Llama al método 2 por si este mismo teléfono ya lo activó. Si da 200, sigue; sin señal, "Reintentá cuando haya conexión"; si no, "Este código ya se usó" |
| Sin red | "Sin conexión" | Queda en la pantalla, con el código y la selfie cargados |

Si el método 1 dio 201 pero el 2 falla, la app queda en "Teléfono registrado" con
"Reintentar" (no vuelve a gastar el código) y "Cargar otro código".

### Entrada (`application/json`)

| Campo | Tipo | Obligatorio | Descripción |
|---|---|---|---|
| `activationID` | string (UUID) | sí | Código de activación que da el operador, en minúsculas. |
| `fcmUser` | string (UUID) | sí | ID de esta instalación (no es Firebase). Queda asociado al conductor. |
| `selfie` | string (base64) | sí | JPEG de la cámara frontal, hasta 640 px y ~100 KB, sin saltos de línea. |

**Ejemplo — Activación normal:**

```json
{
  "activationID": "0e0a0b0c-1d2e-7f30-8a41-b52c63d74e85",
  "fcmUser": "9b2f6a3e-4c1d-4e8a-9f7b-2d5c8e1a0b37",
  "selfie": "/9j/4AAQSkZJRgABAQAAAQABAAD..."
}
```

### Salida

| Código | Significado |
|---|---|
| 201 | Teléfono registrado. Cuerpo `{"assetID": 1234}`. |
| 401 | Código inválido o vencido. Sin cuerpo. |
| 409 | El código ya se usó. Sin cuerpo. |

### Probar con curl

> Gasta el código: usar solo un código de prueba. Desde la PC, la selfie puede ser cualquier JPEG
> chico en base64.

```bash
curl -i -X POST https://gps.rusertech.com:20779/activate \
  -H "Content-Type: application/json" \
  -d '{"activationID":"<código>","fcmUser":"<uuid>","selfie":"<jpeg en base64>"}'
```

## 2. Pedir el token de sesión

`POST https://gps.rusertech.com:20779/auth`

**Método Kotlin:** `ActivationApi.auth(request: AuthRequest): Response<ResponseBody>`

**Autenticación:** Sin credencial

**Cuándo:** después de activar, en cada apertura de la app y cuando un pedido con el token
responde 401 (como mucho una vez por minuto, y solo si el token rechazado sigue siendo el
guardado).

**Credencial:** `auth` = base64 del texto `<fcmUser>:<activationID>`, con dos puntos. Sin
separador, en otro orden o con el campo `credential`, el servidor responde 401 (probado el
08/12/2026).

**Qué hace la app con la respuesta:**

| Código | Mensaje al conductor | Efecto |
|---|---|---|
| 200 | — | Guarda el token cifrado, el nombre y el perfil; muestra foto y nombre arriba del menú |
| 401 o 403 | Al activar: "El servidor no aceptó el ingreso con este código". Con sesión: "Tu operador cambió o dio de baja la activación de este teléfono" | Borra el `activationID`, el `assetID` y la sesión (token, nombre, foto, perfil), detiene el seguimiento y vuelve a la activación. Conserva el `fcmUser` y la cola de Room. Con un viaje en curso o un SOS reciente sin enviar, lo posterga hasta que termine el viaje (sigue con aviso ámbar) |
| 200 sin `token` | — | No borra nada; sigue con lo guardado |
| 5xx o sin red | — | Sigue con lo guardado (se trata como falta de señal) |

### Entrada (`application/json`)

| Campo | Tipo | Obligatorio | Descripción |
|---|---|---|---|
| `auth` | string (base64) | sí | base64 de `<fcmUser>:<activationID>`. |

**Ejemplo — Credencial del ejemplo del método 1:**

```json
{
  "auth": "OWIyZjZhM2UtNGMxZC00ZThhLTlmN2ItMmQ1YzhlMWEwYjM3OjBlMGEwYjBjLTFkMmUtN2YzMC04YTQxLWI1MmM2M2Q3NGU4NQ=="
}
```

### Salida

| Código | Significado |
|---|---|
| 200 | Token entregado (ver abajo). |
| 401 | Credencial inválida: el operador cambió o dio de baja el `activationID`, o `auth` mal armada. Sin cuerpo. |

**Ejemplo — Respuesta real (08/12/2026), con datos de ejemplo:**

```json
{
  "usuario": "9b2f6a3e-4c1d-4e8a-9f7b-2d5c8e1a0b37",
  "nombre": "Nombre Apellido",
  "tipo": "CH",
  "rol": "Chofer",
  "zh": "+00",
  "token": "eyJhbGciOi...",
  "expires_in": 604800
}
```

| Campo | Qué es | Uso en la app |
|---|---|---|
| `usuario` | El `fcmUser` del teléfono | No se usa |
| `nombre` | Nombre y apellido | Arriba del menú y del seguimiento |
| `tipo` | `CH` (a confirmar, P-84) | No se usa todavía |
| `rol` | `Chofer` | No se usa todavía |
| `zh` | Huso horario (a confirmar) | No se usa; la app manda horas en UTC |
| `token` | JWT de la sesión | `Authorization: Bearer` en los demás pedidos |
| `expires_in` | Segundos de vigencia (7 días) | No se usa; pide uno nuevo en cada apertura |

La app también lee, si llegan, `id`, `foto` (base64), `perfil` (`camion` o `custodia`) y
`config` (parámetros de seguimiento). Todavía no vienen.

### Probar con curl

```bash
CRED=$(printf '%s:%s' "<fcmUser>" "<activationID>" | base64 -w0)
curl -s -X POST https://gps.rusertech.com:20779/auth \
  -H "Content-Type: application/json" \
  -d "{\"auth\":\"$CRED\"}"
```

## 3. Subir posiciones, eventos y fotos

`POST https://gps.rusertech.com:20779/ingest` con `Authorization: Bearer <token>`.

**Método Kotlin:** `TrackingApi.ingestPoints(points: List<IngestPoint>): Response<IngestResponse>`.
El formato se arma en `IngestMapper` (`data/remote/api/IngestPoint.kt`): cambiar de servidor
es cambiar ese archivo.

### Entrada (`application/json`, lista de al menos 1)

```json
[
  {
    "assetID": 38,
    "datetime": "2026-12-09T23:48:55Z",
    "posAge": 0,
    "eventID": 1,
    "lat": -37.47555,
    "lon": -69.35324,
    "speed": 10,
    "course": 123,
    "bat": -65
  }
]
```

| Campo | Tipo | De dónde sale |
|---|---|---|
| `assetID` | entero | `assetID` del 201 de `/activate` (no cambia nunca) |
| `datetime` | texto | UTC, sin milisegundos. Cuándo se generó el registro; en un evento o foto, cuándo ocurrió. La hora de la posición es `datetime − posAge` |
| `posAge` | entero | Segundos desde la última posición, 0 a 255 (0 = nueva; 255 = 255 s o más, o nunca hubo) |
| `eventID` | entero | Tabla abajo |
| `lat`, `lon` | número | 5 decimales. No van si el teléfono nunca tuvo una posición (a confirmar con el servidor, P-88) |
| `speed` | entero | km/h. En un evento, la de la posición GPS más cercana (hasta 60 s); sin una cercana, no va. Tampoco sin una posición nueva o si el GPS no la midió |
| `course` | entero | 0 a 359, 0 si el GPS no da rumbo. **No va si `speed` es 0** o no va |
| `bat` | entero | % en negativo, 0 a -100; no va si no se conoce |
| `photo` | texto | Solo en fotos (116 a 119): JPEG en base64. Sin foto no se manda |
| `message` | texto | Detalle y nota del evento o la foto. Sin texto no se manda |

Con el seguimiento activo hay un registro cada 30 s, haya o no GPS; un evento reinicia la cuenta. Los envíos salen cada
5 s como mucho y por una misma conexión; el SOS no espera.

Siempre en lote: eventos y posiciones pendientes salen juntos, ordenados por hora
(hasta 500 por pedido; 25 en el primero después de una falla). Cada foto sale después en su propia
lista de 1 registro, para que un SOS no espere detrás de varios MB; los SOS
salen siempre primero, en su propio lote. Dentro del teléfono cada registro tiene un id propio para marcar o
borrar lo confirmado; no se envía.

### Números de `eventID`

| `eventID` | Qué es | Evento de la app |
|---|---|---|
| 1 | Posición | (registro cada 30 s) |
| 2 | Pánico (SOS) | `MOB_SOS` |
| 3 a 28 | Resto de la tabla CERSAT (puertas, motor, enganche, etc.): definidos en la app, todavía no los manda | — |
| 102 | Solicitud de contacto con el operador | `MOB_COMM` |
| 103 | Checkpoint | `MOB_CHKPT` |
| 104 | Incidente | `MOB_INCIDENT` |
| 105 | Parada no declarada | `MOB_STOP` |
| 106 | Parada autorizada | `MOB_STOP_AUTH` |
| 107 | Parada sanitaria | `MOB_STOP_SANIT` |
| 108 | Destino intermedio | `MOB_WAYPOINT` |
| 109 | Reanudación del viaje | `MOB_RESUME` |
| 110 | Batería baja del teléfono | `MOB_LOWBAT` |
| 116 | Foto: inicio de carga (`photo` en base64) | foto `CARGO_START` |
| 117 | Foto: entrega de carga | foto `CARGO_END` |
| 118 | Foto: incidente | foto `INCIDENT` |
| 119 | Foto: otra | foto `OTHER` |

Del 1 al 28 es la tabla del protocolo CERSAT que pasó Matías el 31/12/2026. Lo
que CERSAT no contempla va desde el 100: el número anterior más 100. Reservados
para custodia: 112 coacción, 113 sin respuesta, 114 check-in, 115 silencio. El
latido (11) no existe más: un registro sin GPS nuevo es una posición (1) con su
`posAge` real. Lo cargado en el servidor hasta el 31/12 tiene los números
anteriores. En el código: `util/Evento.kt`.

### Salida

- **200** `{"accepted": n, "elapsedMs": m}`: los registros salen de la cola. El teléfono conserva una copia para el
  mapa y las métricas hasta cerrar el recorrido o 24 h. `accepted` cuenta solo los
  nuevos: 0 es un repetido que el servidor ya tenía (mismo `assetID`, `datetime` y `eventID`)
  o un registro mal formado, que se pierde. En una foto se borra
  la imagen (sigue en la lista como "Subida").
- **400, 413, 422 o 500**: no tomado (un registro mal formado no da 400: da 200 sin sumar en `accepted`, y se borra). El lote se parte a la mitad hasta aislar el registro que
  falla; el resto sale. Los rechazados **se conservan** y se prueban a los 10 minutos, después el
  doble, hasta 6 h (un SOS, al minuto y hasta 10 min).
- Mientras quede algo pendiente, la app lo manda cada 5 s, si hay red. Timeout, corte o
  servidor caído: espera 15 s.
- Una foto que falla (413 por tamaño, 5xx, timeout) espera 1 min, después el doble, hasta 1 h.
- **401**: la app pide un token nuevo.
- **403**: acceso dado de baja; la app detiene el seguimiento. No usarlo para otro error.
- Otro código o sin red: se reintenta.

Sin `assetID` guardado (por ejemplo, teléfono activado por un 409 que no lo recibió), no se
manda nada: la app lo avisa y pide un código nuevo; los registros esperan en la cola.
