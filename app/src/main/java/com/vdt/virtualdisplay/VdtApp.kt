package com.vdt.virtualdisplay

import android.app.Application
import android.util.Log
import rikka.shizuku.Shizuku

class VdtApp : Application() {

    companion object {
        const val TAG = "VdtApp"
    }

    override fun onCreate() {
        super.onCreate()
        try {
            Shizuku.addBinderReceivedListenerSticky { }
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku init failed", e)
        }
    }
}
