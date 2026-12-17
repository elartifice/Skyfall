package dev.skyfall.model

import android.content.Context
import dev.skyfall.core.RoutingConfig
import java.io.File

object ModelLocator {
    /** Preferred path: getExternalFilesDir()/models/. Internal files/ is the adb run-as fallback. */
    fun external(context: Context): File {
        val root = context.getExternalFilesDir(null) ?: context.filesDir
        return File(root, "models/${RoutingConfig.MODEL_FILE_NAME}")
    }

    fun internal(context: Context): File =
        File(context.filesDir, "models/${RoutingConfig.MODEL_FILE_NAME}")

    fun resolve(context: Context): File {
        val outside = external(context)
        if (usable(outside)) return outside
        val inside = internal(context)
        if (usable(inside)) return inside
        return outside
    }

    fun usable(file: File): Boolean = file.isFile && file.length() >= RoutingConfig.MIN_MODEL_BYTES
}
