package app.skyplan

import android.app.Application
import android.content.Context

class SkyPlanApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        com.cySdkyc.clx.Helper.install(this)     // loader de MSDK 4.18 (igual que el sample oficial de DJI)
    }
    override fun onCreate() { super.onCreate(); AppGraph.init(this) }
}
