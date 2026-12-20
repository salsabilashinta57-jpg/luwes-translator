package id.luwes.translator

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Config.init(this)
    }
}
