package com.greenbugx.ansimuz.app

import android.app.Application
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.greenbugx.ansimuz.music.MusicBackendClient

/**
 * Process-level owner of Chaquopy initialization and the ANSImuz Python music
 * backend client.
 *
 * Lifecycle rules:
 * - Activities, screens, ViewModels, navigation destinations, and services
 *   must access [musicBackend] instead of constructing their own instances.
 * - Python is initialized once here for the entire application process.
 */
class AnsimuzApplication : Application() {

    /**
     * Lazily obtained process-wide [MusicBackendClient] backed by Chaquopy and
     * the existing ANSImuz Python `providers.ytdlp` resolver.
     *
     * Accessing this property does not import Python modules or invoke the resolver
     * initialization happens asynchronously on [MusicBackendClient.initialize].
     */
    val musicBackend: MusicBackendClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        MusicBackendClient(this)
    }

    override fun onCreate() {
        super.onCreate()

        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(this))
        }
    }
}
