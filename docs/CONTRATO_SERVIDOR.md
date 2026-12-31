# Contrato con el servidor propio (app 1.3.1)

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
4. Bandeja "Mis viajes": el que el administrador autorizó se inicia con un
   botón; los programados se ven en gris (`/trip`, más abajo).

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
- **`posAge`** (entero, 0 a 255): lo manda la app desde el 28/12/2026.
- **Un registro cada 30 s**, ni antes ni después, haya o no GPS (31/12/2026,
  timer TGEN). `datetime` = hora en que se genera; `datetime − posAge` = hora de la
  posición. Fuera de ese ritmo salen solo los eventos (que reinician la cuenta),
  la primera posición del seguimiento y la primera después de un SOS que salió
  sin una posición actual.
- **Un envío cada 5 s** como mucho (31/12/2026, timer TDESP), si hay algo
  pendiente. El SOS no espera.
- **Una sola conexión** para todos los pedidos: la app la reutiliza mientras el
  servidor la deje abierta. El servidor tiene que mantenerla más de 60 s sin
  uso (keep-alive); si la corta antes, cada envío abre una nueva y gasta varios
  KB de más.
- **`course`** no va si `speed` es 0 (31/12/2026).
- **`speed`** no va si el GPS no la midió, aunque la posición sea nueva: no es lo
  mismo que estar detenido (31/12/2026).
- El orden de los campos es solo para leerlo mejor: el servidor no tiene que
  depender de él.
- **`posAge`** va delante de `eventID` (31/12/2026).
- **Sin ninguna posición**, el registro va sin `lat`/`lon`. A confirmar que el
  servidor lo toma (P-88).
- Más adelante, un método *push* del servidor para casos puntuales.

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

**El cambio de números va coordinado:** en la tabla anterior 1 era SOS y 2 era
contacto. El servidor pasa a la tabla nueva antes de instalar la 1.3.1 (o mira el
encabezado `X-App-Version`, que la app manda en cada pedido), y ningún teléfono
queda con la 1.3.0. Tiene que aceptar los números 102 a 119 y los registros sin
`lat`/`lon`: uno que tome por mal formado responde 200 y la app lo borra.

Entero, como lo define el Swagger del servidor. Matías tiene que darle a cada
número el mismo significado en el servidor.

Diferencias entre el Swagger del servidor y lo que responde (10/12/2026):

- `/auth`: desde el 12/12 el campo es `auth` (base64), en el Swagger y en
  el servidor (verificado: 200).
- `/activate`: el Swagger dice que `assetID` es texto; el servidor manda un
  número. La app acepta los dos.
- `bat`: su Swagger dice 0 a 100 (%); Gustavo y Matías confirmaron el
  12/12 que va en negativo, 0 a -100 (con la batería agotada va 0: es válido). La app manda el negativo.
- `fcmUser`: el ejemplo del Swagger es un token de Firebase Cloud Messaging;
  la app manda un UUID propio (ver abajo).

### `fcmUser`

La app manda un UUID que genera la primera vez que se abre (ID de
instalación). **No es un token de Firebase:** para tener el token real hace
falta agregar Firebase Cloud Messaging a la app (dependencia nueva y el
archivo `google-services.json` de un proyecto de Firebase de Rusertech). El
servidor acepta el UUID. Si Matías necesita mandar notificaciones push al
teléfono, hace falta el token real: decisión de Gustavo (P-84).

## Viajes: `/trip` (propuesto, el servidor todavía no lo tiene)

Reemplaza a `/code` (31/12/2026): nadie escribe un código. El servidor le asigna
los viajes al teléfono y el administrador autoriza cuál se puede iniciar. La app
muestra la bandeja y la actualiza cada 30 s mientras la pantalla está abierta.
Todos con el Bearer.

**`GET /trip`**: los viajes de este teléfono. Sin viajes, `[]` (no `null`).

```json
[
  {
    "tripID": "123",
    "operationType": "trip",
    "enabled": true,
    "plate": "AB123CD",
    "origin": "Rosario",
    "destination": "Córdoba",
    "scheduledAt": "2027-01-05T11:00:00Z"
  }
]
```

- `tripID`: obligatorio, texto o número. `enabled`: `true` = autorizado, se puede
  iniciar; cualquier otra cosa, en gris. El resto puede faltar o ser `null`.
- `operationType`: `trip` o `free` (seguimiento libre).
- `scheduledAt`: ISO 8601 con `Z` o con huso (`+00:00`).
- El viaje ya iniciado sigue en la lista, con `enabled: true`, hasta que se cierre.

**`POST /trip`** con `{"tripID": "123"}` (siempre texto): lo inicia.

```json
{
  "authorizationID": "987",
  "operationType": "trip",
  "plate": "AB123CD",
  "tripID": "123"
}
```

- `authorizationID` es obligatorio: número o texto, solo letras, números, `-` y
  `_`, hasta 64. Puede ser el mismo número que `tripID`. Mandar también
  `operationType` y `tripID`, acá y en `/trip/active`: sin ellos, al reabrir la app
  el viaje queda sin origen ni destino. El resto puede faltar;
  `config` (parámetros de seguimiento) es opcional. El perfil (camión o custodia)
  es el de `/auth`.
- **Puede llegar repetido** (se perdió la respuesta y la app reintenta): si ese
  viaje ya está abierto en este teléfono, responder lo mismo otra vez, con 200.
- Si el teléfono tiene abierto **otro** viaje: 409 con
  `{"reason": "open_authorization", "authorization": {…}}` y los datos de ese
  viaje, en el formato de arriba. La app sigue con ese y le avisa al conductor.
- 404, 409 o 423 con `{"message": "..."}`: no se puede iniciar. El texto lo lee el
  conductor: una línea, hasta 160 caracteres, sin detalles técnicos.

**`GET /trip/active`**: el viaje abierto en este teléfono, con el mismo formato y
los mismos ids, o el literal `null` si no hay ninguno. **Con `null` la app cierra
el que tenga:** así el operador termina un viaje a distancia, y por eso no puede
salir `null` por error.

**`POST /trip/{authorizationID}/close`** con `{"closedAt": "2027-01-05T18:00:00Z"}`:
lo cierra. La app mira solo el código, no el cuerpo:

| Código | Qué hace la app |
|---|---|
| 200, 409 | Cerrado (409 = ya lo estaba) |
| 404 | No existe: lo da por cerrado. Mandarlo con `{"error": "not_found"}` |
| 422 | Lo descarta |
| Otro | Lo reintenta; mientras tanto no deja iniciar otro viaje |

**Los cuatro métodos se publican juntos.** Si está la lista y falta el cierre, el
404 de la ruta inexistente se toma como viaje cerrado y en el servidor queda
abierto.

El cierre puede llegar antes que los últimos registros: el servidor los asigna al
viaje por su `datetime`, no por el orden en que llegan.

En el servidor los cuatro caen en `public.trip`: se distinguen por `HTTP_METHOD`
y por el `id` de la ruta (`active` en el tercero). En todos, el viaje tiene que
ser del teléfono del token; si es de otro, 404. Un 401 o un 403 acá no corta el
seguimiento: la app consulta `/auth`. **Para dar de baja un teléfono con un viaje
abierto, `/ingest` tiene que responder 403 desde el pedido siguiente**, aunque el
token no haya vencido: es lo que detiene el seguimiento.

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
- **Viajes:** que implemente `/trip` como está arriba, o avise qué cambia. Hasta
  entonces la bandeja muestra que no se pudo leer la lista. Las rutas de la app
  están todas en `data/remote/api/Routes.kt`.

Confirmado por Matías el 31/12/2026: `message` llega bien; el servidor reconoce
un repetido por `assetID` + `datetime` + `eventID`; un registro mal formado
responde 200 con `accepted: 0` y la app lo borra (más adelante el servidor va a
informar esos errores).
