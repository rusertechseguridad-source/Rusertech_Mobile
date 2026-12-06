# Rusertech Mobile — decisiones de producto y limitaciones conocidas

Registro de lo que ya se decidió (no se redebate) y de lo que el sistema no
puede resolver. Lo mantienen el desarrollo y el auditor. El historial de cada
cambio está en `git log`; acá queda solo la regla vigente.

## Decisiones de producto

### Paradas y reanudación (`TrackingService`)

- **Caminar NO cancela una parada declarada** (05/12/2026, auditor + Gustavo).
  El teléfono es del conductor: si baja a caminar (baño, oficina, papeles), el
  vehículo sigue parado.
- **Reanudación automática por DISTANCIA:** más de 300 m del ancla de la parada
  declarada, y solo con evidencia de VEHÍCULO en ese fix:
  - velocidad válida (`hasSpeed()`) ≥ 4 m/s (≈ 14 km/h) en DOS fixes distintos
    seguidos; o
  - ≥ 200 m en la ventana de ~30 s, y más que la suma de precisiones.
  - Calibrado con datos reales: caminando hay picos de hasta 3,2 m/s y saltos
    de GPS de hasta 155 m en 30 s.
- **El ancla se fija en el primer fix detenido** después de declarar (H2).
- **Reanudación automática por TIEMPO:** 3 min de movimiento continuo (≥ 10 m
  entre puntos cada 5 s ≈ 7 km/h). Cubre el tránsito lento; caminando se corta.
- El `MOB_RESUME` automático lleva en `Meta` `auto=true` y
  `criterio=tiempo|distancia`.
- `MotionWindow` con umbral de 25 m se usa solo para la cadencia de muestreo
  (`LocationManager.adaptInterval`): a pie el intervalo queda en 5 s, sin
  disparar eventos.
- **MOB_STOP:** 5 min detenido sin parada declarada. El reloj se congela
  durante una parada declarada y se reinicia al reanudar.

### Registro del recorrido

- **Hora de cada punto = hora del fix GPS** (`location.time`), no la del
  procesamiento. Si falta, tiene más de 24 h o está más de 5 min en el futuro
  respecto del reloj del teléfono, se usa la del teléfono. Los heartbeats
  llevan la hora en que se emiten, con `fixAgeSeconds`.
- Dos relojes: los puntos usan la hora del fix; los eventos, el inicio del
  viaje y la limpieza del mapa usan el reloj del teléfono. Si el reloj del
  teléfono está corrido unos minutos, el mapa puede omitir o repetir esos
  minutos en los bordes del viaje. Afecta solo la presentación, no los datos.
- El recorrido es evidencia: el suavizado del mapa (Douglas-Peucker 8 m +
  Catmull-Rom centrípeta, cortes en huecos de más de 200 m) es solo
  presentación. Los puntos crudos no se alteran. Sin map matching.

### Botón de pánico (SOS)

- Siempre visible en la pantalla principal, a la izquierda del botón
  principal (Iniciar / Finalizar), en la zona fija de abajo. También en
  Eventos.
- Se dispara manteniéndolo presionado **1 s**; soltar antes cancela.
- Funciona con o sin viaje y con el seguimiento detenido: se guarda primero en
  el teléfono y sale apenas hay red.
- **Custodia: modo silencioso** (sin vibración ni confirmación en pantalla).
  El código ya lo admite (`SosRepository.fire(silent)`); falta el perfil de
  custodia que lo active.

### Configuración operativa remota

- Llega opcional en el login (`config`, 7 campos; contrato y rangos en
  `openapi.yaml`). Los defaults viven solo en la app (`OperationalConfig.kt`).
- Cada login pisa lo anterior: un campo que deja de llegar vuelve al default.
- La app toma la configuración al INICIAR el tracking; un cambio rige desde el
  próximo inicio.

### Backend y avisos

- Watchdog de silencio (vehículo con viaje en curso que deja de reportar):
  también en la Mobile API, con interruptor por variable de entorno. Un aviso
  duplicado con el SaaS es preferible a ninguno (Gustavo, 05/12).
- Email: transporte por SMTP propio (`SMTP_HOST`); Resend queda solo como
  respaldo. Los destinatarios por cliente están en `mobile_alert_channels`.

### Excluido (no redebatir)

`trip_type='free'` + ID de sesión (requiere base + backend), ACTION_CALL al
911, modo cartero, geocercas, métricas/PDF, flavors white-label.

## Limitaciones conocidas

Con GPS no se distingue "declaré antes de tiempo" de "me olvidé de reanudar".
No agregar más lógica para estos casos.

- **H4 — el teléfono acompaña al CONDUCTOR, no al camión.** Si deja el camión
  en la playa y se va en otro vehículo, sale un `MOB_RESUME` con
  `criterio: "distancia"` aunque el camión siga en el depósito. No tiene
  solución sin una señal del propio vehículo.
- **H2 — declarar la parada en marcha, antes de llegar:**
  - una detención de 20–30 s o más en el camino (un semáforo) arma el ancla
    ahí: 300 m después sale `MOB_RESUME` por distancia;
  - más de 3 min de marcha después de declarar reanudan por tiempo;
  - si declara y camina antes del primer fix detenido, el ancla puede quedar
    donde está él.
  - Fallan del lado seguro: el operador recibe un aviso de más, nunca uno de
    menos.
- **H3 (decidido 06/12, pendiente de auditoría externa y de campo) — parada NO
  declarada y conductor caminando:** antes, al salir del radio de 50 m se
  reiniciaba el reloj del `MOB_STOP` y el aviso no salía mientras el conductor
  caminaba. Decisión de Gustavo: que sea inteligente. Con el vehículo detenido,
  caminar (entrega, baño) no cierra la parada ni reinicia el reloj, ni suma al
  auto-resume por tiempo. La parada termina con movimiento de vehículo
  (velocidad válida ≥ 4 m/s en dos fixes seguidos, o 200 m en ~30 s) o al
  alejarse más de 300 m del lugar donde se detuvo. El `MOB_STOP` lleva la
  posición del teléfono (regla 13) y, si el teléfono está a más de 50 m del
  lugar de la parada, `phone_distance_m`, `vehicle_lat` y `vehicle_lon`.
  Contracaras aceptadas:
  - Embotellamiento muy lento (menos de 300 m de avance durante
    `stopThresholdMinutes`, sin dos fixes seguidos a ≥ 14 km/h ni 200 m en
    30 s): puede salir un `MOB_STOP`; por GPS no se distingue de una caminata.
  - Al arrancar después de una parada, el cierre espera la evidencia de
    vehículo (hasta ~1 min con fixes cada 30 s): si en ese lapso se cumple el
    umbral, el `MOB_STOP` sale con el vehículo ya en marcha (estuvo detenido
    más del umbral, no es falso) y `phone_distance_m` mide al vehículo que se
    va.
  - Caminar más de 300 m cierra la parada; si el conductor se queda quieto
    lejos, la parada nueva se ancla donde está él. Lo cubre el caso
    "conductor separado del vehículo" del Bloque 2.
- **SOS sin ninguna posición guardada:** si el teléfono no tiene ningún fix ni
  puntos en Room (por ejemplo, el primer uso con el seguimiento apagado), el
  SOS queda en cola hasta el primer fix.
