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
  Nunca `push --force`, nunca reescribir historia.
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

## Estado al retomar (actualizado el 05/12/2026)

- Últimos commits (05/12, **sin push** hasta cerrar la Fase 3):
  `9a45bf4` eventos manuales sin tripId · `cefde17` ubicación sin agrupar
  posiciones · `b17705f` reloj del MOB_STOP durante parada declarada ·
  `c5a36cc` fila Pendientes fija. Base anterior: `940ec45` (tandas 1 a 9).
- El APK de debug instalado en el Redmi el 05/12 corresponde a `c5a36cc`
  (SHA-256 `41271c01…d45d24a2`).
- La base Supabase del SaaS (`rudaqsfgjorryuqayqyd`) está **ACTIVA**: login
  200 y health ok el 04/12; puntos, eventos y viajes del Redmi verificados en
  la base el 04 y el 05/12.
- Reauditoría por fases con un agente auditor (lectura de la base de
  producción): estado y evidencia en `Desktop\Rusertech_Auditoria\`
  (`RETOMADA_DIC_2026.md`). Fases 0, 1 y 2 aprobadas. La Fase 3 (prueba en
  campo del build actual) está escrita en `PROTOCOLO_FASE3.md` de esa carpeta
  y se ejecuta solo cuando Gustavo lo pida.
- Efecto conocido de quitar los lotes de ubicación: caminando (~7 m cada 5 s)
  no se alcanza el desplazamiento mínimo por fix, así que caminar no cuenta
  como movimiento (el auto-resume caminando no dispara). Para vehículos no
  cambia. Las pruebas de movimiento se hacen en vehículo.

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
   alejar el zoom; curvas suaves, huecos de señal rectos. Si las flechas
   apuntan al revés del sentido de marcha: quitar el signo `-` en
   `arrow.rotation` (MapScreen.kt) — nunca se verificó en pantalla.
6. Detener el Seguimiento Libre → diálogo → el mapa queda limpio; la
   telemetría en el servidor queda intacta.
7. Destino intermedio con referencia ("Depósito Lugano") → aparece en el
   historial y en `raw_payload->'Meta'->>'referencia'`.

### Otros pendientes conocidos

- `operator_contact_phone` en `strings.xml` es un PLACEHOLDER
  (`5491100000000`): cambiarlo por el número real antes de entregar a nadie.
- C1 tras reboot (reanudación con permiso de background concedido) y la
  release minificada contra producción: nunca verificados.
- 🟡 El timestamp de cada punto es `System.currentTimeMillis()` al procesar,
  no `location.time`.
- 🟡 Caso borde del reloj del MOB_STOP: si durante una parada declarada no
  llegan fixes (interior) y se reanuda, el reloj quedó en el último fix y el
  MOB_STOP puede salir antes de 5 min después de reanudar.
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
