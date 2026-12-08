# Versiones compiladas de la app

Un APK por versión, para instalar o volver atrás sin compilar. Son builds de
**debug** (no hay `keystore.properties`): sirven para pruebas, no para
entregar a clientes.

| Versión | Carpeta | Servidor | SHA-256 |
|---|---|---|---|
| 1.3.0 (7), 08/12/2026 | `1.3.0/` | `https://gps.rusertech.com:20779/` | `3A143E486EE87940D3499D6F84274563F27C0E53694107FB5D9BD01FFA20D272` |
| 1.2.0 (6), 08/12/2026 | `1.2.0/` | `https://rusertechmobileapi.vercel.app/` | `B783FBACDFFAF8CB29545BA1C76905FA4F4614F5417168918B18FE97478033FF` (etiqueta `v1.2.0`) |

La 1.3.0 reemplaza a la 1.2.0 en el mismo teléfono (mismo `applicationId`):
no se pueden tener las dos instaladas a la vez.

## Instalar

Con el teléfono por USB y la depuración USB activada, desde la carpeta del
repo:

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb install -r versiones\1.3.0\rusertech-mobile-1.3.0-debug.apk
```

Para volver a la 1.2.0 hay que desinstalar antes (Android no deja bajar de
versión encima): `& $adb uninstall com.rusertech.mobile`. Se pierden los
datos de la app.

## Compilar una versión nueva y guardarla acá

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat testDebugUnitTest assembleDebug
New-Item -ItemType Directory -Force versiones\<versión>
Copy-Item app\build\outputs\apk\debug\app-debug.apk versiones\<versión>\rusertech-mobile-<versión>-debug.apk
(Get-FileHash versiones\<versión>\rusertech-mobile-<versión>-debug.apk -Algorithm SHA256).Hash
```

Y sumar la fila a la tabla de arriba con el SHA-256.
