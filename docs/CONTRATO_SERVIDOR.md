# Contrato con el servidor propio (app 1.3.0)

Servidor: `https://gps.rusertech.com:20779/` (`BACKEND_BASE_URL` en
`app/build.gradle.kts`). El código del servidor y la base los mantiene
Matías; este documento resume lo que la app espera. El contrato completo,
con Swagger, está en `servidor_propio/` (fuente de verdad:
`servidor_propio/openapi.yaml`). Si el servidor cambia algo, se actualiza
allá primero.

Certificado verificado el 08/12/2026: Let's Encrypt, `*.rusertech.com` y
`rusertech.com`, cadena completa, TLS 1.2 y 1.3 (sirve desde Android 8).
**Vence el 03/03/2027**: el servidor tiene que tener la renovación automática.

## Flujo

1. El operador carga al conductor en la base con un código de activación
   (UUID) y su perfil (camión o custodia), y se lo pasa al conductor.
2. La primera vez, el conductor pega el código, se saca una selfie y toca
   ACTIVAR → `POST /activate`. Se hace **una sola vez** por teléfono.
3. La app pide el token → `POST /auth`. Lo vuelve a pedir en cada apertura y
   cuando un pedido con el token da 401.
4. Menú: "Generar viaje" o "Seguimiento libre". Los dos piden el código que
   el operador da para **cada** viaje o seguimiento (métodos 14 a 16 de
   `METODOS_APP.md`). Al terminar, hace falta un código nuevo.

## `POST /activate`

```http
POST /activate
Content-Type: application/json

{
  "activationID": "0e0a0b0c-1d2e-7f30-8a41-b52c63d74e85",
  "fcmUser": "9b2f6a3e-4c1d-4e8a-9f7b-2d5c8e1a0b37",
  "selfie": "<JPEG en base64, sin saltos de línea>"
}
```

- `activationID`: el código que cargó el operador, en minúsculas.
- `fcmUser`: UUID que la app genera la primera vez que se abre y conserva
  (ID de instalación; no es Firebase). Queda asociado al conductor.
- `selfie`: JPEG de hasta 640 px de lado largo, alrededor de 100 KB como
  máximo (unos 135 KB en base64). Se toma con la cámara frontal, con una guía
  de óvalo y consejos de luz. La app busca la cara (detector de Android) y
  manda solo un óvalo alrededor de la cabeza con el resto en blanco; si no la
  encuentra, manda la foto entera.

| Respuesta | Qué hace la app |
|---|---|
| 201 con `{"assetID": 1234}` | Guarda el código (cifrado), el `assetID` y la selfie, y llama a `/auth`. Sin `assetID` sigue igual |
| 401 | "Código inválido o vencido" |
| 409 | Prueba `/auth` por si este mismo teléfono ya lo activó (respuesta perdida). Si no, "Este código ya se usó" |
| 413 | "La foto es muy pesada" |
| Otro o sin red | Mensaje y reintento a mano |

Con un 409 de este mismo teléfono (la respuesta del 201 se perdió) la app no
recibe el `assetID`. Pendiente con el servidor (P-84): que `/auth` también lo
devuelva.

Si `/activate` dio 201 pero `/auth` falla, la app queda en "Teléfono
registrado" con un botón para reintentar `/auth`: no vuelve a gastar el código.

## `POST /auth`

```http
POST /auth
Content-Type: application/json

{ "auth": "<base64(fcmUser + \":\" + activationID)>" }
```

Desde el 12/12/2026 el campo es `auth` (antes `cred`). Verificado el 08/12/2026: el texto
es `fcmUser:activationID` con dos puntos. Sin separador, en otro orden o con
el campo `credential`, responde 401.

| Respuesta | Qué hace la app |
|---|---|
| 200 con `token` | Guarda la sesión y sigue |
| 401 o 403 | El operador cambió o dio de baja el código (definido por Matías el 09/12/2026): borra el `activationID`, el `assetID` y la sesión, detiene el seguimiento y vuelve a la activación con un aviso. Conserva el `fcmUser` y la cola de Room. Con un viaje en curso o un SOS reciente sin enviar, lo posterga hasta que termine el viaje (sigue con aviso ámbar) |
| 200 sin `token` | No borra nada; sigue con lo guardado |
| Otro o sin red | Sigue con lo guardado |

Respuesta real del 08/12/2026 (el token es un JWT):

```json
{
  "usuario": "<el fcmUser>",
  "nombre": "Nombre Apellido",
  "tipo": "CH",
  "rol": "Chofer",
  "zh": "+00",
  "token": "eyJ...",
  "expires_in": 604800
}
```

`expires_in` = 7 días. La app no lo usa: pide un token nuevo en cada
apertura y cuando un pedido da 401. `tipo`, `rol` y `zh` todavía no se usan
(P-84).

Respuesta 200 que la app entiende (nombres en español o en inglés; solo
`token` es obligatorio):

```json
{
  "token": "eyJ...",
  "nombre": "Pedro Lopez",
  "id": 12345,
  "foto": "<base64 JPG, PNG o WEBP>",
  "perfil": "camion | custodia",
  "config": { "stopThresholdMinutes": 5, "intervalIdleSeconds": 25 }
}
```

- `foto`: se muestra chica arriba del menú y del seguimiento. Si no viene, se
  usa la selfie de la activación.
- `perfil`: `custodia` / `custody` → custodia; cualquier otro valor o sin el
  campo → camión. Ver `PERFILES.md`.
- `config`: los 6 parámetros de `OperationalConfig` (los mismos nombres que
  el login de 1.1.x; `heartbeatIntervalMinutes` ya no se usa: el registro es
  cada 30 s, fijo). Los intervalos de GPS tienen tope de 25 s: un valor mayor
  se toma como 25. Lo que no venga usa el default del perfil.

Los demás pedidos llevan `Authorization: Bearer <token>`.

## `POST /ingest` (posiciones, eventos y fotos)

Publicado por Matías el 10/12/2026 en `https://gps.rusertech.com:20779/docs/`.
Lista de posiciones y eventos con el Bearer: `assetID` (entero, el de `/activate`), `datetime`
(UTC, sin milisegundos), `eventID` (entero), `lat`/`lon` (5 decimales),
`speed` (km/h, entero), `course` (grados), `bat` y, solo en las fotos, `photo`
(JPEG en base64; sin foto el campo no va). Responde 200
`{"accepted": n, "elapsedMs": m}`: `accepted` cuenta solo los registros nuevos
(28/12/2026; antes era `received`).
Detalle en `servidor_propio/openapi.yaml`.

Desde el 15/12/2026 todo sale en lote: eventos y posiciones juntos, ordenados
por hora; los SOS, siempre primero y en su propio lote; cada foto después, en
su propia lista de 1 registro (un SOS nunca espera detrás de una foto). Un 403
detiene el seguimiento: solo para un acceso dado de baja. Con el 200, cada registro sale de la cola y la
imagen de la foto se borra; una copia de posiciones y eventos queda para el
mapa y las métricas hasta cerrar el recorrido o 24 h. El servidor tiene que aceptar
pedidos de al menos 1 MB (una foto pesa hasta ~700 KB en base64).

Acordado con Matías el 26/12/2026:

- **`message`** (texto): lo manda la app desde el 28/12/2026. Sin texto no va.
- **`posAge`** (entero, 0 a 255): la app ya lo guarda; lo manda cuando Matías
  confirme que el método lo acepta.
- **Un registro cada 30 s como mucho**, haya o no GPS.
- **Sin ninguna posición**, el registro va sin `lat`/`lon`. A confirmar que el
  servidor lo toma (P-88).
- Más adelante, un método *push* del servidor para casos puntuales.

### Números de `eventID` (propuestos por Rusertech el 10/12/2026)

| `eventID` | Qué es | Evento de la app |
|---|---|---|
| 0 | Posición GPS nueva | (punto de seguimiento) |
| 1 | Pedido de ayuda (SOS) | `MOB_SOS` |
| 2 | Solicitud de contacto con el operador | `MOB_COMM` |
| 3 | Checkpoint | `MOB_CHKPT` |
| 4 | Incidente | `MOB_INCIDENT` |
| 5 | Parada no declarada | `MOB_STOP` |
| 6 | Parada autorizada | `MOB_STOP_AUTH` |
| 7 | Parada sanitaria | `MOB_STOP_SANIT` |
| 8 | Destino intermedio | `MOB_WAYPOINT` |
| 9 | Reanudación del viaje | `MOB_RESUME` |
| 10 | Batería baja | `MOB_LOWBAT` |
| 11 | Latido: sigo activo sin GPS nuevo; última posición conocida, hora en que se emitió | (heartbeat) |
| 16 | Foto: inicio de carga (`photo` en base64) | foto `CARGO_START` |
| 17 | Foto: entrega de carga | foto `CARGO_END` |
| 18 | Foto: incidente | foto `INCIDENT` |
| 19 | Foto: otra | foto `OTHER` |

Reservados para custodia (todavía no los manda la app): 12 coacción, 13 sin
respuesta, 14 check-in, 15 silencio. Un número asignado no cambia nunca de
significado; uno nuevo toma el siguiente libre.

Entero, como lo define el Swagger del servidor. Matías tiene que darle a cada
número el mismo significado en el servidor.

Diferencias entre el Swagger del servidor y lo que responde (10/12/2026):

- `/auth`: desde el 12/12 el campo es `auth` (base64), en el Swagger y en
  el servidor (verificado: 200).
- `/activate`: el Swagger dice que `assetID` es texto; el servidor manda un
  número. La app acepta los dos.
- `bat`: su Swagger dice 0 a 100 (%); Gustavo y Matías confirmaron el
  12/12 que va en negativo, 0 a -100. La app manda el negativo.
- `fcmUser`: el ejemplo del Swagger es un token de Firebase Cloud Messaging;
  la app manda un UUID propio (ver abajo).

### `fcmUser`

La app manda un UUID que genera la primera vez que se abre (ID de
instalación). **No es un token de Firebase:** para tener el token real hace
falta agregar Firebase Cloud Messaging a la app (dependencia nueva y el
archivo `google-services.json` de un proyecto de Firebase de Rusertech). El
servidor acepta el UUID. Si Matías necesita mandar notificaciones push al
teléfono, hace falta el token real: decisión de Gustavo (P-84).

## Pendiente de confirmar con el servidor (P-84)

- ~~Formato y campo de `cred`~~: resuelto el 08/12 (`cred`,
  `fcmUser:activationID`).
- **Encabezado:** la app usa `Authorization: Bearer` (los apuntes dicen
  "Authentication").
- **`/auth` completo:** falta `perfil` (¿`tipo: "CH"` es chofer de camión?
  ¿qué valor tiene custodia?), el DNI o un id del conductor, patente o
  vehículo, cliente, teléfono del operador, `foto` y `config` por perfil.
  Hoy la app guarda los puntos y eventos con el DNI vacío.
- **`zh`:** ¿huso horario? La app manda las horas en UTC.
- **409:** confirmar que es "código ya usado".
- **Resto de los métodos** (código por viaje, viaje y cierre): la app ya los
  llama con rutas cortas propuestas al servidor (`code`, `code/active`,
  `code/{id}/close`, `trip`, `trip/active`, `trip/{id}/end`; todas en
  `data/remote/api/Routes.kt`). Posiciones, eventos, SOS y fotos van por
  `/ingest`. Hoy responden 404: hasta que existan, el
  teléfono llega al menú pero no puede canjear un código de viaje.
