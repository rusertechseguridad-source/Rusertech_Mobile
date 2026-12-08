# Tecnología

## Servidor

- `https://gps.rusertech.com:20779/`, a cargo de Matías (código y base). Responde con el
  encabezado `Server: Armis`.
- HTTPS con certificado Let's Encrypt para `*.rusertech.com` y `rusertech.com`, cadena
  completa, TLS 1.2 y 1.3. **Vence el 03/03/2027**: el servidor tiene que renovarlo solo.
- CORS abierto (`Access-Control-Allow-Origin: *`): el "Try it out" de Swagger funciona desde el
  navegador.
- Token: JWT con 7 días de vigencia (`expires_in`).

## La app frente al servidor

La app no depende de este servidor en particular. Para cambiar de servidor o de base:

| Qué cambia | Dónde | Qué no se toca |
|---|---|---|
| URL base | `BACKEND_BASE_URL` en `app/build.gradle.kts` (debug y release) | Pantallas |
| Rutas y verbos | Interfaces Retrofit de `data/remote/api/` (`ActivationApi`, `TripAuthorizationApi`, `TrackingApi`, `TripApi`, `AttachmentApi`) | Room y la cola offline |
| Lectura de respuestas | Adaptadores tolerantes (`ServerSession.parse`: nombres en español o inglés, campos que faltan) | El servicio de seguimiento |
| Credencial | `AuthInterceptor` (Bearer) y `ServerSession.credential` | — |

Después del cambio: APK nuevo y su copia en `versiones/`.

Stack de la app: `docs/TECNOLOGIA.md` (Kotlin, Compose, Hilt, Room, DataStore, WorkManager,
FusedLocationProvider, foreground service, osmdroid).
