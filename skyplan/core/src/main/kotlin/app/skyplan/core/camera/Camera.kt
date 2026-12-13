package app.skyplan.core.camera

import kotlin.math.hypot

/**
 * Perfil de cámara para fotogrametría. Convención: el ANCHO del sensor queda perpendicular
 * a la línea de vuelo (cámara en horizontal, gimbal siguiendo el rumbo de la aeronave).
 */
data class CameraProfile(
    val id: String,
    val displayName: String,
    val sensorWidthMm: Double,
    val sensorHeightMm: Double,
    /** Distancia focal REAL en mm (no la equivalente a 35 mm). */
    val focalLengthMm: Double,
    val imageWidthPx: Int,
    val imageHeightPx: Int,
    /** Intervalo mínimo entre disparos con la resolución indicada. */
    val minShotIntervalSec: Double,
    val maxCruiseSpeedMps: Double = 15.0,
    val notes: String = "",
) {
    init {
        require(sensorWidthMm > 0 && sensorHeightMm > 0 && focalLengthMm > 0) { "Sensor/focal inválidos en $id" }
        require(imageWidthPx > 0 && imageHeightPx > 0) { "Resolución inválida en $id" }
        require(minShotIntervalSec > 0 && maxCruiseSpeedMps > 0) { "Intervalo/velocidad inválidos en $id" }
    }

    val pixelPitchMm: Double get() = sensorWidthMm / imageWidthPx
    val megapixels: Double get() = imageWidthPx.toDouble() * imageHeightPx / 1e6
    val focalEquivalent35mm: Double get() = focalLengthMm * FULL_FRAME_DIAG_MM / hypot(sensorWidthMm, sensorHeightMm)

    companion object {
        const val FULL_FRAME_DIAG_MM = 43.2666

        /** Deriva la focal real desde la equivalente a 35 mm y la diagonal del sensor. */
        fun fromEquivalent(
            id: String, displayName: String,
            sensorWidthMm: Double, sensorHeightMm: Double, focalEquivMm: Double,
            imageWidthPx: Int, imageHeightPx: Int,
            minShotIntervalSec: Double, maxCruiseSpeedMps: Double = 15.0, notes: String = "",
        ) = CameraProfile(
            id, displayName, sensorWidthMm, sensorHeightMm,
            focalEquivMm * hypot(sensorWidthMm, sensorHeightMm) / FULL_FRAME_DIAG_MM,
            imageWidthPx, imageHeightPx, minShotIntervalSec, maxCruiseSpeedMps, notes,
        )
    }
}

/**
 * Catálogo interno. Valores NOMINALES: antes de producción valida cada uno contra el EXIF
 * (FocalLength, ExifImageWidth) de fotos reales y contra la calibración de Metashape/Pix4D.
 */
object CameraCatalog {
    private const val NOMINAL = "Valores nominales; validar con EXIF/calibración."

    val M2E_DUAL = CameraProfile.fromEquivalent(
        "m2e_dual", "Mavic 2 Enterprise Dual (1/2.3\", 12 MP)", 6.17, 4.55, 24.0, 4056, 3040, 2.0, 15.0, NOMINAL)
    val M2EA_48MP = CameraProfile.fromEquivalent(
        "m2ea_48mp", "Mavic 2 Enterprise Advanced (1/2\", 48 MP)", 6.40, 4.80, 24.0, 8000, 6000, 3.0, 15.0, NOMINAL)
    val M2EA_12MP = CameraProfile.fromEquivalent(
        "m2ea_12mp", "Mavic 2 Enterprise Advanced (1/2\", 12 MP binned)", 6.40, 4.80, 24.0, 4000, 3000, 2.0, 15.0, NOMINAL)
    val AIR_2S = CameraProfile(
        "air2s", "Air 2S (1\", 20 MP)", 13.2, 8.8, 8.38, 5472, 3648, 2.0, 15.0, NOMINAL)
    val AIR_3S_WIDE = CameraProfile.fromEquivalent(
        "air3s_wide", "Air 3S gran angular (1\", 50 MP)", 12.8, 9.6, 24.0, 8192, 6144, 2.5, 15.0,
        "Tamaño de sensor supuesto 4:3; $NOMINAL")
    val MAVIC_3 = CameraProfile(
        "mavic3", "Mavic 3 Hasselblad (4/3, 20 MP)", 17.3, 13.0, 12.29, 5280, 3956, 0.7, 15.0,
        "Obturador mecánico; $NOMINAL")
    val MAVIC_3E_WIDE = MAVIC_3.copy(id = "mavic3e_wide", displayName = "Mavic 3 Enterprise gran angular (4/3, 20 MP)")
    val MINI_4_PRO_48MP = CameraProfile.fromEquivalent(
        "mini4pro_48mp", "Mini 4 Pro (1/1.3\", 48 MP)", 9.68, 7.26, 24.0, 8064, 6048, 3.0, 12.0, NOMINAL)
    val MINI_4_PRO_12MP = CameraProfile.fromEquivalent(
        "mini4pro_12mp", "Mini 4 Pro (1/1.3\", 12 MP binned)", 9.68, 7.26, 24.0, 4032, 3024, 2.0, 12.0, NOMINAL)
    /** Perfil base editable para Mini 5 Pro: ajusta sensor/focal con `copy()` o `custom()`. */
    val MINI_5_PRO_DEFAULT = CameraProfile.fromEquivalent(
        "mini5pro", "Mini 5 Pro (perfil configurable)", 12.8, 9.6, 24.0, 8192, 6144, 2.5, 12.0,
        "Perfil CONFIGURABLE: sensor/focal por confirmar. $NOMINAL")

    val all: List<CameraProfile> = listOf(
        M2E_DUAL, M2EA_48MP, M2EA_12MP, AIR_2S, AIR_3S_WIDE, MAVIC_3, MAVIC_3E_WIDE,
        MINI_4_PRO_48MP, MINI_4_PRO_12MP, MINI_5_PRO_DEFAULT,
    )
    fun byId(id: String): CameraProfile? = all.firstOrNull { it.id == id }
}

/** Qué driver opera cada modelo. */
enum class DriverKind { MSDK_V4, MSDK_V5, WPML_EXPORT, SIMULATOR }

enum class DroneModel(val displayName: String, val driver: DriverKind, val cameras: List<CameraProfile>) {
    MAVIC_2_ENTERPRISE("DJI Mavic 2 Enterprise", DriverKind.MSDK_V4,
        listOf(CameraCatalog.M2E_DUAL, CameraCatalog.M2EA_48MP, CameraCatalog.M2EA_12MP)),
    AIR_2S("DJI Air 2S", DriverKind.MSDK_V4, listOf(CameraCatalog.AIR_2S)),
    MINI_4_PRO("DJI Mini 4 Pro", DriverKind.MSDK_V5,
        listOf(CameraCatalog.MINI_4_PRO_48MP, CameraCatalog.MINI_4_PRO_12MP)),
    MAVIC_3_ENTERPRISE("DJI Mavic 3 Enterprise", DriverKind.MSDK_V5, listOf(CameraCatalog.MAVIC_3E_WIDE)),
    MAVIC_3("DJI Mavic 3", DriverKind.WPML_EXPORT, listOf(CameraCatalog.MAVIC_3)),
    AIR_3S("DJI Air 3S", DriverKind.WPML_EXPORT, listOf(CameraCatalog.AIR_3S_WIDE)),
    MINI_5_PRO("DJI Mini 5 Pro", DriverKind.WPML_EXPORT, listOf(CameraCatalog.MINI_5_PRO_DEFAULT)),
}

data class Footprint(val acrossM: Double, val alongM: Double)

object Photogrammetry {
    /** GSD en m/px a una altura AGL dada (píxel cuadrado). */
    fun gsdM(cam: CameraProfile, aglM: Double) = aglM * cam.pixelPitchMm / cam.focalLengthMm

    fun aglForGsd(cam: CameraProfile, gsdM: Double) = gsdM * cam.focalLengthMm / cam.pixelPitchMm

    /** Huella en tierra: across = lado del ancho del sensor, along = lado del alto. */
    fun footprint(cam: CameraProfile, aglM: Double): Footprint {
        val g = gsdM(cam, aglM)
        return Footprint(g * cam.imageWidthPx, g * cam.imageHeightPx)
    }

    /** Velocidad máxima para que el arrastre en la imagen no supere [maxBlurPx] píxeles. */
    fun maxSpeedNoBlurMps(gsdM: Double, shutterSec: Double, maxBlurPx: Double = 0.5) =
        gsdM * maxBlurPx / shutterSec
}
