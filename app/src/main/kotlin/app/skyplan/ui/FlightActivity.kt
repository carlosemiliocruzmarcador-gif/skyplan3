package app.skyplan.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import app.skyplan.AppGraph
import app.skyplan.SdkDrivers
import app.skyplan.core.drone.*
import app.skyplan.core.planner.FlightPlan
import app.skyplan.platform.AndroidConflictChecker
import app.skyplan.platform.AppKey
import app.skyplan.platform.MyLocation
import app.skyplan.platform.PhoneBattery
import kotlin.concurrent.thread
import java.io.Closeable

/**
 * Vuelo: checklist, telemetría en vivo, FPV, y el flujo multi-batería
 * (batería crítica → pausa + guardar punto exacto + RTH → cambio → reanudar desde ese punto).
 */
class FlightActivity : Activity() {
    private var session: MissionSession? = null
    private var plan: FlightPlan? = null
    private var video: Closeable? = null
    private lateinit var fpv: TextureView
    private lateinit var telemetryTv: TextView
    private lateinit var stateTv: TextView
    private lateinit var checkTv: TextView
    private lateinit var batteryTv: TextView
    private lateinit var phone: PhoneBattery
    private var lastTelemetry: Telemetry? = null
    @Volatile private var connected = false
    private val handler = Handler(Looper.getMainLooper())
    private var simTicker: Runnable? = null
    private var batteryReturnPercent = 30

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val controller = AppGraph.controller
        val p = AppGraph.plan
        if (controller == null || p == null) { finish(); return }
        plan = p

        val launcher: (suspend () -> Unit) -> Unit = { b -> Async.launch({ post { checkTv.text = "Error: ${it.message}" } }) { b() } }
        val cfg = SessionConfig(returnBatteryPercent = batteryReturnPercent)
        val restoreId = AppGraph.restoreMissionId
        val s = (if (restoreId != null) MissionSession.restore(restoreId, controller, AppGraph.store, launcher, cfg) else null)
            ?: MissionSession("m${System.currentTimeMillis()}", "Misión ${java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.ROOT).format(java.util.Date())}", p, controller, AppGraph.store, launcher, cfg)
        session = s; AppGraph.session = s
        phone = PhoneBattery(this) { _, _ -> renderBatteries() }
        // El checklist también exige batería suficiente en el celular
        s.inputsEnricher = { it.copy(phoneBatteryPercent = phone.percent.takeIf { p -> p >= 0 }, phoneCharging = phone.charging) }
        s.onTelemetry = { t -> post { renderTelemetry(t, s) } }
        s.onStateChanged = { st -> post { stateTv.text = "Estado: $st"; if (st == MissionState.AWAITING_BATTERY_SWAP) askBatterySwap() } }

        fpv = TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    if (AppGraph.simulation == null) video = runCatching { SdkDrivers.attachVideo(this@FlightActivity, st, w, h) }.getOrNull()
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { video?.close(); video = null; return true }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
            }
        }
        telemetryTv = label("—", 15f).apply { typeface = android.graphics.Typeface.MONOSPACE }
        stateTv = label("Estado: ${s.state}", 16f, bold = true)
        checkTv = label("Pulsa «Conectar» (con DJI Fly cerrado).")
        batteryTv = label("📱 —   🎮 —   🚁 —   🛰 —", 17f, bold = true)

        val panel = column().apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            addView(stateTv); addView(batteryTv); addView(telemetryTv); addView(checkTv)
            addView(row(button("Conectar") { connect() }, button("Iniciar") { startMission() }))
            addView(row(button("Pausa + RTH") { Async.launch { s.pauseAndReturn() } }, button("Reanudar (batería nueva)") { resume() }))
            addView(row(button("Cerrar DJI Fly…") { startActivity(AndroidConflictChecker.appInfoIntent("dji.go.v5")) },
                button("Acceso a uso…") { startActivity(AndroidConflictChecker.usageAccessIntent()) }))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(fpv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(ScrollView(this@FlightActivity).apply { addView(panel) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        })

        AppGraph.simulation?.let { sim -> startSimTicker(sim) }
        if (AppGraph.simulation != null) checkTv.text = "SIMULACIÓN ×10: sin dron real. «Conectar» no es necesario."
    }

    private fun post(b: () -> Unit) = AppGraph.ui(b)

    private fun connect() {
        val ctl = AppGraph.controller ?: return
        if (AppGraph.simulation != null) { Async.launch { ctl.connect() }; return }
        if (!MyLocation.hasPermission(this)) { MyLocation.request(this, REQ_LOC); checkTv.text = "El SDK de DJI necesita el permiso de ubicación. Concédelo y pulsa «Conectar» otra vez."; return }
        if (SdkDrivers.flavorName != "fly" && !AppKey.isPresent(this)) {
            checkTv.text = "⚠ App Key de DJI: ${AppKey.describe(this)}.\n\nEste APK no puede activar el SDK. En GitHub crea el secreto DJI_APP_KEY_V4 (Settings → Secrets and variables → Actions → pestaña «Secrets», botón «New repository secret») y vuelve a ejecutar «Construir APK». Debe ser la clave de la app con paquete ${packageName}."
            return
        }
        val report = AndroidConflictChecker.check(this)
        if (report.conflicts.isNotEmpty()) { checkTv.text = "Cierra primero: ${report.conflicts.joinToString()} (están en primer plano)."; return }
        checkTv.text = if (report.verified) "Sin apps DJI en conflicto. Registrando SDK…"
        else "No puedo verificar apps en uso (falta «Acceso a uso»). Cierra DJI Fly manualmente. Registrando SDK…" +
            (if (report.installed.isNotEmpty()) "\nInstaladas: ${report.installed.joinToString()}" else "")
        SdkDrivers.registerSdk(this) { msg -> post { checkTv.text = msg + "\n(App Key: ${AppKey.describe(this)}, paquete $packageName)" } }
        // El producto tarda unos segundos en aparecer tras el registro: reintenta hasta 10 veces EN UN HILO DE FONDO (no bloquear la pantalla)
        thread(name = "skyplan-connect") {
            Async.launch({ post { checkTv.text = "Error al conectar: ${it.message}" } }) {
                for (i in 1..10) {
                    if (ctl.connect().isSuccess) { connected = true; post { checkTv.text = "Dron conectado" }; return@launch }
                    Thread.sleep(2000)
                }
                post { checkTv.text = "No se encontró aeronave (¿mando encendido, cable USB y app DJI cerrada?)" }
            }
        }
    }

    private fun startMission() {
        val s = session ?: return
        if (AppGraph.simulation == null && !connected) { checkTv.text = "Primero pulsa «Conectar» y espera «Dron conectado»."; return }
        if (AppGraph.simulation == null && s.state != MissionState.RUNNING) {
            AlertDialog.Builder(this).setTitle("Despegue automático")
                .setMessage("El dron despegará SOLO al iniciar y volará la ruta. Antes de seguir:\n• Zona despejada y a la vista.\n• Mando encendido, interruptor en modo P, con la mano lista en el botón RTH.\n• DJI Fly cerrado y batería suficiente.")
                .setPositiveButton("Despegar e iniciar") { _, _ -> doStart(s) }.setNegativeButton("Cancelar", null).show()
        } else doStart(s)
    }

    private fun doStart(s: MissionSession) {
        val conflicts = if (AppGraph.simulation != null) emptyList() else AndroidConflictChecker.check(this).conflicts
        Async.launch({ post { checkTv.text = "Error: ${it.message}" } }) {
            val r = s.start(conflicts)
            post {
                checkTv.text = when (r) {
                    StartResult.Started -> "Misión en curso"
                    is StartResult.Blocked -> "Checklist NO superado:\n" + r.report.checks.joinToString("\n") { (if (it.passed) "✔ " else "✘ ") + it.name + ": " + it.detail }
                    is StartResult.Failed -> "Fallo: ${r.message}"
                    else -> r.toString()
                }
            }
        }
    }

    private fun resume() {
        val s = session ?: return
        val conflicts = if (AppGraph.simulation != null) emptyList() else AndroidConflictChecker.check(this).conflicts
        AppGraph.simulation?.let { if (!it.isFlying && it.batteryPercent < 80) it.swapBattery(100.0) }
        Async.launch({ post { checkTv.text = "Error: ${it.message}" } }) {
            val r = s.resumeAfterBatterySwap(conflicts)
            post {
                checkTv.text = when (r) {
                    StartResult.Started -> "Misión reanudada (ciclo de batería ${s.currentBatteryCycle})"
                    StartResult.AlreadyComplete -> "La misión ya estaba completa"
                    is StartResult.Blocked -> "Checklist NO superado:\n" + r.report.failed.joinToString("\n") { "✘ ${it.name}: ${it.detail}" }
                    is StartResult.Failed -> "Fallo: ${r.message}"
                    else -> r.toString()
                }
            }
        }
    }

    private fun askBatterySwap() {
        val s = session ?: return
        AlertDialog.Builder(this).setTitle("Dron en tierra")
            .setMessage("Última foto confirmada: #${s.lastCapturedShotIndex}. Cambia la batería y pulsa «Reanudar»; continuará desde ese punto exacto.")
            .setPositiveButton("OK", null).show()
    }

    private fun renderTelemetry(t: Telemetry, s: MissionSession) {
        lastTelemetry = t
        val total = plan?.shots?.size ?: 0
        telemetryTv.text = String.format(java.util.Locale.ROOT,
            "Alt %5.1f m   Vel %4.1f m/s   WP %d\nFoto estimada %d/%d   Ciclo de batería %d",
            t.altitudeM, t.speedMps, t.targetWaypointIndex, s.lastCapturedShotIndex + 1, total, s.currentBatteryCycle)
        renderBatteries()
    }

    /** 📱 celular · 🎮 mando · 🚁 dron · 🛰 satélites. Rojo si algún nivel es bajo. */
    private fun renderBatteries() {
        val t = lastTelemetry
        fun pct(v: Int?) = if (v == null || v < 0) "—" else "$v%"
        val ph = phone.percent
        val phoneTxt = pct(ph) + if (phone.charging) "⚡" else ""
        batteryTv.text = "📱 $phoneTxt   🎮 ${pct(t?.rcBatteryPercent)}   🚁 ${pct(t?.batteryPercent)}   🛰 ${t?.gnssSatellites ?: "—"}"
        val low = (ph in 0..24 && !phone.charging) || (t != null && ((t.rcBatteryPercent in 0..29) || (t.batteryPercent in 0..29)))
        batteryTv.setTextColor(if (low) android.graphics.Color.rgb(255, 90, 90) else android.graphics.Color.BLACK)
    }

    private fun startSimTicker(sim: SimulatedDroneController) {
        val r = object : Runnable { override fun run() { sim.advance(1.0); handler.postDelayed(this, 100) } }
        simTicker = r; handler.post(r)
    }

    override fun onResume() { super.onResume(); if (::phone.isInitialized) phone.start() }
    override fun onPause() { super.onPause(); if (::phone.isInitialized) phone.stop() }

    override fun onDestroy() {
        super.onDestroy()
        simTicker?.let { handler.removeCallbacks(it) }
        video?.close()
        // La sesión queda en AppGraph: un giro de pantalla o volver atrás no interrumpe la misión.
    }

    private companion object { const val REQ_LOC = 21 }
}
