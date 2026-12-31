# CLAUDE.md — Rusertech Mobile (app Android)

Contexto para Claude Code. Leelo completo antes de tocar nada.

## Cómo trabajar con Gustavo (OBLIGATORIO)

- Respondé siempre en español, claro y sin jerga. Código en Kotlin,
  comentarios en español.
- **En cada paso, el comando exacto para copiar y pegar** (PowerShell en
  Windows), dónde correrlo y qué tiene que ver si salió bien.
- Antes de un cambio, decí qué vas a tocar y por qué. Después, cómo
  verificarlo en el teléfono.
- Commits: vos proponés el mensaje y lo ejecutás solo si Gustavo dice que sí.
  Nunca `push --force`, nunca reescribir historia, nunca `git add .` ni `-A`.
  Todo commit termina con la línea
  `Rusertech® by Gustavo D. Gómez y equipo agente dev` y **sin**
  `Co-Authored-By`.
- Declarar siempre qué NO pudiste verificar.

## Qué es

App Android de tracking GPS para conductores (logística y custodia, LATAM).
Identificación por DNI + patente + código de activación, sin login
tradicional. Offline-first. Backend: repo hermano `..\Rusertech_Mobile_API`
(Next.js en Vercel) contra la base del SaaS.

- Repo: `https://github.com/rusertechseguridad-source/Rusertech_Mobile` (rama `main`)
- applicationId: `com.rusertech.mobile` · minSdk 26 · targetSdk 36 · versión 1.3.1 (8)
- Backend: `BACKEND_BASE_URL = https://rusertechmobileapi.vercel.app/`
  (buildConfigField en `app/build.gradle.kts`)
- Teléfono de pruebas: Redmi Note 8 (`ginkgo`, serie `15ee0514`), Android 11, MIUI.

## Documentación

| Archivo | Qué tiene |
|---|---|
| `docs/README.md` | Índice |
| `docs/DECISIONES.md` | Decisiones de producto vigentes y limitaciones conocidas (H2, H3, H4) |
| `docs/openapi.yaml`, `docs/METODOS_APP.md`, `docs/referencia_api.html` | Contrato de la Mobile API (copia; **la fuente de verdad es el repo de la API**) |
| `docs/BASE_DE_DATOS.md` | Las tablas del flujo mobile |
| `docs/TECNOLOGIA.md` | Stack, librerías, arquitectura |
| `docs/marca/` | Logos |

Evidencia y reportes del auditor: `Desktop\Rusertech_Auditoria\` (fuera del repo).

## Estado (08/12/2026)

- **1.3.0 (7), rama `v1.3.0`:** apunta al servidor propio
  `https://gps.rusertech.com:20779/` (Matías). Activación de una sola vez con
  código (UUID) + selfie (`/activate`) y token por `/auth`
  (`cred = base64("fcmUser:activationID")`, Bearer en el resto). Menú viaje o
  libre, los dos con código por viaje. Perfiles camión y custodia
  (`docs/PERFILES.md`). Contrato en `docs/CONTRATO_SERVIDOR.md`; lo que falta
  del servidor en P-84 y P-85. APKs compilados en `versiones/`. Probado en el
  Redmi: activación y `/auth`. Sin probar: el recorte de la cara, el SOS de
  custodia y todo lo de viaje (el servidor todavía no tiene esos métodos).
  Reporte `2026-12-08_app_1.3.0.md`.

- **Room v8 (26/12/2026, rama `v1.3.0`):** cola `events` (diseño de Matías,
  se vacía con el 200), `config` con las credenciales cifradas y las tres
  tablas internas para mapa y métricas (24 h o cierre). Registro cada 30 s como
  mucho, haya o no GPS; sin posición sale sin `lat`/`lon`. Tablas en
  `docs/BASE_LOCAL.md`, reglas en `docs/DECISIONES.md`, a confirmar con Matías
  en P-88. Tres rondas de auditoría sin ❌ abiertos y 129 tests. Sin probar en
  el teléfono: antes de instalar, copiar la base y `files/datastore/`, y usar
  `install -r` (el código de activación es de un solo uso). Reporte
  `2026-12-26_room_v8_cola.md`, con la lista de pruebas.

- **Room v9 (27/12/2026):** `held_events` retiene lo que quedó sin enviar
  cuando el teléfono se activa con otro `assetID`; no se le manda al cliente
  nuevo. Regla en `docs/DECISIONES.md`, a confirmar con Matías en P-89.
  Reporte `2026-12-27_cambio_de_cliente.md`.

- **Prueba en el Redmi (28/12/2026):** activación, registro cada 30 s, SOS,
  fotos y retomar solo tras una caída, bien. Un 200 de `/ingest` siempre
  limpia la cola; `accepted: 0` es un repetido. `message` y `posAge` ya viajan. Reporte `2026-12-28_prueba_redmi_ingest.md`, con lo
  que falta probar (Doze largo, batería, viaje con código).
  Recorrido real el 29/12: 14 km, 370 puntos y 11 eventos sin huecos ni
  repetidos; falta cotejar los 381 registros con el servidor.
  Sin red y sin GPS, bien. Reinicio: retoma sola solo con el permiso
  «Autoencendido en segundo plano» de MIUI (P-93).

- **Aviso de reinicio y posición vieja (29/12/2026):** la app lee ese permiso,
  lo pide y abre la lista; tras un reinicio que cortó el seguimiento avisa de
  qué hora a qué hora; con más de 1 min sin posición el tablero pasa a ámbar.
  APK instalado en el Redmi `292C8D9F…`, 161 tests. Falta ver los avisos en el
  teléfono (permiso apagado y un reinicio). Reporte
  `2026-12-29_autoencendido_y_gps_viejo.md`.

- **1.3.1 (8), Room v10 (31/12/2026, pedidos de Matías):** `eventID` según la
  tabla CERSAT (`util/Evento.kt`; los propios, desde 100), registro cada 30 s
  justos (TGEN) y envío cada 5 s (TDESP), con las dos cuentas en chico en la
  pantalla; `posAge` antes de `eventID`; sin `course` si `speed` es 0; bandeja de
  viajes por `/trip` en lugar del código (el servidor todavía no lo tiene: se
  prueba con el seguimiento de prueba, solo debug). Todos los pedidos reutilizan
  una conexión (P-97). **Antes de instalar, P-98:** Matías pasa a la tabla nueva.
  Sin probar en el teléfono. Reporte `2026-12-31_timers_cersat_viajes.md`.

- 1.2.0 (6), `87cc68d`, en `origin/main`: activación por teléfono (F4) y
  código por viaje (F5), Room v7. Probado en el Redmi de punta a punta
  (activación, canje, viaje, puntos, migración 6→7 y cierre). APK de debug
  instalado: SHA-256 `B783FBAC…478033FF`. Reporte
  `2026-12-08_app_1.2.0_F4_F5.md`. Sin verificar: el teclado en Activación y
  Generar Viaje, el código libre, el 403 con "Volver a activar" y el cierre
  sin red.

- A1/A2 (1.1.1) y los arreglos del SOS (`dcc4fc8`: el SOS sin enviar sale
  apenas vuelve la red, "En cola" persistente, pantalla encendida con tope
  mientras espera el GPS) están en `origin/main`.
- 1.1.3 (5), `9998d1b`: versión visible en la pantalla de ingreso y P-34
  mitigado (aviso de inicio automático con eventos sin enviar, "salió con
  demora" al abrir tras un cierre del sistema, envío urgente al abrir la
  app). Regla en `docs/DECISIONES.md` (botón de pánico).
  Auditorías en `Rusertech_Auditoria\auditorias\` (A1, APK 1.1.1, F1,
  `2026-12-07_fixes_sos.md`, `2026-12-07_P34_version.md`) y estado en
  `Rusertech_Auditoria\ESTADO_PARA_AUDITOR_EXTERNO.md`.
- APK 1.1.3 (5) de debug instalado en el Redmi: SHA-256
  `F8DE317F…7D76CF4` (copia en `Rusertech_Auditoria\evidencia\`). Abre en
  la pantalla de ingreso con la versión a la vista. Login, seguimiento, SOS y
  el aviso de P-34 **no** se probaron. No hay `keystore.properties`: no hay
  release firmada.
- Rumbo decidido: API, base, fotos y correo pasan a un servidor físico propio
  (sin Vercel ni Supabase). Ver `docs/SERVIDOR_PROPIO.md` del repo de la API;
  para la app solo cambia `BACKEND_BASE_URL` (HTTPS) y un APK nuevo.

## Próximo, en orden

1. Auditoría con los agentes de H3 y de la mitigación de P-34 (incluye los
   cambios posteriores a la ronda 3, `2026-12-07_P34_version.md`).
2. Campo T1–T6 (planilla en `Rusertech_Auditoria\PLANILLA_CAMPO_T1_T6.md`)
   con el APK auditado, sumando un caso H3: parada sin declarar, el conductor
   se aleja caminando más de 50 m → tiene que salir `MOB_STOP` con
   `phone_distance_m`, `vehicle_lat` y `vehicle_lon` en Meta. Si T1 da un `MOB_RESUME`
   con `criterio: "tiempo"`, o T3 reanuda antes de llegar, frenar y avisar al
   auditor.
3. Cotejo en la base (solo SELECT) de los `MOB_RESUME` y `MOB_STOP` del viaje,
   y la hora GPS de los puntos con el vehículo en marcha.
4. Doze (B1) y batería (B2) con el build actual: nunca se probaron.
5. Reanudar después de reiniciar el teléfono (C1) y release firmada
   (`keystore.properties`) contra producción: nunca verificados.
6. Mapa con un recorrido real, nunca visto en pantalla: trazo sin
   ondulaciones y huecos rectos; las flechas marcan el sentido de marcha (si
   apuntan al revés, quitar el signo `-` en `arrow.rotation`, `MapScreen.kt`).
   Resto del protocolo VERIFY en `Rusertech_Auditoria\PROTOCOLO_FASE3.md`.
7. Esquema v2 (propuesto, sin aplicar; `docs/ESQUEMA_PROPUESTO.md` de la
   API): perfil camión/custodia por código de activación, mensajes del
   operador (polling en la sincronización), correo por cliente, hombre
   muerto. El PIN de coacción vive en el teléfono (sin tabla). Lo aprueba
   Gustavo antes de tocar la base.
8. Bloque 2 (custodia) y Bloque 3 (parámetros por conductor, requiere
   backend y esquema nuevo): se ven después. Candidatos del Bloque 2: GPS
   falso, SOS desde la notificación o un tile, alertas de manipulación (GPS
   apagado, permiso revocado, modo avión), check-in "hombre muerto" y
   "conductor separado del vehículo" (alejarse caminando de un vehículo
   detenido).

El SaaS web no está activo: hoy se prueba solo la parte mobile y los avisos
al operador son los emails de la API.

Cada código `MOB_` nuevo se agrega también a `EVENT_LABEL_BY_CODE` en
`src/lib/config.ts` de la API.

## Auditoría

- Todo cambio en `service/` (`TrackingService`, `LocationManager`,
  `MotionWindow`) pasa por los agentes auditores ANTES del push; el diff va a
  `Rusertech_Auditoria\`.
- Antes de cada commit de código se corre un agente auditor de solo lectura
  (diff + código + Room + base con SELECT); su informe acompaña al diff.

## Auditoría continua

Desde el 07/12/2026 rige `Desktop\Rusertech_Auditoria\PROMPT_AGENTE_AUDITORIA_CONTINUA.md`.
En corto:

- Cada cambio: implementar → `testDebugUnitTest assembleDebug` → auditores
  (`.claude/agents/auditor-*`, en paralelo, según los archivos tocados) →
  resolver → reauditar (máximo 3 rondas) → commit y push.
- ❌ se corrige siempre; ⚠️ se corrige o lo acepta Gustavo en
  `docs/DECISIONES.md`; 🟡 va a `docs/PENDIENTES.md` (misma lista en los dos
  repos).
- Reporte por cambio en `Rusertech_Auditoria\auditorias\AAAA-MM-DD_<tema>.md`
  (con el anexo de cada auditor) y `ESTADO_PARA_AUDITOR_EXTERNO.md` al día. El
  commit cita el reporte.
- **Desde el 08/12/2026 no hay auditor externo** (decisión de Gustavo): el
  único auditor es Claude con los agentes `auditor-*`. Sin ❌ abiertos, se
  pushea con el sí de Gustavo.
- Los que eran gates del auditor externo ahora los decide Gustavo, de forma
  explícita y después de la auditoría de los agentes: SQL a aplicar, F3/F4/F5
  y la rotación de claves de F7, el primer APK a un cliente, cambios de
  toolchain o dependencias, aceptar un ⚠️ de seguridad o de pérdida de datos,
  y la mudanza al servidor propio.

## Comandos (PowerShell, desde la carpeta del repo)

```powershell
cd C:\Users\gustavogomez\Desktop\Rusertech_Mobile

# Estado del repo
git status
git log --oneline -10

# JAVA_HOME: no hay java en PATH; se usa el JDK de Android Studio.
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"

# Compilar APK de debug → app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat assembleDebug

# Instalar en el teléfono por USB (depuración USB activada)
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb devices
& $adb install -r app\build\outputs\apk\debug\app-debug.apk

# Logs de la app (Ctrl+C para cortar)
& $adb logcat -c
& $adb logcat *:W TrackingService:D LocationManager:D MapViewModel:D UserRepository:D

# Limpiar si Gradle se pone raro
.\gradlew.bat clean assembleDebug

# Release firmada (requiere keystore.properties, NO versionado — ver keystore.properties.example)
.\gradlew.bat assembleRelease
```

Si `adb` no aparece en esa ruta, la del SDK está en `local.properties`
(`sdk.dir`), subcarpeta `platform-tools`.

### Probar desde la PC con el teléfono por USB

- Captura: `adb shell screencap -p /sdcard/x.png` + `adb pull`.
- Toques: `adb shell input tap X Y` en píxeles del Redmi (1080×2340);
  verificar cada toque con una captura. `uiautomator dump` falla en MIUI.
- Abrir la app: `adb shell monkey -p com.rusertech.mobile -c android.intent.category.LAUNCHER 1`.
- Copiar Room: `adb exec-out run-as com.rusertech.mobile cat databases/rusertech_db`
  (+ `-wal` y `-shm`). Los puntos están en `pending_locations`.
- El PIN del teléfono es de Gustavo: si está bloqueado, se le pide.

## Gates complementarios

`verify_app.py` y `audit_xml.py` venían en `_COWORK_ENTREGA\` del ZIP de
cada tanda y **no están en el repo**. Si aparece
`Rusertech_Mobile_TANDA9.zip` en Descargas, copiarlos a la raíz y
commitearlos; se corren con `python verify_app.py` y `python audit_xml.py`.
La verificación primaria es `assembleDebug` + prueba en el Redmi.

## Reglas del proyecto (aprendidas en campo — no romperlas)

**Toolchain CONGELADO**: Kotlin 1.9.24, AGP 8.9.1, Gradle 8.11.1,
compileSdk/targetSdk 36, Compose compiler ext 1.5.14, Compose BOM
2025.02.00 (techo sin Kotlin 2.x). No actualizar nada sin que Gustavo lo pida.

Stack decidido: Kotlin + Compose, Hilt, Room, DataStore, WorkManager,
FusedLocationProvider, Foreground Service, osmdroid.

1. **Offline-first**: todo se persiste en Room ANTES de intentar red;
   WorkManager es respaldo, no el camino principal.
2. **401 ≠ 403, nunca conflatar**: 401 = key desconocida → la app sigue
   trackeando y muestra banner ámbar. 403 = revocado por el operador → la
   app detiene el tracking.
3. **422 no se reintenta**: va a cuarentena (marcado como enviado +
   `Log.e`) solo el ítem que indica `index`; sin `index`, el lote entero.
4. Todo código de evento lleva prefijo `MOB_`.
5. **Nunca bloquear el main thread** (fue ANR dos veces en el Redmi): nada de
   `runBlocking` en el main. Si hace falta garantía de ejecución, se usa el
   scope `@ApplicationScope` (SupervisorJob + IO).
6. **`location.speed` jamás sin `hasSpeed()`** en una decisión de movimiento.
7. **`delay()` no despierta el CPU en Doze**: los timers que tienen que
   correr con el teléfono quieto van por
   `AlarmManager.setExactAndAllowWhileIdle`. Nunca un wakelock permanente
   (el consumo medido de 0,66 %/h es una cualidad del producto).
8. Imports de subpaquetes explícitos: el comodín no los cubre
   (`androidx.compose.runtime.saveable.rememberSaveable`,
   `kotlinx.serialization.json.jsonObject/jsonPrimitive`,
   `androidx.compose.ui.graphics.toArgb`, etc.).
9. Migraciones de Room: siempre aditivas y encadenadas (hoy v10,
   `MIGRATION_2_3` … `MIGRATION_9_10` en `DatabaseModule.kt`). Nunca
   destructive migration.
10. Config operativa remota (6 parámetros) llega en el login; los defaults
    locales en `OperationalConfig.kt` son obligatorios.
11. Marca white-label: todo lo de marca vive en el bloque MARCA de
    `strings.xml` (+ theme + gráficos). Nada hardcodeado en el código.
12. Comentarios en tono profesional: qué hace el código y por qué. Sin
    referencias a tandas, anécdotas ni historia del proceso. Los IDs de
    spec/auditoría (FIX-x, C1, I5, A2, B3) se conservan.
13. El recorrido es evidencia: el suavizado del mapa es solo presentación,
    los puntos crudos jamás se alteran. Sin map matching.
14. Antes de teorizar la causa de un bug visual, mirar la pantalla.

## Datos de prueba (staging)

Documento `12345678` · patente `FFT540` · código `RUTA2648` · tenant `demo`.
Contacto del operador (`operator_contact_phone`): `5491166599334` (Gustavo).
