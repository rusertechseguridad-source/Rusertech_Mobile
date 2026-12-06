# Documentación — Rusertech Mobile

## Compartida con el repo de la API

Estos archivos son idénticos en `Rusertech_Mobile/docs` y
`Rusertech_Mobile_API/docs`. **La fuente de verdad es el repo de la API:** si
cambia un endpoint, se actualiza allá primero y después se copia acá.

| Archivo | Qué tiene |
|---|---|
| [`openapi.yaml`](openapi.yaml) | Contrato OpenAPI 3.1 de la Mobile API |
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
