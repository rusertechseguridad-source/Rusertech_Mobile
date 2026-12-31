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
- **Custodia: modo silencioso** (sin vibración ni confirmación en pantalla,
  tampoco "En cola"). Desde 1.3.0 lo activa el perfil que manda el servidor
  en `/auth` (`PERFILES.md`).
- **Posición del SOS y de los eventos manuales (A1, app 1.1.1):**
  - Cuenta como actual solo un fix de hasta **2 min**, medido con el reloj
    monotónico del teléfono (no se altera cambiando la hora).
  - Sin un fix así, el evento sale con el último punto guardado, marcado
    `staleLocation` + `staleAgeSeconds` (antigüedad de su fix GPS, no de la
    fila). Esa antigüedad se calcula con el reloj del teléfono contra la hora
    GPS del punto: si el reloj quedó atrás y da negativa, sale la marca sin
    número.
  - Gracia de 2 min: el último punto guardado de hasta 2 min sale sin marca
    **solo si el servicio no tiene ningún fix en memoria** (recién reiniciado o
    detenido). Si tiene uno y ya no es reciente, el evento sale siempre
    marcado, con la mayor de las dos antigüedades. Límite conocido: como esa
    antigüedad se mide con el reloj del teléfono contra la hora GPS, con el
    reloj atrasado hasta 5 min la gracia puede cubrir un punto de hasta unos
    7 min (solo sin fix en memoria).
  - El heartbeat guarda la antigüedad de su fix: con el reloj monotónico
    cuando reutiliza el fix en memoria, y con el reloj del teléfono cuando
    parte del último punto de Room (después de un reinicio). Si no se puede
    calcular la guarda vacía (nunca 0) y un evento posterior que se apoye en
    él sale marcado sin número. Un salto hacia atrás del reloj del teléfono
    deja los heartbeats sin número hasta el próximo fix real.
  - El botón dice "Guardado · posición vieja" (resaltado) y el email al
    operador lo advierte en el asunto, arriba de todo y junto a la ubicación:
    "es de las HH:MM o antes (al menos N min antes del aviso)". Requiere la API
    con este cambio desplegada.
  - No se pide un fix antes de guardar: atrasaría el guardado del SOS y, con
    un inhibidor, no lo conseguiría.
  - SOS sin ninguna posición: sale en el acto, sin ubicación (26/12). Con el
    seguimiento detenido se pide además **un** fix al sistema (hasta 2 min,
    sin fixes en caché de más de 30 s); si llega, se manda como una posición
    más. Si no llega, se vuelve a pedir cada vez que la app vuelve a pantalla
    y cuando el conductor activa la ubicación. Con el seguimiento activo, el
    servicio manda cada posición. Condiciones: permiso de ubicación precisa
    concedido y la app en pantalla; con el teléfono bloqueado el fix puede no
    llegar (no medido en MIUI).
  - En la sincronización los SOS pendientes salen primero.
  - Límite esperado, **no medido en MIUI**: con el vehículo detenido y el
    teléfono en Doze profundo, o con `intervalIdleSeconds` remoto de más de
    120 s, los fixes se espacian y una parte de los eventos manuales sale
    marcada vieja (con un intervalo de X s, aproximadamente 1 − 120/X de
    ellos). Es correcto: la app no puede saber si el vehículo se movió desde el
    último fix. Se mide en el campo (T7).
- **SOS repetido (A2):** dentro de **30 s** del SOS creado, una nueva pulsación
  del mismo conductor no crea otro evento ni otro aviso: vibra y repite el
  resultado. Excepciones, para no perder un aviso:
  - si aquel SOS no se pudo guardar, se intenta de nuevo;
  - si salió sin un fix reciente y ahora hay uno, sale un SOS nuevo con la
    posición actual;
  - si hay red, la pulsación empuja la cola, por si el primero quedó sin
    enviar.
- **Fabricantes que cierran apps (P-34, app 1.1.3):** en MIUI con el inicio
  automático apagado, si el sistema cierra la app con un SOS o un evento sin
  enviar, ese evento sale recién cuando el conductor abre la app. La app no
  puede saltarse esa restricción del fabricante; la **mitiga**:
  - al abrir la app (cualquier pantalla), si hay eventos sin enviar se agenda
    el envío urgente en ese mismo proceso;
  - aviso ámbar en la pantalla de seguimiento, en Xiaomi, Samsung, Huawei,
    Honor, Oppo, Vivo, Realme, OnePlus, Tecno, Infinix e itel:
    - **"Hay avisos guardados sin enviar…"**: un evento con posición lleva
      más de 1 min sin salir sin red, o más de 3 min con red (servidor
      caído);
    - **"Un aviso salió con demora…"**: un evento anterior al arranque de la
      app, con más de 3 min, salió en los primeros 2 min con la app en
      pantalla (la abrió el conductor, no el sistema). Queda 24 h o hasta
      "Entendido";
    - Xiaomi pide el autoencendido y, con ese permiso ya dado, la batería
      «Sin restricciones»; las demás marcas, solo la batería. Tocar el aviso
      abre el ajuste que corresponde;
    - no aparece con la clave rechazada (401) o revocada (403): ahí el
      ajuste del teléfono no ayuda;
    - en custodia, un SOS nunca lo dispara (el SOS es silencioso).
  - Límites aceptados: el ajuste de batería no se puede comprobar, así que el
    aviso puede pedir algo ya hecho (P-48); "salió con
    demora" puede aparecer después de una actualización, un cierre por error
    o con la red volviendo en los primeros 2 min (P-51).
- **Reinicio del teléfono (P-93, 29/12/2026):** en Xiaomi, sin el permiso de
  autoencendido (se llama «Autoencendido en segundo plano» o «Inicio
  automático» según la versión) el sistema no le avisa a la app que el
  teléfono arrancó y el seguimiento queda cortado hasta que alguien la abre.
  Medido en el Redmi: sin el permiso no vuelve; con el permiso, vuelve solo.
  - El permiso solo lo puede dar una persona. **Es un paso obligatorio al
    instalar en cada Xiaomi, Redmi o POCO.**
  - La app lee si está dado (`OemUtil.autostartAllowed`, consulta interna de
    MIUI) y, mientras esté apagado, lo pide en el menú y en la pantalla de
    seguimiento. Tocar el aviso abre la lista. Al darlo, el aviso se va solo.
  - Al abrir la app después de un reinicio que cortó el seguimiento, avisa de
    qué hora a qué hora. Vale para todas las marcas; queda 24 h o hasta
    "Entendido".
  - Con PIN, Android no deja arrancar a la app hasta desbloquear el teléfono,
    aunque tenga el permiso. Es un límite del sistema; un hueco de 10 min o
    más se avisa.
  - Se muestra un solo aviso a la vez: sin enviar, corte por reinicio, salió
    con demora, teléfono sin desbloquear, permiso apagado.
- **Posición vieja (P-94, 29/12/2026):** con más de 1 min sin posición nueva el
  tablero pasa a ámbar («Sin posición hace N min») y la velocidad muestra "–".
  Con la ubicación apagada, también "–". Es solo pantalla: lo que se envía no
  cambia.

### Registro del teléfono y perfiles (1.3.0, 08/12/2026)

- Servidor propio `https://gps.rusertech.com:20779/`; Vercel deja de usarse
  (`CONTRATO_SERVIDOR.md`).
- El conductor se registra **una sola vez** con el código de activación
  (UUID) que le da el operador y una selfie con guía de óvalo, sin librería
  de cámara nueva (cámara del sistema + guía antes + vista previa después).
- Los viajes los asigna el servidor ("Viajes", más abajo).
- El perfil (camión o custodia) lo decide la base, no el conductor
  (`PERFILES.md`).
- Si `/activate` da 409 y `/auth` no confirma que es este teléfono, el
  código se da por usado ("Este código ya se usó"); sin señal se conserva
  para reintentar. Desde "Teléfono registrado" se puede cargar otro código.
- Un teléfono con la credencial de la 1.2.0 (sin código de activación) se
  manda a activar de nuevo; la cola de Room se conserva.
- La 1.2.0 queda guardada en la etiqueta `v1.2.0` y su APK en
  `Rusertech_Auditoria\evidencia\`. La 1.3.0 reemplaza a la 1.2.0 en el
  teléfono (misma app, sin instalarlas juntas).
- `assetID` (09/12/2026): el 201 de `/activate` devuelve `{"assetID": n}`,
  una segunda clave que genera el servidor. Se guarda cifrada (Keystore).
  **Decisión de Gustavo (acepta el ⚠️ del auditor de contrato):** el APK de
  debug escribe en logcat el `fcmUser` y el `assetID` tras la activación,
  para cotejarlos con el servidor; la release no (`BuildConfig.DEBUG`).
  Condición: **ningún APK de debug sale del teléfono de pruebas**; a un
  conductor o cliente solo va una release firmada.
- **401 de `/auth` = activación dada de baja** (09/12/2026, definido por el
  servidor): la app borra el `activationID`, el `assetID` y la sesión,
  detiene el seguimiento y vuelve a la activación. Es una excepción a la regla
  "401 ≠ 403" de la API anterior, y vale solo para `/auth`: un 401 de otro
  pedido primero pide un token nuevo (como mucho una vez por minuto) y solo
  el 401 de ese `/auth` borra. La cola de Room se conserva.
  **Con un viaje o seguimiento en curso, o un SOS sin enviar de los últimos
  30 min, el borrado se posterga** (❌ del auditor de UX: un 401 pasajero no
  puede dejar al conductor sin SOS): sigue el seguimiento con el aviso ámbar
  y se borra en el próximo `/auth` sin viaje (al terminarlo o al abrir la
  app). Si el operador quiere cortar un viaje en curso, cierra el código del
  viaje en el servidor.

### Viajes (1.3.1, Matías y Gustavo, 31/12/2026)

- **Nadie escribe un código de viaje.** El servidor asigna los viajes; la app
  los muestra en "Mis viajes". El que el administrador autorizó se inicia con un
  botón; los demás, en gris. Contrato propuesto en `CONTRATO_SERVIDOR.md` (`/trip`).
- Se quitó "Generar viaje" (el conductor cargaba origen, destino y carga): el
  viaje viene armado del servidor.
- Solo el literal `null` de `/trip/active` cierra un viaje desde el servidor; una
  respuesta vacía o rara no lo toca.
- El SOS está también en la bandeja: el pánico no depende de tener un viaje. Con el
  seguimiento detenido, si sale con una posición vieja (la del último viaje), la app
  pide una al GPS y la manda como posición.
- Un 401 o 403 de `/trip` no corta el seguimiento ni borra la activación: lo
  decide `/auth`. El 403 de `/ingest` sí lo corta (dado de baja).
- Un inicio sin respuesta se verifica con `/trip/active`: si el servidor lo abrió,
  el seguimiento arranca.
- **Seguimiento de prueba:** mientras el servidor no tenga `/trip`, el APK **debug**
  ofrece un seguimiento libre local para probar `/ingest`. La release no lo tiene
  (`BuildConfig.DEBUG`). ⚠️ de seguridad aceptado (Gustavo delegó la decisión
  técnica): ese APK no se guarda en `versiones/` ni sale del teléfono de pruebas.
  Se quita antes de la primera entrega a un cliente.

### Eventos, ritmo y datos (1.3.1, Matías y Gustavo, 31/12/2026)

- **Números de `eventID`:** 1 a 28, tabla CERSAT; los propios, desde el 100
  (número anterior + 100). Un número no cambia nunca de significado
  (`util/Evento.kt`).
- **TGEN:** un registro cada 30 s justos. Antes, en marcha, salía uno cada 5 s.
  El mapa del teléfono sigue con un punto cada 5 s; **el recorrido del servidor
  queda con uno cada 30 s** (unos 650 m a 80 km/h).
- Un evento reinicia la cuenta. Fuera de ritmo salen solo la primera posición del
  seguimiento, la primera después de un SOS sin una posición actual y, con el
  teléfono dormido, la primera después de un registro sin GPS nuevo. Dormido, el
  ritmo lo marcan los fixes: el registro sale con el más cercano a los 30 s.
- **TDESP:** los envíos salen cada 5 s, a ritmo fijo; sin nada pendiente no hay
  tráfico. El SOS sale en el acto. Con la pantalla apagada, el registro se envía
  al generarse: el teléfono puede dormirse antes de los 5 s.
- Las dos cuentas se ven en chico debajo de "Puntos pendientes". En custodia no:
  el SOS silencioso reinicia la cuenta y la delataría.
- **Dos posiciones no llevan nunca el mismo segundo** (el servidor descartaría la
  segunda): si coinciden, la segunda sale con un segundo más, en `datetime` y en
  `posAge`.
- **Velocidad no medida:** si el GPS no la informa, `speed` no va. Un 0 parecería
  un vehículo detenido.
- **Consumo de datos:** todos los pedidos van por una misma conexión, que se
  reutiliza mientras el servidor la mantenga. El APK de prueba escribe en el log
  cada conexión nueva.
- **Registro mal formado:** el servidor responde 200 con `accepted: 0` y la app lo
  borra (Matías). Más adelante va a informar esos errores.

### Envío y borrado en el servidor propio (1.3.0, Gustavo, 15 a 26/12/2026)

- **Siempre en lote**, sea 1 registro o cientos: posiciones y eventos juntos,
  por hora. Los SOS salen primero, en su propio lote, para que nada los trabe.
  Cada foto va en su propio pedido y con su propio candado: no frena a lo demás.
- **Foto en base64 dentro de `/ingest`**, campo `photo`; sin foto el campo no
  va. Con el 200 se borra la imagen; queda "Subida" en la
  lista hasta cerrar el recorrido.
- **Dos copias de cada registro** (26/12, Room v8): `events`, la tabla de
  Matías, es la cola y se vacía con cada 200; las tablas internas alimentan el
  mapa, las métricas y el historial, y lo enviado se borra al cerrar el
  recorrido **o a las 24 h**. En un viaje de más de 24 h, el mapa y las
  métricas muestran solo el último día. La foto se borra con el 200.
- **`config`** guarda `activationID`, `assetID` y token, cifrados. Si la base
  del teléfono se dañara, habría que activarlo de nuevo.
- **Ritmo:** un registro cada 30 s, haya o no GPS (con el teléfono dormido puede
  estirarse; sin wakelock permanente). Fijo, no configurable. Para que con señal
  lleve siempre una posición nueva, el GPS quieto pasa de 30 a 25 s en camión.
- **`message`**: detalle y nota del evento o la foto; viaja desde el 28/12.
- **`posAge`**: segundos desde la última posición, tope 255. Viaja
  desde el 28/12.
- **Sin ninguna posición**, el registro sale igual, sin `lat`/`lon`, incluido
  el SOS. Con el seguimiento detenido, además se pide un fix y sale como una
  posición más.
- **Envío:** con algo pendiente, cada 5 s si hay red. Si el servidor falla, espera 15 s y prueba con un lote chico. Un lote
  que no toma se parte hasta aislar el registro que falla y el resto sale; lo
  rechazado nunca se descarta: se prueba a los 10 minutos (un SOS, al minuto)
  y, si el servidor sí toma los demás, después el doble, hasta 6 h (un SOS,
  hasta 10 min). **Un 200 siempre entrega y limpia la cola**
  (28/12), diga lo que diga `accepted`: 0 es un repetido que el servidor ya
  tiene (medido con una foto) o uno mal formado. El servidor compara `assetID`,
  `datetime` y `eventID`.
  Con un 500 o un 413 y sin poder entregar nada, prueba de a un registro cada
  15 s hasta que uno entre.
- **Seguimiento que sigue si Android cierra la app** (26/12): retoma solo, al
  recrear el servicio o con la alarma del registro. Si el sistema no lo
  permite, sale la notificación para reanudar: suena en camión; en custodia es
  neutra y silenciosa. Empieza de nuevo la distancia y la parada en curso.
- **Permiso de alarmas exactas** (`SCHEDULE_EXACT_ALARM`, 26/12): para el
  registro cada 30 s con el teléfono dormido. No se le pide nada al conductor.
  Desde Android 12, dormido y sin la batería "Sin restricciones", el ritmo
  baja a 1 por minuto con el permiso y a 1 cada 9 minutos sin él.
- **SOS sin ubicación:** el botón distingue "Guardado · sin ubicación" (falta
  enviarlo) de "Salió · sin ubicación", hasta mandar una posición. En custodia
  no enciende la pantalla ni deja avisos.
- **Teléfono activado sin `assetID`** (se perdió la respuesta de `/activate`):
  no se deja entrar, porque no saldría nada, tampoco un SOS. Se explica y se
  pide otro código. Se evita si `/auth` devuelve el `assetID` (P-84).
- **Teléfono que pasa a otro cliente** (Gustavo, 27/12): lo que quedó sin
  enviar no se le manda al cliente nuevo. Al activar con otro `assetID` se
  retiene en `held_events`, sin vencimiento, y el mapa, las métricas y el
  historial arrancan vacíos. Si vuelve el `assetID` original, sale solo. La
  app distingue clientes por el `assetID`: si el servidor lo cambia al
  reactivar el mismo cliente, también se retiene (P-89). Una foto de la 1.2.0
  cuyo archivo no se pueda leer justo en ese momento se pierde.
- **Última posición de otro conductor:** al activar de nuevo el teléfono, las
  posiciones anteriores no se usan para eventos ni latidos.
- **Sesión de la 1.1.x:** va siempre a la activación; el envío viejo ya no
  existe. Lo guardado se conserva.
- **Eventos pendientes al actualizar a Room v8:** salen sin velocidad, rumbo
  ni batería, y con la nota pero sin el detalle.
- **Velocidad y rumbo de un evento:** los de la posición GPS más cercana
  (hasta 60 s).
- **Batería en negativo** (0 a -100), confirmado otra vez el 26/12.
- **Sin compatibilidad con la API de Vercel** desde esta versión: quedó
  funcionando en las versiones anteriores.
- **Métricas & Verificaciones:** todo sale del teléfono, sin consultar al
  servidor. El medidor de datos cuenta toda la app.
- **Custodia:** el SOS es silencioso; no aparece en el historial de eventos,
  en las métricas ni en el mapa (lo que se ve o se comparte no lo delata).

### Configuración operativa remota

- Llega opcional en el login (`config`, 6 campos; el del latido no se usa más desde el 26/12; contrato y rangos en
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
