# Rusertech Mobile 1.3.0 — métodos del servidor propio

Escrito a partir de `openapi.yaml` de esta carpeta (versión 1.3.0). Si hay diferencias, manda
`openapi.yaml`.

Servidor: `https://gps.rusertech.com:20779/` (código y base a cargo de Matías). Solo figuran
los métodos que **ya responden en producción**, verificados desde el teléfono el 08/12/2026.
Todas las llamadas mandan `X-App-Version` (versión de la app).

| # | Método de la app | HTTP | Ruta |
|---|---|---|---|
| 1 | `ActivationApi.activate` | POST | `/activate` |
| 2 | `ActivationApi.auth` | POST | `/auth` |

**Métodos que faltan en este servidor.** La app ya los llama con rutas cortas propuestas al
servidor (`code`, `code/active`, `code/{id}/close`, `point`, `points`, `trip`, `trip/active`,
`trip/{id}/end`, `photo`); hoy responden 404 (`GET /code/active` verificado el 08/12/2026).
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

**Credencial:** `cred` = base64 del texto `<fcmUser>:<activationID>`, con dos puntos. Sin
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
| `cred` | string (base64) | sí | base64 de `<fcmUser>:<activationID>`. |

**Ejemplo — Credencial del ejemplo del método 1:**

```json
{
  "cred": "OWIyZjZhM2UtNGMxZC00ZThhLTlmN2ItMmQ1YzhlMWEwYjM3OjBlMGEwYjBjLTFkMmUtN2YzMC04YTQxLWI1MmM2M2Q3NGU4NQ=="
}
```

### Salida

| Código | Significado |
|---|---|
| 200 | Token entregado (ver abajo). |
| 401 | Credencial inválida: el operador cambió o dio de baja el `activationID`, o `cred` mal armada. Sin cuerpo. |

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
  -d "{\"cred\":\"$CRED\"}"
```
