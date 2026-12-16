package com.ruskcoder.messages

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.video.VideoFrameDecoder
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MessagesApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Counts the app's activities in and out, which is how the lock knows the app was left.
        registerActivityLifecycleCallbacks(container.appLock)
        com.ruskcoder.messages.facetime.CallManager.init(this)
        // Demo mode has no Apple session to place calls through; its own backend stands in for
        // one, so calls from the demo conversations ring and connect. Taken away again when demo
        // mode ends, so it can never be what a real account's calls go through.
        container.applicationScope.launch {
            container.settingsRepository.settings.map { it.demoMode }.distinctUntilChanged().collect { demo ->
                val manager = com.ruskcoder.messages.facetime.CallManager
                if (demo && manager.backend == null) {
                    manager.backend = com.ruskcoder.messages.facetime.DemoFaceTimeBackend()
                } else if (!demo && manager.backend is com.ruskcoder.messages.facetime.DemoFaceTimeBackend) {
                    manager.backend = null
                }
            }
        }
    }

    /**
     * Coil decodes images out of the box but not video, so a video attachment's still would come
     * back as a decode failure and the bubble would fall through to its placeholder icon. Adding
     * the frame decoder is what makes a sent clip look like the thing it is.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(VideoFrameDecoder.Factory()) }
            .build()
}
