package dev.skyfall.model

import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest
import java.util.Locale

/** Application headers for Gemini keys restricted to a particular Android app. */
internal data class GeminiAppIdentity(val packageName: String, val cert: String) {
    companion object {
        @Suppress("DEPRECATION")
        fun read(context: Context): GeminiAppIdentity? = try {
            val name = context.packageName
            val info = context.packageManager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
            // Android orders the rotation history oldest first and omits it for multiple signers.
            info.signingInfo?.signingCertificateHistory?.lastOrNull()?.let { current ->
                // Google requires the SHA-1 fingerprint as 40 hex digits without separators.
                val fingerprint = MessageDigest.getInstance("SHA-1").digest(current.toByteArray())
                    .joinToString("") { "%02X".format(Locale.ROOT, it) }
                GeminiAppIdentity(name, fingerprint)
            }
        } catch (_: Exception) {
            null
        }
    }
}
