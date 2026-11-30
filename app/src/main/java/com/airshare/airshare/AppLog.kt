package com.airshare.airshare

import android.util.Log

object AppLog {
    fun w(tag: String, msg: String, e: Throwable? = null) {
        try {
            if (e != null) Log.w("AirShare/$tag", msg, e) else Log.w("AirShare/$tag", msg)
        } catch (_: Throwable) {
        }
    }
}
