# Instalar SkyPlan

SkyPlan se entrega como **proyecto fuente**: el APK hay que compilarlo una vez (no incluyo un `.apk` ya hecho porque
necesita el Android SDK, que no estaba disponible donde lo desarrollé). Hay tres caminos; elige uno.

> **Mavic 2 Enterprise / Air 2S:** sigue **GUIA_MAVIC2E_AIR2S.md** (necesitas el APK `msdk4`, que se compila por GitHub con tu App Key de DJI). El `SkyPlan-fly.apk` de abajo sirve para planificar, simular y exportar KMZ, pero **no vuela esos drones**.

## Opción 0 — APK ya generado (la más rápida)

En la entrega va **`SkyPlan-fly.apk`** (sabor `fly`: Mavic 3, Air 3S, Mini 5 Pro por KMZ + simulador). Cópialo al teléfono y ábrelo.
- Pide **Android 8.0 o superior** (este APK se armó sin Gradle y por eso su mínimo es la API 26; el de Gradle admite Android 7).
- Android pedirá permitir «instalar apps desconocidas» para tu gestor de archivos; Play Protect puede avisar que la app no está verificada: es normal, está firmada con una llave de pruebas.
- **No pude ejecutarlo en un teléfono ni en emulador.** Está verificado de forma estática (firma, recursos, clases, actividad de inicio), no en uso real. Si al abrirlo se cierra, dime el modelo de teléfono y la versión de Android.
- Si luego instalas un APK de GitHub/Gradle, tendrás que desinstalar este primero: están firmados con llaves distintas.

### Cómo se usa la pantalla (versión horizontal, estilo Maps Made Easy)

- **Toca el mapa** para marcar los vértices (círculos naranjas, el primero verde). Con 3 o más puntos la ruta aparece sola y se recalcula al cambiar cualquier parámetro.
- **Panel izquierdo:** área, distancia, velocidad, duración, baterías, imágenes, puntos y almacenamiento estimado.
- **Fichas superiores (toca para cambiar):** Tipo de misión (normal, doble 3D, corredor/eje, órbita) · Altitud · **Ángulo de cámara** (automático, -90° nadir, -45° oblicuo, 0° horizontal, +30° hacia arriba u otro valor) · Rotación · Superposición · Velocidad · Tiempo máx. · Desplazamiento.
- **Barra de estado:** 📱 batería del celular (siempre) · 🎮 mando · 🚁 dron · 🛰 satélites.
- **Abajo:** Buscar coordenadas, Mapa base (satélite/calles), Seguir (tu ubicación), Despegue, Elevación (SRTM o tu GeoTIFF). **Derecha:** Deshacer, Limpiar, Importar KML/SHP, Más, ▶ Volar.

**Baterías del dron y del mando:** solo se pueden leer con el SDK de DJI (versiones `msdk4`/`msdk5`, que necesitan compilarse por GitHub). En la versión `fly` aparecen en «—»; el celular sí se muestra siempre. Para Mavic 3, Air 3S y Mini 5 Pro, la batería del dron y del mando la muestra la propia app DJI Fly cuando ejecutas el KMZ.

## ¿Qué sabor instalar?

| Sabor | Para | Necesita |
|---|---|---|
| **`fly`** (recomendado para empezar) | Mavic 3, Air 3S, Mini 5 Pro (exporta KMZ para DJI Fly) + simulador | nada de DJI |
| `msdk5` | Mini 4 Pro (con RC-N2), Mavic 3 Enterprise: vuelo directo desde la app | App Key de DJI (v5) |
| `msdk4` | Mavic 2 Enterprise, Air 2S: vuelo directo desde la app | App Key de DJI (v4) |

`msdk4` y `msdk5` **no pueden ir en la misma app**; se instalan como apps separadas. Los tres sabores pueden coexistir en el teléfono.
El sabor `fly` es el que menos riesgo tiene de fallar al compilar; los otros dos dependen de los SDK de DJI y de que los nombres de su API
coincidan con tu versión (ver README §5).

## Camino A — Compilar en la nube (sin instalar nada en tu PC)

1. Crea un repositorio en GitHub y sube todo el contenido de esta carpeta.
2. Pestaña **Actions** → **Construir APK** → **Run workflow**.
3. Al terminar (unos 10 min), abre la ejecución y descarga `SkyPlan-fly` desde **Artifacts**; contiene el `.apk`.
4. Pásalo al teléfono/control y ábrelo (Android pedirá permitir «instalar apps desconocidas» para tu gestor de archivos).

Para `msdk4`/`msdk5`: en el repositorio, *Settings → Secrets → Actions*, crea `DJI_APP_KEY_V4` / `DJI_APP_KEY_V5`.

## Camino B — Script en tu PC (compila e instala por USB)

Requisitos: **JDK 17+** ([adoptium.net](https://adoptium.net)) y **Android Studio** instalado y abierto una vez (trae el SDK).
En el teléfono: *Ajustes → Opciones de desarrollador → Depuración USB* (actívala y acepta la huella al conectar el cable).

```
Windows :  doble clic en instalar.bat            (o:  instalar.bat msdk5)
Linux/Mac: ./instalar.sh                         (o:  ./instalar.sh msdk5)
```

El script verifica requisitos, compila (la primera vez tarda por las descargas), copia el APK a `salida/SkyPlan-<sabor>.apk`,
lo instala con `adb` y abre la app. `--check` solo comprueba requisitos. Sin teléfono conectado igualmente deja el APK en `salida/`.
(`instalar.sh` está probado en sus comprobaciones; `instalar.bat` no pude ejecutarlo en Windows.)

## Camino C — Android Studio

*File → Open* esta carpeta → espera la sincronización → en *Build Variants* elige `flyRelease` (o `msdk5Release`/`msdk4Release`) → ▶ con el teléfono conectado.

## Acceso directo en la pantalla

- Al instalar, el icono (dron azul) aparece **en el menú de aplicaciones**.
- Dentro de la app, botón **«Acceso directo»** (barra de botones del panel inferior): pide al lanzador que lo ponga en la pantalla de inicio (Android 8+).
- Si tu lanzador no lo permite: menú de apps → mantén pulsado el icono → arrástralo a la pantalla.
- Pulsación larga sobre el icono: atajo **«Simulación»** (abre la app con el modo simulación marcado).

## Control remoto con pantalla (DJI RC 2 y similares)

Es un Android: instala igual por USB con `adb install -r salida/SkyPlan-<sabor>.apk` (activa depuración USB en el control).
Con RC-N2/N3 la app corre en tu teléfono, que va conectado al control.

## Firma

Sin configurar nada, el APK se firma con la llave de **depuración**: sirve para instalar en tus equipos, no para publicar en Play Store.
Para usar tu propia llave: `keytool -genkeypair -v -keystore skyplan.keystore -alias skyplan -keyalg RSA -keysize 2048 -validity 10000`
y en `~/.gradle/gradle.properties`: `SKYPLAN_KEYSTORE`, `SKYPLAN_KEYSTORE_PASSWORD`, `SKYPLAN_KEY_ALIAS`, `SKYPLAN_KEY_PASSWORD`.
Guarda esa llave: si la pierdes no podrás actualizar la app instalada sin desinstalarla.

## Problemas típicos

- **El workflow de GitHub falla**: abre la ejecución fallida → clic en el trabajo «build» → expande el paso en rojo y copia las líneas que empiezan por `e: file:///` (errores de Kotlin) o el bloque «What went wrong:». Con eso se corrige. Los informes completos quedan en el artefacto «informes-de-error».

- **«No se encontró el Android SDK»**: abre Android Studio una vez (descarga el SDK) o define `ANDROID_HOME`.
- **Gradle pide aceptar licencias**: Android Studio → *SDK Manager* → acepta, o `sdkmanager --licenses`.
- **Falla un sabor msdk4/msdk5 por clases de DJI**: usa `fly`, y revisa README §5 (los drivers están escritos sin poder compilar contra el SDK real).
- **«App no instalada»**: ya hay otra versión firmada con otra llave; desinstálala y repite.
