package com.pearead.pearead

import android.app.Application
import android.os.Build

/**
 * Android 4.4 (API 19) compatibility for Flutter 3.x's embedding.
 *
 * Flutter's io.flutter.util.PathUtils calls Context.getCodeCacheDir() (API 21+)
 * on the *application* context. Overriding it on the Activity is not enough —
 * the Application object is the receiver. Providing the method here lets
 * Dalvik resolve the virtual call on API 19; modern Android keeps the real
 * framework implementation.
 */
class PeareadApplication : Application() {
    override fun getCodeCacheDir(): java.io.File =
        if (Build.VERSION.SDK_INT >= 21) super.getCodeCacheDir() else cacheDir

    override fun getDataDir(): java.io.File =
        if (Build.VERSION.SDK_INT >= 21) super.getDataDir() else filesDir.parentFile ?: filesDir
}
