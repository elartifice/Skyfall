package dev.skyfall.update

import com.google.gson.JsonElement
import com.google.gson.JsonParser

data class GithubRelease(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val assetName: String,
)

sealed class FetchOutcome {
    data class Ok(val body: String) : FetchOutcome()
    data object NotFound : FetchOutcome()
    data object RateLimited : FetchOutcome()
    data object Offline : FetchOutcome()
    data object Failed : FetchOutcome()
}

sealed class CheckResult {
    data class Update(val release: GithubRelease) : CheckResult()
    data object Current : CheckResult()
    data object NoRelease : CheckResult()
    data object RateLimited : CheckResult()
    data object Offline : CheckResult()
    data class Failed(val message: String) : CheckResult()
}

object UpdateVersions {
    fun isNewer(releaseVersionCode: Int, installedVersionCode: Long): Boolean =
        releaseVersionCode.toLong() > installedVersionCode
}

object GithubReleaseParser {
    const val LATEST_URL = "https://api.github.com/repos/elartifice/Skyfall/releases/latest"

    fun parse(body: String): GithubRelease? {
        val root = try {
            val element = JsonParser.parseString(body)
            if (!element.isJsonObject) null else element.asJsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        val versionCode = versionCodeOf(primitiveString(root.get("tag_name"))) ?: return null
        val versionName = primitiveString(root.get("name"))?.trim()?.takeIf { it.isNotEmpty() }
            ?: versionCode.toString()
        val assets = root.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        for (asset in assets) {
            if (!asset.isJsonObject) continue
            val obj = asset.asJsonObject
            val name = primitiveString(obj.get("name"))?.trim().orEmpty()
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val url = primitiveString(obj.get("browser_download_url"))?.trim().orEmpty()
            if (!url.startsWith("https://")) continue
            return GithubRelease(
                versionCode = versionCode,
                versionName = versionName,
                apkUrl = url,
                assetName = name,
            )
        }
        return null
    }

    /** Release tags are the versionCode, with an optional leading `v`. */
    fun versionCodeOf(tag: String?): Int? {
        if (tag.isNullOrBlank()) return null
        val stripped = tag.trim().removePrefix("v").removePrefix("V")
        val code = stripped.toIntOrNull() ?: return null
        if (code < 0) return null
        return code
    }

    private fun primitiveString(element: JsonElement?): String? {
        if (element == null || element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        return when {
            primitive.isString -> primitive.asString
            primitive.isNumber -> {
                val value = primitive.asDouble
                if (value % 1.0 != 0.0) null else value.toLong().toString()
            }
            else -> null
        }
    }
}

object ReleaseHttp {
    /** Null is not used. [FetchOutcome.Ok] with an empty body means the caller should read the response. */
    fun classify(status: Int, rateLimitRemaining: String?, errorBody: String): FetchOutcome = when {
        status == 404 -> FetchOutcome.NotFound
        status == 429 -> FetchOutcome.RateLimited
        status == 403 && isRateLimit(rateLimitRemaining, errorBody) -> FetchOutcome.RateLimited
        status in 200..299 -> FetchOutcome.Ok("")
        else -> FetchOutcome.Failed
    }

    private fun isRateLimit(remaining: String?, body: String): Boolean {
        if (remaining == "0") return true
        val text = body.lowercase()
        return "rate limit" in text || "secondary rate" in text
    }
}

object UpdateCheck {
    const val UNREADABLE = "The latest release has no installable APK."
    const val UNREACHABLE = "Could not reach GitHub."

    fun decide(installedVersionCode: Long, outcome: FetchOutcome): CheckResult = when (outcome) {
        FetchOutcome.Offline -> CheckResult.Offline
        FetchOutcome.RateLimited -> CheckResult.RateLimited
        FetchOutcome.NotFound -> CheckResult.NoRelease
        FetchOutcome.Failed -> CheckResult.Failed(UNREACHABLE)
        is FetchOutcome.Ok -> {
            val release = GithubReleaseParser.parse(outcome.body)
                ?: return CheckResult.Failed(UNREADABLE)
            if (UpdateVersions.isNewer(release.versionCode, installedVersionCode)) {
                CheckResult.Update(release)
            } else {
                CheckResult.Current
            }
        }
    }
}
