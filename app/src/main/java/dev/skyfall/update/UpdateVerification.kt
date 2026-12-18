package dev.skyfall.update

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import java.io.File
import java.security.MessageDigest

internal data class ApkIdentity(val name: String, val version: Long, val signers: Set<String>)

internal object UpdateVerification {
    @Suppress("DEPRECATION")
    fun verify(manager: PackageManager, packageName: String, apk: File, release: GithubRelease) {
        verifyContents(apk, release)
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = manager.getPackageInfo(packageName, flags)
        val incoming = manager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: error(UpdateMessages.NOT_AN_APK)
        verifyIdentity(installed.identity(), incoming.identity(), release.versionCode)
    }

    private fun PackageInfo.identity() = ApkIdentity(
        packageName,
        longVersionCode,
        signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet(),
    )

    fun verifyContents(apk: File, release: GithubRelease) {
        check(apk.length() == release.size) { UpdateMessages.DIGEST_MISMATCH }
        val digest = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual.equals(release.sha256, ignoreCase = true)) { UpdateMessages.DIGEST_MISMATCH }
    }

    fun verifyIdentity(installed: ApkIdentity, incoming: ApkIdentity, version: Int) {
        check(incoming.name == installed.name && incoming.version == version.toLong() &&
            incoming.version > installed.version) { UpdateMessages.IDENTITY_MISMATCH }
        // Skyfall releases share one signing key. Require the exact current signer set.
        check(installed.signers.isNotEmpty() && incoming.signers == installed.signers) {
            UpdateMessages.SIGNATURE_MISMATCH
        }
    }
}
