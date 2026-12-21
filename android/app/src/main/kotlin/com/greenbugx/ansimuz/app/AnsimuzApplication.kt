package com.greenbugx.ansimuz.app

import android.app.Application
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.greenbugx.ansimuz.music.MusicBackendClient
import com.greenbugx.ansimuz.runtime.quickjs.ChaquopyQuickJSRuntime
import com.greenbugx.ansimuz.runtime.quickjs.QuickJSRuntime

/**
 * Process-level owner of Chaquopy initialization, the ANSImuz Python music
 * backend client, and the experimental QuickJS Python runtime.
 *
 * Lifecycle rules:
 * - Activities, screens, ViewModels, navigation destinations, and services
 *   must access [musicBackend] (or [quickJsRuntime] while retained for
 *   experimental runtime tests) instead of constructing their own instances.
 * - UI components and ViewModels must never call [QuickJSRuntime.closeAsync].
 * - [closeAsync] is intentionally not called from [onTerminate], because that
 *   callback is not reliably invoked in production Android processes, the OS
 *   reclaims process resources on termination.
 */
class AnsimuzApplication : Application() {

    /**
     * Lazily obtained process-wide [MusicBackendClient] backed by Chaquopy and
     * the existing ANSImuz Python `providers.ytdlp` resolver.
     *
     * Accessing this property does not import Python modules or invoke the
     * resolver and initialization happens asynchronously on [MusicBackendClient.initialize].
     */
    val musicBackend: MusicBackendClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        MusicBackendClient(this)
    }

    /**
     * Lazily obtained process-wide [QuickJSRuntime] singleton (retained during
     * the QuickJS-NG / yt-dlp-ejs validation phase).
     */
    val quickJsRuntime: QuickJSRuntime by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ChaquopyQuickJSRuntime.getInstance()
    }

    override fun onCreate() {
        super.onCreate()

        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(this))
        }
    }
}
