package com.jitunicornfx.thurin.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration

/** Where the latest released version comes from. */
fun interface ReleaseSource {
    /** Latest release tag, or null when it can't be determined. Must not throw. */
    fun latestTag(): String?
}

/** Asks the GitHub API for the latest release. Sends nothing but a User-Agent. */
class GitHubReleaseSource(private val repository: String, private val version: String) : ReleaseSource {
    override fun latestTag(): String? = try {
        val client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()
        val request = HttpRequest.newBuilder(URI.create("https://api.github.com/repos/$repository/releases/latest"))
            .timeout(Duration.ofSeconds(3))
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "thurin/$version")
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) {
            null
        } else {
            (Json.parseToJsonElement(response.body()) as? JsonObject)?.get("tag_name")?.jsonPrimitive?.contentOrNull
        }
    } catch (_: Exception) {
        null
    }
}

data class UpdateStatus(val current: String, val latest: String?) {
    val updateAvailable: Boolean get() = latest != null && Versions.compare(latest, current) > 0
}

/**
 * Checks at most once per [interval], caching the answer in `~/.thurin/update-check.json`.
 * The remote tag is only shown when it is a plain semantic version, so a tampered response
 * can't inject terminal escape sequences or links.
 */
class UpdateChecker(
    private val source: ReleaseSource,
    private val cacheFile: Path,
    private val clock: Clock,
    private val currentVersion: String,
    private val interval: Duration = Duration.ofHours(24),
) {
    fun check(force: Boolean = false): UpdateStatus {
        val now = clock.instant().epochSecond
        if (!force) {
            readCache()?.let { (checkedAt, latest) ->
                if (now - checkedAt in 0 until interval.seconds) return UpdateStatus(currentVersion, latest)
            }
        }
        val latest = source.latestTag()?.trim()?.takeIf { Versions.isValid(it) }
        writeCache(now, latest)
        return UpdateStatus(currentVersion, latest)
    }

    fun notice(status: UpdateStatus): String? =
        if (status.updateAvailable) {
            "A new thurin release is available: ${status.latest} (you have ${status.current}). " +
                "See https://github.com/$RELEASES_PATH"
        } else {
            null
        }

    private fun readCache(): Pair<Long, String?>? = try {
        val obj = Json.parseToJsonElement(Files.readString(cacheFile)) as? JsonObject
        val checkedAt = obj?.get("checkedAt")?.jsonPrimitive?.longOrNull
        val latest = obj?.get("latest")?.jsonPrimitive?.contentOrNull?.takeIf { Versions.isValid(it) }
        checkedAt?.let { it to latest }
    } catch (_: Exception) {
        null
    }

    private fun writeCache(now: Long, latest: String?) {
        try {
            Files.createDirectories(cacheFile.parent)
            val obj = JsonObject(mapOf("checkedAt" to JsonPrimitive(now), "latest" to JsonPrimitive(latest)))
            Files.writeString(cacheFile, obj.toString())
        } catch (_: Exception) {
            // The cache is an optimisation only.
        }
    }

    companion object {
        const val RELEASES_PATH = "jitunicornfx/thurin/releases/latest"
    }
}

object Versions {
    private val SEMVER = Regex("""^v?(\d{1,6})\.(\d{1,6})\.(\d{1,6})(?:-([0-9A-Za-z.]{1,40}))?$""")

    fun isValid(v: String) = SEMVER.matches(v)

    /** Compares two semantic versions; a pre-release sorts before its release. */
    fun compare(a: String, b: String): Int {
        val ma = SEMVER.matchEntire(a) ?: return 0
        val mb = SEMVER.matchEntire(b) ?: return 0
        for (i in 1..3) {
            val c = ma.groupValues[i].toInt().compareTo(mb.groupValues[i].toInt())
            if (c != 0) return c
        }
        val pa = ma.groupValues[4]
        val pb = mb.groupValues[4]
        return when {
            pa.isEmpty() && pb.isEmpty() -> 0
            pa.isEmpty() -> 1
            pb.isEmpty() -> -1
            else -> pa.compareTo(pb)
        }
    }
}
