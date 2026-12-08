# Documentación — Rusertech Mobile

## Servidor propio (app 1.3.0) — `servidor_propio/`

Contrato con `https://gps.rusertech.com:20779/` (Matías). Solo los métodos
que ya responden en producción. **La fuente de verdad es
`servidor_propio/openapi.yaml`.**

| Archivo | Qué tiene |
|---|---|
| [`servidor_propio/referencia_api.html`](servidor_propio/referencia_api.html) | Referencia navegable offline con Swagger ("Try it out" contra el servidor). Se abre con doble clic. |
| [`servidor_propio/openapi.yaml`](servidor_propio/openapi.yaml) | Swagger (OpenAPI 3.1): `/activate` y `/auth`, y la lista de métodos que faltan |
| [`servidor_propio/METODOS_APP.md`](servidor_propio/METODOS_APP.md) | Cada método: entrada, salida, qué hace la app y curl |
| [`servidor_propio/TECNOLOGIA.md`](servidor_propio/TECNOLOGIA.md) | Servidor, certificado y dónde se cambia el servidor en la app |
| [`servidor_propio/BASE_DE_DATOS.md`](servidor_propio/BASE_DE_DATOS.md) | Qué guarda el servidor y qué guarda el teléfono |
| [`CONTRATO_SERVIDOR.md`](CONTRATO_SERVIDOR.md) | Resumen del flujo y lo que falta confirmar con el servidor |
| [`PERFILES.md`](PERFILES.md) | Diferencias entre camión y custodia |

La página se regenera después de cambiar cualquiera de esos archivos:
`python docs/servidor_propio/tools/generar_referencia.py`.

## API anterior (hasta 1.2.0, Vercel) — compartida con el repo de la API

Estos archivos son idénticos en `Rusertech_Mobile/docs` y
`Rusertech_Mobile_API/docs`. **La fuente de verdad es el repo de la API:** si
cambia un endpoint, se actualiza allá primero y después se copia acá.

| Archivo | Qué tiene |
|---|---|
| [`openapi.yaml`](openapi.yaml) | Contrato OpenAPI 3.1 de la Mobile API (hasta 1.2.0, Vercel) |
| [`referencia_api.html`](referencia_api.html) | Referencia navegable offline (métodos, ejemplos, tecnología, Swagger y base). Se abre con doble clic. |
| [`METODOS_APP.md`](METODOS_APP.md) | Cada método que llama la app: entrada, salida y cómo probarlo con curl |
| [`BASE_DE_DATOS.md`](BASE_DE_DATOS.md) | Las tablas del flujo mobile y la compatibilidad con el HUB |
| [`TECNOLOGIA.md`](TECNOLOGIA.md) | Stack de la app y de la API |
| `SERVIDOR_PROPIO.md`, `ESQUEMA_PROPUESTO.md` (solo en `docs/` del repo de la API) | Mudanza a un servidor propio y tablas nuevas propuestas (correo por cliente, mensajes, custodia) |

## Solo de la app

| Archivo | Qué tiene |
|---|---|
| [`DECISIONES.md`](DECISIONES.md) | Decisiones de producto vigentes y limitaciones conocidas |
| [`marca/`](marca/) | Logos de Rusertech |

El historial de cambios está en `git log`. Los reportes y la evidencia del
auditor externo están fuera del repo, en `Desktop\Rusertech_Auditoria\`.
