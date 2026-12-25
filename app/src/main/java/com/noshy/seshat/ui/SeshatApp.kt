package com.noshy.seshat.ui

import android.app.Application
import android.os.Process
import com.noshy.seshat.BuildConfig

class SeshatApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // log first: if anything below throws, the breadcrumb is already on disk
        Diag.init(this)
        Diag.log("boot.application")
        Diag.crumb("app.start", "version" to BuildConfig.VERSION_NAME)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // write and die: starting an activity from a crashing process can compose during
            // teardown and produce a second, unrelated crash that hides this one
            Diag.writeCrash(this, e)
            try { previous?.uncaughtException(t, e) } catch (_: Throwable) { }
            Process.killProcess(Process.myPid())
        }
    }
}
