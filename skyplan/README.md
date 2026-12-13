# SkyPlan — planificación y captura fotogramétrica con drones DJI (Android / Kotlin)

Proyecto integrado: planificación (2D, 3D, corredor, órbita), DEM, importadores, caché offline, tres drivers
(MSDK v4, MSDK v5, exportador KMZ/WPML para DJI Fly), checklist, multi-batería con persistencia SQLite,
telemetría + FPV y auditoría post-vuelo.

## 0. Estado real de cada pieza (léelo antes de compilar)

| Pieza | Estado |
|---|---|
| `core`, `wpml` (motor, DEM, importadores, sesión, simulador, exportador) | ✅ **Compilado y probado**: 45 tests JVM (37 + 8), incluido un vuelo simulado completo con cambio de batería |
| `app`, sabor `fly` (UI, SQLite, KMZ→Descargas, detección de apps DJI, DEM, flujo de vuelo, mapa) | 🟡 **Compila entero** (android.jar API 33 + fuentes de osmdroid); **no ejecutado** en dispositivo ni con Gradle/AGP |
| `app/map/OsmMapSurface.kt` (osmdroid 6.1.20) | 🟡 Compila contra el código fuente real de osmdroid; no ejecutado. Descarga masiva de mapa: el servidor estándar de OSM la prohíbe (ver abajo) |
| `driver-msdk4`, `driver-msdk5` | 🔴 Escritos contra la API documentada de DJI, **sin compilar** (los SDK no estaban disponibles) |
| Gradle (`*.kts`, `libs.versions.toml`, wrapper 8.9) | 🔴 Sin ejecutar; versiones de DJI por verificar |
| Pantalla principal horizontal (mapa completo, fichas de parámetros, ángulo de cámara, baterías del celular/mando/dron) | 🟡 Compila; probada solo en simulación lógica, no en pantalla real. Batería de dron/mando: solo con sabores SDK |
| `SkyPlan-fly.apk` (generado sin Gradle con `herramientas/construir_apk_sin_gradle.sh`) | 🟡 Firma v2/v3 válida, recursos alineados, clases presentes, build reproducible; **no ejecutado** en dispositivo; requiere Android 8+ |
| Driver v4 (`Msdk4Controller`: waypoints nativos en M2E, virtual stick en Air 2S, despegue/RTH) | 🟡 Nombres de API verificados contra la referencia oficial de DJI; compila contra una réplica de esa API; **no compilado con el SDK real ni probado con dron** |
| `VirtualStickPilot` + `AxisProbe` (piloto del Air 2S) | ✅ Probado en simulación (9 pruebas) |
| Instaladores (`instalar.sh`, `instalar.bat`, GitHub Actions) y sabor `fly` | 🟡 `instalar.sh` probado en sus comprobaciones; `.bat` y el workflow sin ejecutar; el APK **no está compilado** (sin Android SDK en mi entorno) |

Primer paso en Android Studio: sincroniza Gradle y compila `msdk5Debug` (o `msdk4Debug`). Los errores esperables están
confinados a `driver-*` y `OsmMapSurface.kt` (nombres de clase/método del SDK que cambien entre versiones).

## Instalación

Ver **INSTALAR.md**: tres caminos (compilar en la nube con GitHub Actions, `instalar.bat` / `instalar.sh` por USB, o Android Studio), icono de la app y botón «Acceso directo». Hay tres sabores: `fly` (sin SDK de DJI, el más seguro de compilar), `msdk5` y `msdk4`.

## 1. Estructura

```
skyplan/
├─ core/  (JVM)   model · camera (catálogo + GSD) · terrain (SRTM, GeoTIFF) · planner (área/corredor/órbita/resume)
│                 io (KML/KMZ/SHP) · offline (teselas, SRTM) · postflight (EXIF/XMP) · drone (contrato, sesión, simulador)
├─ wpml/  (JVM)   WpmlExporter (.kmz) · WpmlExportController (driver «Fly»)
├─ driver-msdk4/  Msdk4Controller (troza en misiones de ≤99 wp y las encadena) · Msdk4Video (FPV)
├─ driver-msdk5/  Msdk5Controller (ejecuta el MISMO KMZ de :wpml) · Msdk5Video
└─ app/           main: UI, AppGraph, SQLite, plataforma · src/msdk4 y src/msdk5: Application + SdkDrivers por sabor
```

## 2. Un APK por SDK (no mezclar v4 y v5)

Ambos SDK empaquetan `.so` propios (+ duplicados como `libc++_shared.so`), reclaman el accesorio USB y exigen su propio
`Helper.install()`. Un `pickFirst` solo oculta el choque. Por eso hay dos sabores (`msdk4`, `msdk5`, con `applicationId`
distinto porque la App Key va atada al id), los drivers usan el SDK en `compileOnly` y el código común solo conoce
`SdkDriverProvider`. El exportador WPML y el simulador viajan en ambos. Si eliges un modelo del otro SDK, la app lo dice.

Claves: `DJI_APP_KEY_V4` / `DJI_APP_KEY_V5` en `~/.gradle/gradle.properties`. Mini 4 Pro funciona con RC-N2 según DJI
(verifica RC-N3). La primera activación necesita internet.

## 3. Flujo de uso

1. **Área**: dibuja en el mapa o importa `.kml/.kmz/.shp` (o `.zip` con shp). Polígonos con huecos: se usa el exterior y se avisa.
   Shapefiles proyectados se rechazan con instrucción de reproyectar a WGS84.
2. **Parámetros**: GSD o AGL, solapes, patrón, DEM, despegue simulado (modo «despegue» + toque).
3. **Planificar**: líneas, fotos, velocidad (y qué la limita), baterías estimadas, avisos.
4. **Sin internet**: el mapa base se guarda solo en el teléfono al verlo con internet (caché pasiva de osmdroid; el servidor estándar de OSM no permite descarga masiva, el botón solo funciona con un proveedor que lo permita). «Caché offline» descarga además SRTM (dataset abierto «skadi» de AWS); «DEM GeoTIFF» importa el tuyo
   (geográfico, 1 banda, sin comprimir o Deflate, en franjas; si no, la app te dice qué `gdal_translate/gdalwarp` usar).
5. **Exportar / Volar**:
   - *KMZ→Fly* (Mavic 3, Air 3S, Mini 5 Pro): guarda `.kmz` en Descargas/SkyPlan. Usa «Perfil DJI Fly…» una vez por modelo
     (lee los identificadores reales de un KMZ exportado por Fly).
   - *SDK*: pantalla de vuelo → Conectar (comprueba apps DJI **antes** de registrar el SDK) → Iniciar (checklist) → telemetría/FPV.
   - *Simulación*: mismo flujo sin dron, ×10 de velocidad.
6. **Multi-batería**: al llegar al % crítico (30 % por defecto) pausa, calcula y guarda el punto exacto (SQLite), hace RTH; tras el cambio
   «Reanudar» sube un plan que arranca en la siguiente foto (repite 1 foto de seguridad). Sobrevive a cierres de la app («Misiones…»).
7. **Post-vuelo**: `PostFlightAudit` (core) compara las fotos de la microSD con el plan: huecos, sin GPS EXIF, sin XMP. Es de **solo lectura**:
   no toca los JPG, así EXIF/XMP llegan intactos a Metashape/Pix4D/WebODM. (Aún sin pantalla: se llama desde código.)

## 4. Verificado con tests (JVM)

Geometría y GSD; serpentín/rumbo óptimo/cóncavos; terreno con AGL constante; resume exacto; corredor/órbita; velocidad límite;
KML/KMZ/SHP (incluye XXE bloqueado); GeoTIFF (sin compresión, Deflate, predictor 2, float32, rechazo de proyectados); SRTM;
teselas XYZ; descarga SRTM; EXIF GPS + XMP DJI; auditoría de huecos; códec de plan sin pérdidas; checklist (satélites estrictamente > 10);
**vuelo simulado completo con corte por batería, cambio y reanudación cubriendo el 100 % de las fotos**, y reinicio de app a mitad de misión.

## 5. Lo que debes validar en campo

1. **WPML/Fly**: `droneEnumValue`/`payloadEnumValue` de Mavic 3, Air 3S y Mini 5 Pro (usa «Perfil DJI Fly…»); si Fly respeta `multipleDistance`
   (si no: «Foto en cada waypoint»); límite de waypoints de Fly (99 supuesto); cómo cargar el KMZ en Fly (ruta `Android/data/dji.go.v5/files/waypoint/<UUID>/`
   observada por la comunidad; desde Android 11 requiere MTP/Shizuku/adb).
2. **v4**: nombres exactos de `shootPhotoDistanceInterval`, `setStorageStateCallBack`, y el filtro USB del manifest (copia el del sample de tu versión).
3. **v5**: claves de telemetría, estados de `WaypointMissionExecuteState` (se comparan por nombre), almacenamiento microSD (hoy «no verificable»).
4. **Detección de DJI Fly**: Android no deja ver procesos ajenos; se usa «Acceso a datos de uso». Sin él, la app avisa y pide cerrar Fly a mano.
5. Catálogo de cámaras **nominal**: valida focal/sensor con el EXIF y la calibración de Metashape.

## 6. Pendiente / límites

Servicio en primer plano para que la sesión no dependa de la Activity; pantalla de auditoría post-vuelo; descomposición en celdas para
polígonos muy cóncavos; corrección de huella oblicua (gimbal −75°); contador real de fotos por evento de cámara (hoy se estima por posición);
SRTM es modelo de superficie (±10–16 m). Cumple la normativa local de drones (p. ej. DGAC); el motor avisa si AGL > 120 m.
