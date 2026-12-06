# Rusertech Mobile

App Android de seguimiento GPS para conductores de logística y custodia en
Latinoamérica. El conductor se identifica con DNI, patente y un código de
activación; no hay usuario ni contraseña.

- **Seguimiento en segundo plano** con un servicio en primer plano e
  intervalo adaptativo (5 s en marcha, 30 s detenido).
- **Offline-first:** todo se guarda en el teléfono (Room) y se envía cuando
  hay red.
- **Eventos:** botón de pánico (SOS), solicitud de contacto, checkpoints,
  incidentes, paradas declaradas y detección automática de paradas y
  reanudaciones.
- **Viajes** con destino, **fotos de carga** y **mapa** del recorrido.

## Compilar

Requiere Android Studio (su JDK) y el SDK 36.

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug
```

El APK queda en `app\build\outputs\apk\debug\app-debug.apk`. La release
firmada necesita `keystore.properties` (ver `keystore.properties.example`).

## Documentación

Ver [`docs/README.md`](docs/README.md). El backend está en el repo
`Rusertech_Mobile_API`.
