package app.skyplan

import android.app.Application

class SkyPlanApp : Application() {
    override fun onCreate() { super.onCreate(); AppGraph.init(this) }
}
