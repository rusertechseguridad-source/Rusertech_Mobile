# CLAUDE.md — Rusertech Mobile (app Android)

Contexto para Claude Code. Leelo completo antes de tocar nada.

## Cómo trabajar con Gustavo (OBLIGATORIO)

- Respondé siempre en español. Código en Kotlin, comentarios en español.
- Gustavo retoma el proyecto después de meses: **en cada paso indicale el
  comando exacto para copiar y pegar** (PowerShell en Windows), dónde
  correrlo y qué tiene que ver si salió bien. Nunca "compilá la app" a secas:
  el comando completo.
- Antes de un cambio, decí qué vas a tocar y por qué. Después, cómo
  verificarlo en el teléfono.
- Commits: vos proponés el mensaje y lo ejecutás solo si Gustavo dice que sí.
  Nunca `push --force`, nunca reescribir historia. Todo commit termina con la
  línea `Rusertech® by Gustavo D. Gómez y equipo agente dev` y **sin**
  `Co-Authored-By`.
- Declarar siempre qué NO pudiste verificar.

## Qué es

App Android de tracking GPS para conductores (LATAM). Identificación por
DNI + patente + código de activación, sin login tradicional. Offline-first.
Backend: repo hermano `..\Rusertech_Mobile_API` (Next.js en Vercel) contra la
base Supabase del SaaS.

- Repo: `https://github.com/rusertechseguridad-source/Rusertech_Mobile` (rama `main`)
- applicationId: `com.rusertech.mobile` · minSdk 26 · targetSdk 36
- Backend: `BACKEND_BASE_URL = https://rusertechmobileapi.vercel.app/`
  (buildConfigField en `app/build.gradle.kts`)
- Teléfono de pruebas: Redmi Note 8 (`ginkgo`, serie `15ee0514`), Android 11,
  MIUI.

## Estado al retomar (actualizado el 05/12/2026, noche)

- **Corrección de `1c66d14` APROBADA por el auditor y pusheada** (05/12):
  `6e378f4` fix(service) evidencia de vehículo · `8be64b7` feat(ui) ID de
  viaje y versión al pie, 1.1.0 (2) · `3acf712` docs del HUB · `99d81f9`
  fix(service) H2. APK instalado en el Redmi = SHA-256 `020FC141…1003`
  (corresponde a `99d81f9`; sigue siendo 1.1.0 (2): el hash identifica el
  build).
  Revisión completa en `Rusertech_Auditoria\REVISION_AUDITOR_1c66d14.md`.
  Estado de los hallazgos:
  - H1 ⚠️ el auto-resume por TIEMPO caminando no se simuló: la prueba de
    caminata con la parada declarada dura 5 min o más; si sale un
    `MOB_RESUME` con `criterio: "tiempo"`, avisar antes de seguir.
  - H2 ✅ parada declarada en marcha: el ancla se fija solo en el primer
    fix detenido (`99d81f9`, aprobado por el auditor). ACOTA el problema,
    no lo resuelve (ver limitaciones abajo).
  - H3 ⚠️ parada NO declarada + conductor caminando: propuesta del auditor
    (salir del radio mueve el ancla pero no reinicia el reloj del MOB_STOP).
    La decide Gustavo; no implementar todavía.
  - H4 🟡 limitación conocida (ver abajo).
  - H5 🟡 y H6 🟡: sin acción.
- **Limitaciones conocidas** (no agregar más lógica: con GPS no se
  distingue "declaré antes de tiempo" de "me olvidé de reanudar"):
  - **H4: el teléfono acompaña al CONDUCTOR, no al camión.** Si deja el
    camión en la playa y se va en otro vehículo, sale un `MOB_RESUME` con
    `criterio: "distancia"` aunque el camión siga en el depósito. No tiene
    solución sin una señal del propio vehículo.
  - **H2: declarar la parada en marcha, antes de llegar.**
    - Una detención de 20–30 s o más en el camino (un semáforo) arma el
      ancla ahí: 300 m después sale `MOB_RESUME` por distancia y, al
      estacionar sin la parada declarada, un `MOB_STOP` a los 5 min.
    - Más de 3 min de marcha después de declarar reanudan por tiempo. Es lo
      correcto: el vehículo no está detenido.
    - Ambos casos fallan del lado seguro: el operador recibe un aviso de
      más, nunca uno de menos.
    - Menor: si el conductor declara y se pone a caminar antes del primer
      fix detenido, el ancla puede quedar donde está él (a metros o decenas
      de metros del vehículo).
- **Carpeta `docs/`**: `openapi.yaml` (contrato OpenAPI 3.1 de la Mobile
  API) y `BASE_DE_DATOS.md` (las 12 tablas del flujo mobile y la
  compatibilidad con el HUB). **La fuente de verdad es el repo de la API**;
  esta copia es referencia: si cambia un endpoint, se actualiza primero allá.
- Commits anteriores del 05/12, pusheados hasta `4d763af`:
  `9a45bf4` eventos manuales sin tripId · `cefde17` ubicación sin agrupar
  posiciones · `b17705f` reloj del MOB_STOP durante parada declarada ·
  `c5a36cc` fila Pendientes fija · `1357947` número del operador ·
  `d813ac9` el reloj del MOB_STOP se reinicia al reanudar (caso galpón) ·
  `20f1f18` limpieza de comentario · `50c4854` botones de acción fijos abajo ·
  `1c66d14` movimiento a paso lento y auto-resume por distancia ·
  `4d763af` trazo del mapa más limpio y capa "Puntos".
- APK de debug instalado en el Redmi el 05/12 13:03 = `4d763af`
  (SHA-256 `0B7CF426…F178D36C`).
- La base Supabase del SaaS (`rudaqsfgjorryuqayqyd`) está **ACTIVA**: login
  200 y health ok el 05/12 13:12 contra el deploy nuevo de la API.
- Reauditoría por fases con un agente auditor (lectura de la base de
  producción): estado y evidencia en `Desktop\Rusertech_Auditoria\`
  (`RETOMADA_DIC_2026.md`). Fases 0, 1 y 2 aprobadas. La Fase 3 (prueba en
  campo del build actual) está escrita en `PROTOCOLO_FASE3.md` de esa carpeta
  y se ejecuta solo cuando Gustavo lo pida.
- Prueba en la calle A PIE del 05/12 (11:11–12:31, 201 puntos): ubicación sin
  lotes confirmada y MOB_STOP correctos. Fallaron el auto-resume caminando y
  el intervalo (oscilaba 5 s ↔ 30 s); el botón Finalizar quedaba fuera de
  pantalla. Corregido en `50c4854` y `1c66d14`; **sin probar en campo**.
- **Decisión de producto (05/12, auditor + Gustavo): caminar NO cancela una
  parada declarada.** El teléfono es del conductor: si baja a caminar (baño,
  oficina de la terminal, papeles), el vehículo sigue parado. `1c66d14` lo
  violaba y se corrigió:
  - `MotionWindow` con umbral de 25 m se usa solo en
    `LocationManager.adaptInterval`, para la cadencia de muestreo: a pie el
    intervalo queda en 5 s, sin disparar eventos.
  - En `TrackingService`, el auto-resume por DISTANCIA (más de 300 m del
    primer fix de la parada declarada) exige evidencia de VEHÍCULO en ese
    fix: velocidad válida ≥ 4 m/s (`VEHICLE_SPEED_MS`, ≈ 14 km/h) en DOS
    fixes seguidos, o ≥ 200 m en ~30 s (`VEHICLE_WINDOW_DISPLACEMENT_M`) y
    más que la suma de precisiones. Calibrado con datos reales: la primera
    versión (un fix ≥ 2 m/s o 75 m) daba auto-resume falso caminando en 115
    de 176 paradas simuladas, porque caminando hay picos de velocidad de
    hasta 3,2 m/s y saltos de GPS de hasta 155 m en 30 s.
  - El auto-resume por TIEMPO (3 min de movimiento continuo) cubre el
    tránsito lento: compara cada punto con el anterior (≥ 10 m cada 5 s ≈
    7 km/h). Caminando (~6,5 m por punto) se corta.
  - El `MOB_RESUME` lleva en Meta `auto=true` y `criterio=tiempo|distancia`.
  - Pendientes de decisión (preexistentes, informados por el agente
    auditor): (1) en una parada NO declarada, el conductor que camina
    reinicia el reloj del MOB_STOP (sale del radio de 50 m), así que la
    señal de seguridad no sale mientras camina; (2) si se declara la parada
    en marcha, el ancla queda donde se tocó el botón y el auto-resume por
    distancia puede salir al seguir manejando.
- Prueba en AUTO del 05/12 (viaje `41362390-…`, 15:45–16:03, ~6 km, build
  `4d763af`): 128 puntos, 4 eventos y 1 foto con el tripId, todo
  sincronizado. Destino intermedio a las 15:46:19; reanudación automática
  por distancia a las 15:48:32, 38 s después de arrancar (~25 km/h). Sin
  MOB_STOP (no hubo paradas largas sin declarar). Emails con el asunto
  nuevo verificados por Gustavo. El SaaS web no está activo: por ahora se
  prueba solo la parte mobile.
- **Auditoría:** todo cambio en `service/` (`TrackingService`,
  `LocationManager`, `MotionWindow`) pasa por el auditor externo ANTES del
  push. Antes de cada commit se corre además un agente auditor de solo
  lectura (diff + código + Room + base de producción con SELECT) y su
  informe acompaña al diff.
- Mapa (`4d763af`): `TrailGeometry` hace Douglas-Peucker (8 m) + Catmull-Rom
  centrípeta, y corta en los huecos de más de 200 m. Switch "Puntos" (apagado
  por defecto) con hora, velocidad y precisión de cada posición. Verificado en
  pantalla: los switches aparecen y responden. El trazo nuevo se validó
  offline con los puntos de la caminata (copiados de Room); **dentro de la
  app con un recorrido real todavía no se vio**. Al tocar "Finalizar" el
  rastro del mapa se limpia (diseño).
- Cómo probar desde la PC con el teléfono por USB (sin MCP de terceros):
  - `adb shell screencap -p /sdcard/x.png` + `adb pull` para capturar.
  - `adb shell input tap X Y` en píxeles del Redmi (1080×2340). Verificar
    cada toque con una captura.
  - `adb shell monkey -p com.rusertech.mobile -c android.intent.category.LAUNCHER 1`
    para abrir la app.
  - `adb exec-out run-as com.rusertech.mobile cat databases/rusertech_db`
    (+ `-wal` y `-shm`) para copiar Room; los puntos están en `pending_locations`.
  - `uiautomator dump` falla en MIUI.
  - El PIN del teléfono es de Gustavo: si está bloqueado, se le pide.

### Próximo: bloqueantes de salida (Bloque 2 EN PAUSA)

Primero, en este orden:
1. Campo T1–T6 con el APK de `99d81f9` (SHA-256 `020FC141…1003`, versión
   1.1.0 (2)). Planilla y criterios en
   `Rusertech_Auditoria\PLANILLA_CAMPO_T1_T6.md`. Si T1 da un `MOB_RESUME`
   con `criterio: "tiempo"`, o T3 reanuda antes de llegar, frenar y avisar
   al auditor antes de seguir.
2. Cotejo en la base (solo SELECT) de los `MOB_RESUME` y `MOB_STOP` del
   viaje, y reporte con la tabla T1–T6.
3. Doze (B1) y batería (B2) con el build actual: nunca se probaron.
4. H3 y el watchdog de silencio en la API: los decide Gustavo después de
   las pruebas de salida.

Bloque 2 (custodia) en pausa: es alcance nuevo y se prioriza con Gustavo y
el auditor después de cerrar lo anterior. Candidatos: GPS falso, SOS desde
la notificación o un tile, alertas de manipulación (GPS apagado, permiso
revocado, modo avión), check-in "hombre muerto". Idea anotada: alerta
"conductor separado del vehículo" (alejarse caminando de un vehículo
detenido). Cada código `MOB_` nuevo se agrega también a
`EVENT_LABEL_BY_CODE` en `src/lib/config.ts` de la API.

**Watchdog de silencio** (avisar cuando un vehículo con viaje en curso deja
de reportar: teléfono apagado, sin batería, app cerrada, sin señal): el SaaS
ya lo tiene (condición SIN_REPORTE, `barrerSinReporte`), pero hoy el SaaS NO
está activo, así que nadie vigila el silencio. **Decisión de Gustavo
(05/12): hacerlo también en la Mobile API**; un aviso duplicado es
preferible a ninguno. Con un interruptor (variable de entorno en Vercel)
para apagarlo cuando el SaaS esté activo, si molesta. El auditor externo lo
había sacado del plan: se le informa como decisión de producto.

Después, Bloque 3: parametría por administrador del tenant desde la app,
por conductor. Requiere backend y esquema nuevo en la base del SaaS (reportar).

### VERIFY de la tanda 9 (incorporado al protocolo de la Fase 3)

1. Compilar e instalar.
2. Permiso "Alarmas y recordatorios" concedido (Ajustes → Apps → Rusertech).
   No aplica en Android 11 (el Redmi): ese permiso existe desde Android 12.
3. **Doze**: tracking activo, teléfono quieto, pantalla apagada, 30 min sin
   GPS (interior) → varios puntos con `raw_payload->'Meta'->>'heartbeat' = 'true'`
   cada ~5 min (hasta ~9 en Doze profundo).
4. **Auto-resume**: declarar parada, moverse de forma sostenida →
   `MOB_RESUME` con `Meta {"auto":"true"}` y el estado vuelve a `en_route`.
   Inverso: 20 min estacionado sin declarar → UN solo `MOB_STOP` (los 20 min
   son la duración de la prueba; el umbral es de 5 min).
5. Mapa: hora en flechas y en "Última posición"; ícono de posición clavado al
   alejar el zoom; trazo sin ondulaciones, huecos de señal rectos; capa
   "Puntos" con su popup. Las flechas marcan el sentido de marcha: si apuntan
   al revés, quitar el signo `-` en `arrow.rotation` (MapScreen.kt). Nunca se
   verificó en pantalla.
6. Detener el Seguimiento Libre → diálogo → el mapa queda limpio; la
   telemetría en el servidor queda intacta.
7. Destino intermedio con referencia ("Depósito Lugano") → aparece en el
   historial y en `raw_payload->'Meta'->>'referencia'`.

### Otros pendientes conocidos

- `operator_contact_phone` = `5491166599334` (Gustavo, administrador
  general). Cambiarlo si el contacto operativo pasa a ser otro.
- Decisiones pendientes de Gustavo (no son código): plan pago de Supabase
  (los proyectos gratuitos se pausan solos), dominio propio en Resend
  (remitente) y keystore para la release firmada (`keystore.properties`).
- C1 tras reboot (reanudación con permiso de background concedido) y la
  release minificada contra producción: nunca verificados.
- 🟡 El timestamp de cada punto es `System.currentTimeMillis()` al procesar,
  no `location.time`.
- Excluido / decidido, NO redebatir: `trip_type='free'` + ID de sesión
  (requiere base + backend), ACTION_CALL al 911, modo cartero, geocercas,
  métricas/PDF, flavors white-label.

## Comandos (PowerShell, desde la carpeta del repo)

```powershell
cd C:\Users\gustavogomez\Desktop\Rusertech_Mobile

# Estado del repo
git status
git log --oneline -10

# JAVA_HOME: no hay java en PATH. Usar el JDK de Android Studio (21, sirve:
# el build apunta a Java 17 sin forzar toolchain). Permanente (una vez):
#   setx JAVA_HOME "C:\Program Files\Android\Android Studio\jbr"   (y abrir ventana nueva)
# o solo para esta ventana:
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"

# Compilar APK de debug
.\gradlew.bat assembleDebug
# → app\build\outputs\apk\debug\app-debug.apk

# Instalar en el teléfono conectado por USB (depuración USB activada)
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

## Gates de verificación

En cada tanda se entregaban dos scripts en `_COWORK_ENTREGA\` del ZIP:
`verify_app.py` (333 assertions al cierre de la tanda 9) y `audit_xml.py`
(17 chequeos de XML con reglas reales de AOSP). **No están en el repo.** Si
Gustavo encuentra `Rusertech_Mobile_TANDA9.zip` en Descargas, copiá ambos a
la raíz y commitealos; desde ahí:

```powershell
python verify_app.py
python audit_xml.py
```

Ahora que hay compilación real, la verificación primaria es
`.\gradlew.bat assembleDebug` + prueba en el Redmi. Los gates complementan.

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
3. **422 no se reintenta**: el lote se pone en cuarentena (marcado como
   enviado + `Log.e`).
4. Todo código de evento lleva prefijo `MOB_`.
5. **Nunca bloquear el main thread** (fue ANR dos veces en el Redmi): nada de
   `runBlocking` en el main. Si hace falta garantía de ejecución, se usa el
   scope `@ApplicationScope` (SupervisorJob + IO), nunca bloquear.
6. **`location.speed` jamás sin `hasSpeed()`** en una decisión de
   movimiento (el bug apareció 3 veces: I5, adaptInterval, auto-resume).
7. **`delay()` no despierta el CPU en Doze**: los timers que tienen que
   correr con el teléfono quieto van por
   `AlarmManager.setExactAndAllowWhileIdle`. Nunca un wakelock permanente
   (el consumo medido de 0,66 %/h es una cualidad del producto).
8. Imports de subpaquetes explícitos: el comodín no los cubre
   (`androidx.compose.runtime.saveable.rememberSaveable`,
   `kotlinx.serialization.json.jsonObject/jsonPrimitive`,
   `androidx.compose.ui.graphics.toArgb`, etc.).
9. Migraciones de Room: siempre aditivas y encadenadas (hoy v6,
   `MIGRATION_2_3` … `MIGRATION_5_6` en `DatabaseModule.kt`). Nunca
   destructive migration.
10. Config operativa remota (7 parámetros) llega en el login; los defaults
    locales en `OperationalConfig.kt` son obligatorios — la app tiene que
    funcionar idéntica si el backend no la manda.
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
