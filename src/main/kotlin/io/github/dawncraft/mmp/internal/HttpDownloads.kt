package io.github.dawncraft.mmp.internal

import com.google.gson.JsonParser
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider
import java.io.File
import java.io.OutputStream
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.Executors

internal object FileDownloads {
    private const val MAX_ATTEMPTS = 5

    private val client: HttpClient by lazy {
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .proxy(ProxySelector.getDefault())
            .build()
    }

    fun fetchTextCached(url: String, cacheDir: File, refresh: Boolean = false): String {
        val cacheFile = File(cacheDir, url.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        if (!refresh && cacheFile.isFile) return cacheFile.readText()
        val body = retry(url) {
            val req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET().build()
            val res = client.send(req, HttpResponse.BodyHandlers.ofString())
            check(res.statusCode() in 200..299) { "HTTP ${res.statusCode()} for $url" }
            res.body()
        }
        cacheDir.mkdirs()
        val tmp = File(cacheDir, "${cacheFile.name}.part").apply { writeText(body) }
        Files.move(tmp.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        return body
    }

    fun download(
        url: String,
        dest: File,
        expectedSha1: String? = null,
        expectedSha256: String? = null,
        refresh: Boolean = false,
    ): File {
        val sha1 = expectedSha1?.takeIf { it.isNotBlank() }?.lowercase()
        val sha256 = expectedSha256?.takeIf { it.isNotBlank() }?.lowercase()
        if (refresh && sha1 == null && sha256 == null && dest.isFile) dest.delete()
        if (dest.isFile &&
            (sha1 == null || hash(dest, "SHA-1") == sha1) &&
            (sha256 == null || hash(dest, "SHA-256") == sha256)
        ) return dest

        dest.parentFile.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.part")
        retry(url) {
            val req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(10)).GET().build()
            val res = client.send(req, HttpResponse.BodyHandlers.ofFile(tmp.toPath()))
            check(res.statusCode() in 200..299) { "HTTP ${res.statusCode()} for $url" }
            if (sha1 != null) check(hash(tmp, "SHA-1") == sha1) { "SHA-1 mismatch for ${dest.name}" }
            if (sha256 != null) check(hash(tmp, "SHA-256") == sha256) { "SHA-256 mismatch for ${dest.name}" }
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        return dest
    }

    private fun hash(file: File, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        DigestInputStream(file.inputStream().buffered(), digest).use {
            it.transferTo(OutputStream.nullOutputStream())
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    private inline fun <T> retry(label: String, block: () -> T): T {
        var last: Exception? = null
        repeat(MAX_ATTEMPTS) { attempt ->
            try {
                return block()
            } catch (e: Exception) {
                last = e
                if (attempt + 1 < MAX_ATTEMPTS) Thread.sleep(300L * (attempt + 1))
            }
        }
        throw IllegalStateException("Download failed after $MAX_ATTEMPTS attempts: $label", last)
    }
}

internal class MojangMetaService(
    private val mcVersion: String,
    private val metaCacheDir: File,
    private val refresh: Boolean,
) {
    val versionInfo: MojangVersionMeta.VersionInfo by lazy {
        val manifest = FileDownloads.fetchTextCached(
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json",
            metaCacheDir,
            refresh,
        )
        val versionUrl = MojangVersionMeta.resolveVersionUrl(manifest, mcVersion)
        MojangVersionMeta.parseVersionInfo(FileDownloads.fetchTextCached(versionUrl, metaCacheDir, refresh))
    }
}

internal fun registerDownloadAssetsTask(
    project: Project,
    mojangMeta: MojangMetaService,
    caches: MmpCacheLayout,
    refresh: Boolean = false,
): TaskProvider<Task> = project.tasks.register("mmpDownloadAssets") {
    group = "mmp"
    doLast {
        val info = mojangMeta.versionInfo
        val root = caches.assetsDir(info.assetIndexId)
        val indexFile = root.resolve("indexes/${info.assetIndexId}.json")
        val completeMarker = root.resolve("indexes/${info.assetIndexId}.complete")
        if (!refresh && completeMarker.isFile && indexFile.isFile) return@doLast

        FileDownloads.download(info.assetIndex.url, indexFile, expectedSha1 = info.assetIndex.sha1, refresh = refresh)

        val objects = JsonParser.parseString(indexFile.readText()).asJsonObject.getAsJsonObject("objects")
            ?: error("Missing 'objects' in asset index JSON")
        val hashes = objects.entrySet().mapNotNull { it.value.asJsonObject.get("hash")?.asString }.distinct()

        val pool = Executors.newFixedThreadPool(8)
        try {
            hashes.map { hash ->
                pool.submit {
                    val prefix = hash.substring(0, 2)
                    val dest = root.resolve("objects/$prefix/$hash")
                    if (!dest.isFile) {
                        FileDownloads.download("https://resources.download.minecraft.net/$prefix/$hash", dest, expectedSha1 = hash)
                    }
                }
            }.forEach { it.get() }
        } finally {
            pool.shutdown()
        }
        completeMarker.writeText("ok\n")
    }
}
