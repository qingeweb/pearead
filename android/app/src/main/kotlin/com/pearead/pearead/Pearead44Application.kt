package com.pearead.pearead

import android.os.Build
import androidx.multidex.MultiDexApplication

/**
 * Android 4.4 variant of [PeareadApplication]: same Context compatibility
 * overrides, but based on MultiDexApplication so the multidex secondary DEXes
 * are installed before Flutter's plugins load.
 */
class Pearead44Application : MultiDexApplication() {
    override fun getCodeCacheDir(): java.io.File =
        if (Build.VERSION.SDK_INT >= 21) super.getCodeCacheDir() else cacheDir

    override fun getDataDir(): java.io.File =
        if (Build.VERSION.SDK_INT >= 21) super.getDataDir() else filesDir.parentFile ?: filesDir
}
