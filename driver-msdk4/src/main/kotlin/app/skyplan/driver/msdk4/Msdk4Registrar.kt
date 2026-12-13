package app.skyplan.driver.msdk4

// ⚠️ ESCRITO CONTRA LA API DOCUMENTADA DE DJI MSDK v4 (4.x). NO COMPILADO en el entorno de desarrollo del
// proyecto (el SDK no estaba disponible). Si algún nombre difiere en tu versión, el cambio es local a este módulo.

import android.content.Context
import dji.common.error.DJIError
import dji.common.error.DJISDKError
import dji.sdk.base.BaseComponent
import dji.sdk.base.BaseProduct
import dji.sdk.sdkmanager.DJISDKInitEvent
import dji.sdk.sdkmanager.DJISDKManager

/** Registro del SDK v4. Debe llamarse DESPUÉS de comprobar que DJI Fly/GO están cerrados (ver ConflictingApps). */
object Msdk4Registrar {
    @Volatile var registered = false
        private set
    @Volatile var productConnected = false
        private set

    fun register(context: Context, status: (String) -> Unit = {}) {
        DJISDKManager.getInstance().registerApp(context.applicationContext, object : DJISDKManager.SDKManagerCallback {
            override fun onRegister(error: DJIError?) {
                registered = error == DJISDKError.REGISTRATION_SUCCESS
                status(if (registered) "SDK v4 registrado" else "Registro fallido: ${error?.description}")
                if (registered) DJISDKManager.getInstance().startConnectionToProduct()
            }
            override fun onProductDisconnect() { productConnected = false; status("Producto desconectado") }
            override fun onProductConnect(product: BaseProduct?) { productConnected = true; status("Producto conectado: ${product?.model}") }
            override fun onProductChanged(product: BaseProduct?) = Unit
            override fun onComponentChange(key: BaseProduct.ComponentKey?, old: BaseComponent?, new: BaseComponent?) = Unit
            override fun onInitProcess(event: DJISDKInitEvent?, totalProcess: Int) = Unit
            override fun onDatabaseDownloadProgress(current: Long, total: Long) = Unit
        })
    }
}
