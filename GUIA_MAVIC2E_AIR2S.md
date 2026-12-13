# SkyPlan con Mavic 2 Enterprise y Air 2S (SDK v4 de DJI)

Los dos drones se manejan con el **SDK v4**, pero no vuelan igual:

| | Mavic 2 Enterprise | Air 2S |
|---|---|---|
| Cómo ejecuta la ruta | **Misión de waypoints nativa** del dron (máx. 99 puntos por tramo; SkyPlan encadena los tramos solo) | **Virtual stick**: la app pilota enviando órdenes de velocidad. DJI no da waypoints nativos al Air 2S en este SDK |
| Precisión de la línea | Muy buena (la lleva el dron) | Buena, pero depende de que celular, cable y app sigan funcionando todo el vuelo |
| Fotos | El dron dispara por distancia | La app dispara por posición (adelanta el disparo por la latencia de la cámara) |
| Si falla la app | El dron sigue la misión | El dron se queda en vuelo estacionario; usa RTH del mando |

## Paso 1 — App Key de DJI (gratis, una vez)

1. Entra en <https://developer.dji.com>, crea tu cuenta y confirma el correo.
2. *User Center → Apps → Create App*: tipo **Android**, nombre «SkyPlan», **Package Name: `app.skyplan.v4`** (debe ser exactamente ese).
3. Confirma el correo de activación de la app y copia la **App Key**.
   *(No pude comprobar el portal de DJI desde aquí: si ya no te deja crear claves para el SDK v4, avísame.)*

## Paso 2 — Obtener el APK `SkyPlan-msdk4`

1. Sube el proyecto a GitHub (incluida la carpeta oculta `.github`).
2. *Settings → Secrets and variables → Actions → New repository secret*: nombre **`DJI_APP_KEY_V4`**, valor tu App Key.
3. *Actions → Construir APK → Run workflow*. Al terminar (10–15 min), en *Artifacts* descarga **`SkyPlan-msdk4`**.
4. Si falla: abre el trabajo `msdk4`, copia las líneas `e: file:///…` o «What went wrong» y envíamelas. El código del driver v4 está comprobado contra la referencia oficial de DJI, pero **no se ha podido compilar con el SDK real**, así que el primer intento puede necesitar un ajuste.

## Paso 3 — Instalar y probar SIN volar

1. Instala el APK en el Samsung A53 o el Redmi Note 11 Pro (permite «instalar apps desconocidas»).
2. En ⚙ *Más* activa **Modo simulación**, marca un área, pulsa ▶ y comprueba todo el flujo (checklist, telemetría, corte por batería, reanudar).

## Paso 4 — Primer vuelo real (campo abierto, sin gente ni obstáculos)

1. Cierra **DJI Fly / DJI GO** por completo. Mando encendido, **interruptor en modo P**, celular conectado por cable al mando.
2. Abre SkyPlan → marca un área **pequeña** (≈ 50 × 50 m), altura 40–60 m → ▶ *Volar* → *Conectar* (concede ubicación; la primera vez necesita internet para activar la clave).
3. Cuando salgan 🚁 y 🛰, pulsa *Iniciar*. Pasa el checklist (brújula, > 10 satélites, microSD, batería ≥ 80 %, mando ≥ 30 %, celular ≥ 25 %) y confirma el **despegue automático**.
4. El dron despega, **sube a 6–15 m y hace una prueba de ejes** (se mueve unos 2–3 m hacia el norte). Si los ejes no coinciden, la app **cancela y el dron queda estacionario**; si están cruzados, los corrige sola. Después sigue la ruta.
5. **Mano en el botón RTH del mando durante todo el vuelo.** Es el freno de emergencia (también puedes sacar el interruptor de modo P).
6. Con el nivel de batería crítico (30 % por defecto) pausa, regresa y guarda la última foto; con batería nueva usa *Reanudar* y continúa en el punto exacto.

## Qué hace la app por seguridad
- Fija la altura de regreso (RTH) 15 m por encima del punto más alto de la ruta (mínimo 30 m).
- Si la telemetría se corta > 1,5 s mantiene posición; > 4 s aborta y regresa.
- Con Air 2S, al terminar la ruta o ante un error ordena el regreso a casa.
- No dispara fotos mientras gira o transita entre líneas, y respeta el intervalo mínimo de la cámara.

## Estado de verificación (sé claro con esto antes de volar)
- ✅ **Probado en simulación:** el piloto del Air 2S (retardo, viento, telemetría atrasada): todas las fotos una sola vez, error lateral < 2,5 m, pausa, reanudación, terreno, prueba de ejes.
- ✅ Nombres de la API v4 verificados contra la referencia oficial; el driver compila contra una réplica de esa API.
- ❌ **No probado con un dron real ni con el SDK real.** Los ejes del virtual stick tienen una peculiaridad documentada por DJI (`pitch` = este, `roll` = norte en marco suelo); la prueba de ejes existe justo por eso.
- ❌ El Air 2S por virtual stick requiere que el celular no se bloquee ni cambie de app (la pantalla queda encendida sola). Una llamada entrante podría interrumpir el control.
- Cumple la normativa local (DGAC): línea de vista, altura máxima y zonas restringidas.

## Problemas comunes
- **«Registro fallido: The app key was not provided»**: el APK se compiló **sin** App Key. La app ahora lo detecta y te lo dice («App Key: VACÍA»). Arreglo: en GitHub, *Settings → Secrets and variables → Actions →* pestaña **Secrets** (no «Variables») → *New repository secret*, nombre exacto **`DJI_APP_KEY_V4`**, valor = la clave (sin espacios). Luego *Actions → Construir APK → Run workflow* de nuevo (los APK ya compilados no se actualizan solos) y reinstala el nuevo.
- **«Registro fallido» con otro texto** (clave inválida / paquete no coincide): la clave debe ser de una app creada con el paquete **`app.skyplan.v4`**; la app muestra el paquete y los últimos 4 caracteres de la clave para que lo compares con el portal de DJI. El primer registro necesita internet.
- **No encuentra el dron**: DJI Fly abierta, cable de datos, o mando sin vincular al dron.
- **«No se pudo activar el virtual stick»**: mando fuera del modo P o sin GPS.
