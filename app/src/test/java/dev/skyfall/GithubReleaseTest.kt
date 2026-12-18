package dev.skyfall

import android.content.pm.PackageInstaller
import dev.skyfall.update.ApkIdentity
import dev.skyfall.update.CheckResult
import dev.skyfall.update.FetchOutcome
import dev.skyfall.update.GithubReleaseParser
import dev.skyfall.update.ReleaseHttp
import dev.skyfall.update.UpdateCheck
import dev.skyfall.update.UpdateMessages
import dev.skyfall.update.UpdatePaths
import dev.skyfall.update.UpdateVersions
import dev.skyfall.update.UpdateVerification
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GithubReleaseTest {
    @Test
    fun newerVersionCodeWinsAndEqualsDoNot() {
        assertTrue(UpdateVersions.isNewer(releaseVersionCode = 5, installedVersionCode = 4))
        assertFalse(UpdateVersions.isNewer(releaseVersionCode = 5, installedVersionCode = 5))
        assertFalse(UpdateVersions.isNewer(releaseVersionCode = 4, installedVersionCode = 5))
        assertFalse(UpdateVersions.isNewer(releaseVersionCode = 0, installedVersionCode = 0))
    }

    @Test
    fun latestReleaseUrlIsThePublicGithubEndpoint() {
        assertEquals(
            "https://api.github.com/repos/elartifice/Skyfall/releases/latest",
            GithubReleaseParser.LATEST_URL,
        )
    }

    @Test
    fun parsesTagAssetsAndIgnoresNonApkFiles() {
        val release = GithubReleaseParser.parse(
            """
            {
              "tag_name": "12",
              "name": "Skyfall 0.1.12",
              "draft": false,
              "assets": [
                {"name": "notes.txt", "browser_download_url": "https://example.com/notes.txt"},
                {
                  "name": "skyfall.apk",
                  "browser_download_url": "https://github.com/elartifice/Skyfall/releases/download/12/skyfall.apk",
                  "digest": "sha256:d7689d9b3d9dc6694a842087fa842c704c28790d7d3854f1d6eb0ab795d27c12",
                  "size": 32075624,
                  "content_type": "application/vnd.android.package-archive"
                }
              ]
            }
            """.trimIndent(),
        )
        requireNotNull(release)
        assertEquals(12, release.versionCode)
        assertEquals("Skyfall 0.1.12", release.versionName)
        assertEquals("skyfall.apk", release.assetName)
        assertEquals(32075624L, release.size)
        assertEquals("d7689d9b3d9dc6694a842087fa842c704c28790d7d3854f1d6eb0ab795d27c12", release.sha256)
        assertTrue(release.apkUrl.endsWith("/skyfall.apk"))
        assertEquals("Update to v0.1.12", UpdateMessages.updateButton(release.versionName))
    }

    @Test
    fun comparisonUsesVersionCodeNotTheDisplayName() {
        val body = releaseJson(tag = "5", name = "0.0.1")
        val update = UpdateCheck.decide(installedVersionCode = 4, FetchOutcome.Ok(body))
        assertTrue(update is CheckResult.Update)
        assertEquals(5, (update as CheckResult.Update).release.versionCode)
        assertEquals("Update to v0.0.1", UpdateMessages.updateButton(update.release.versionName))
        assertTrue(UpdateCheck.decide(5, FetchOutcome.Ok(body)) is CheckResult.Current)
        assertTrue(UpdateCheck.decide(6, FetchOutcome.Ok(body)) is CheckResult.Current)
    }

    @Test
    fun acceptsALeadingVAndANumericTag() {
        assertEquals(9, GithubReleaseParser.versionCodeOf("v9"))
        assertEquals(9, GithubReleaseParser.versionCodeOf("V9"))
        assertEquals(3, GithubReleaseParser.parse(releaseJson(tag = "3", name = "0.1.3"))?.versionCode)
        assertNull(GithubReleaseParser.versionCodeOf("12-beta"))
        assertNull(GithubReleaseParser.versionCodeOf("nightly"))
        assertNull(GithubReleaseParser.parse("not json"))
        assertNull(GithubReleaseParser.parse("""{"tag_name":"4","name":"0.1.4","assets":[]}"""))
    }

    @Test
    fun rejectsAnInsecureApkUrl() {
        val body = """
            {"tag_name":"2","name":"0.1.2","assets":[
              {"name":"skyfall.apk","browser_download_url":"http://example.com/skyfall.apk"}
            ]}
        """.trimIndent()
        assertNull(GithubReleaseParser.parse(body))
        val result = UpdateCheck.decide(1, FetchOutcome.Ok(body))
        assertEquals(UpdateCheck.UNREADABLE, (result as CheckResult.Failed).message)
    }

    @Test
    fun quietOutcomesStayDistinctFromANewerRelease() {
        assertTrue(UpdateCheck.decide(1, FetchOutcome.Offline) is CheckResult.Offline)
        assertTrue(UpdateCheck.decide(1, FetchOutcome.RateLimited) is CheckResult.RateLimited)
        assertTrue(UpdateCheck.decide(1, FetchOutcome.NotFound) is CheckResult.NoRelease)
        assertEquals(UpdateCheck.UNREACHABLE, (UpdateCheck.decide(1, FetchOutcome.Failed) as CheckResult.Failed).message)
        assertEquals(UpdateMessages.OFFLINE, UpdateMessages.manualCheckMessage(CheckResult.Offline))
        assertEquals(UpdateMessages.RATE_LIMIT, UpdateMessages.manualCheckMessage(CheckResult.RateLimited))
        assertEquals(UpdateMessages.NO_RELEASE, UpdateMessages.manualCheckMessage(CheckResult.NoRelease))
        assertEquals(UpdateMessages.UP_TO_DATE, UpdateMessages.manualCheckMessage(CheckResult.Current))
    }

    @Test
    fun requiresPublishedDigestSizeAndExactSkyfallAsset() {
        val body = releaseJson("5", "0.1.5")
        for (invalid in listOf(
            body.replace("digest", "missing"),
            body.replace("sha256:", "sha256:0"),
            body.replace("sha256:", "other:"),
            body.replace("size", "unknown"),
            body.replace("github.com", "example.com"),
            body.replace("/download/5/", "/download/4/"),
            body.replace("skyfall.apk", "other.apk"),
        )) assertNull(GithubReleaseParser.parse(invalid))
    }

    @Test
    fun rejectsCorruptOrTruncatedFilesBeforeOpeningAnInstallerSession() {
        val release = requireNotNull(GithubReleaseParser.parse(releaseJson("5", "0.1.5")))
        val apk = File.createTempFile("update", ".apk")
        try {
            apk.writeText("abc")
            UpdateVerification.verifyContents(apk, release)
            for (other in listOf("abd", "ab")) {
                apk.writeText(other)
                val error = runCatching { UpdateVerification.verifyContents(apk, release) }.exceptionOrNull()
                assertEquals(UpdateMessages.DIGEST_MISMATCH, UpdateMessages.failureText(requireNotNull(error)))
            }
        } finally {
            apk.delete()
        }
    }

    @Test
    fun requiresSamePackageExactNewVersionAndMatchingNonemptySigners() {
        val installed = ApkIdentity("dev.skyfall", 4, setOf("a"))
        val update = installed.copy(version = 5)
        UpdateVerification.verifyIdentity(installed, update, 5)
        fun failure(candidate: ApkIdentity, code: Int = 5): String {
            val error = runCatching { UpdateVerification.verifyIdentity(installed, candidate, code) }.exceptionOrNull()
            return UpdateMessages.failureText(requireNotNull(error))
        }
        assertEquals(UpdateMessages.IDENTITY_MISMATCH, failure(update.copy(name = "other")))
        assertEquals(UpdateMessages.IDENTITY_MISMATCH, failure(update.copy(version = 6)))
        assertEquals(UpdateMessages.IDENTITY_MISMATCH, failure(installed, 4))
        for (invalid in listOf(emptySet(), setOf("b"), setOf("a", "b"))) {
            assertEquals(UpdateMessages.SIGNATURE_MISMATCH, failure(update.copy(signers = invalid)))
        }
        assertEquals(
            UpdateMessages.BLOCKED,
            UpdateMessages.installFailure(PackageInstaller.STATUS_FAILURE_BLOCKED, "INSTALL_FAILED_UPDATE_INCOMPATIBLE"),
        )
    }

    @Test
    fun classifiesGithubRateLimits() {
        assertEquals(FetchOutcome.RateLimited, ReleaseHttp.classify(429, "5", ""))
        assertEquals(
            FetchOutcome.RateLimited,
            ReleaseHttp.classify(403, null, """{"message":"API rate limit exceeded for 1.2.3.4"}"""),
        )
        assertEquals(FetchOutcome.RateLimited, ReleaseHttp.classify(403, "0", "nope"))
        assertEquals(
            FetchOutcome.RateLimited,
            ReleaseHttp.classify(403, "10", "You have exceeded a secondary rate limit."),
        )
        assertEquals(FetchOutcome.Failed, ReleaseHttp.classify(403, "10", "Resource not accessible"))
        assertEquals(FetchOutcome.NotFound, ReleaseHttp.classify(404, null, ""))
        assertEquals(FetchOutcome.Failed, ReleaseHttp.classify(500, null, ""))
        assertTrue(ReleaseHttp.classify(200, "59", "") is FetchOutcome.Ok)
    }

    @Test
    fun downloadProgressAndInstallErrorsUsePlainWords() {
        assertEquals("Downloading update 42%.", UpdateMessages.downloadProgress(42, 100))
        assertEquals("Downloading update.", UpdateMessages.downloadProgress(0, -1))
        assertEquals("Downloading update, 3 MB.", UpdateMessages.downloadProgress(3L * 1024 * 1024, -1))
        assertEquals("Install cancelled.", UpdateMessages.installFailure(PackageInstaller.STATUS_FAILURE_ABORTED, null))
        assertEquals(
            UpdateMessages.SIGNATURE_MISMATCH,
            UpdateMessages.installFailure(PackageInstaller.STATUS_FAILURE, "INSTALL_FAILED_UPDATE_INCOMPATIBLE"),
        )
        assertEquals(UpdateMessages.NOT_AN_APK, UpdateMessages.failureText(IllegalStateException(UpdateMessages.NOT_AN_APK)))
        assertEquals(UpdateMessages.DOWNLOAD_FAILED, UpdateMessages.failureText(java.io.IOException("http 404")))
    }

    @Test
    fun updateApkStaysOutsideTheModelDirectory() {
        val root = File(System.getProperty("java.io.tmpdir"), "skyfall-upd-${System.nanoTime()}")
        val apk = UpdatePaths.apkFile(File(root, "cache"))
        val model = File(root, "external/models/gemma-4-E2B-it.litertlm")
        assertEquals("skyfall-update.apk", apk.name)
        assertFalse(apk.path.contains("${File.separator}models${File.separator}"))
        assertFalse(UpdatePaths.touchesModel(apk, model))
        assertFalse(UpdatePaths.touchesModel(File(root, "external/updates/skyfall.apk"), model))
        assertTrue(UpdatePaths.touchesModel(model, model))
        assertTrue(UpdatePaths.touchesModel(File(model.parentFile, "other.bin"), model))
        val zip = File(root, "cache/real.apk").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4))
        }
        assertTrue(UpdatePaths.looksLikeApk(zip))
        zip.writeBytes("<htm".toByteArray())
        assertFalse(UpdatePaths.looksLikeApk(zip))
    }

    private fun releaseJson(tag: String, name: String): String = """
        {
          "tag_name": "$tag",
          "name": "$name",
          "assets": [
            {
              "name": "skyfall.apk",
              "digest": "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
              "size": 3,
              "browser_download_url": "https://github.com/elartifice/Skyfall/releases/download/$tag/skyfall.apk"
            }
          ]
        }
    """.trimIndent()
}
