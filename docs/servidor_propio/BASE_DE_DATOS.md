# Datos

## En el servidor

La base es de Matías y no está documentada acá. Lo que la app necesita que guarde:

| Dato | Lo carga | Para qué |
|---|---|---|
| Código de activación (UUID), con su conductor | El operador | `/activate` y `/auth` |
| Perfil del conductor (camión o custodia) | El operador | Que llegue en `/auth` (P-84) |
| `fcmUser` y selfie | La app, en `/activate` | Asociar el teléfono y la cara al conductor |
| Estado del código (usado, revocado) | El servidor | 409 al reusar; al revocar, 403 (pedido, P-84) |

## En el teléfono

| Dato | Dónde | Cómo |
|---|---|---|
| `fcmUser` (ID de instalación) | DataStore | Texto; se conserva al reactivar |
| Código de activación y `assetID` | Room, tabla `config` | Cifrado con AES-GCM (Android Keystore) |
| Token de sesión | Room, tabla `config` | Cifrado con AES-GCM (Android Keystore) |
| Nombre y perfil del conductor | DataStore | Texto |
| Selfie | Archivo privado `driver_photo` | Fuera de los respaldos de Android |
| Puntos, eventos y fotos pendientes | Room (`rusertech_db`, v10), tabla `events` | Se guardan antes de intentar la red; suben cuando hay señal |

Nada de esto sale en los registros de la app: el `Authorization` está oculto y los cuerpos no se
registran.
