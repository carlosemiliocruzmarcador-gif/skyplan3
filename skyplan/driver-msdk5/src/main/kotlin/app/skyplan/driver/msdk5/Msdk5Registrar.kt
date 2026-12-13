package app.skyplan.driver.msdk5

// ⚠️ ESCRITO CONTRA LA API DOCUMENTADA DE DJI MSDK v5 (5.x, probado en el diseño con 5.13–5.18). NO COMPILADO con
// el SDK real. Los tipos de enumeración se comparan por nombre para tolerar renombrados entre versiones menores.

import android.content.Context
import dji.v5.common.error.IDJIError
import dji.v5.common.register.DJISDKInitEvent
import dji.v5.manager.SDKManager
import dji.v5.manager.interfaces.SDKManagerCallback

object Msdk5Registrar {
    @Volatile var registered = false
        private set
    @Volatile var productConnected = false
        private set

    /** Debe llamarse con DJI Fly cerrado. Necesita internet la primera vez (activación de la App Key). */
    fun init(context: Context, status: (String) -> Unit = {}) {
        SDKManager.getInstance().init(context.applicationContext, object : SDKManagerCallback {
            override fun onRegisterSuccess() { registered = true; status("SDK v5 registrado") }
            override fun onRegisterFailure(error: IDJIError?) { registered = false; status("Registro fallido: ${error?.description()}") }
            override fun onProductConnect(productId: Int) { productConnected = true; status("Producto conectado ($productId)") }
            override fun onProductDisconnect(productId: Int) { productConnected = false; status("Producto desconectado") }
            override fun onProductChanged(productId: Int) = Unit
            override fun onInitProcess(event: DJISDKInitEvent?, totalProcess: Int) {
                if (event == DJISDKInitEvent.INITIALIZE_COMPLETE) SDKManager.getInstance().registerApp()
            }
            override fun onDatabaseDownloadProgress(current: Long, total: Long) = Unit
        })
    }
}
