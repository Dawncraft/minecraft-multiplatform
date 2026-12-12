package io.github.dawncraft.mmp.internal

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonParser

internal val GSON: Gson = Gson()
internal val PRETTY_GSON: Gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

internal object MojangVersionMeta {

    data class DownloadSpec(val url: String, val sha1: String = "", val size: Long = 0L)

    data class VersionInfo(
        val client: DownloadSpec?,
        val server: DownloadSpec?,
        val assetIndexId: String,
        val assetIndex: DownloadSpec,
        val runtimeCoordinates: List<String>,
        val sharedCompileCoordinates: List<String>,
        val clientOnlyCompileCoordinates: List<String>,
    )

    private class ManifestDto(val versions: List<ManifestEntry> = emptyList())
    private class ManifestEntry(val id: String = "", val url: String = "")

    private class VersionDto(
        val downloads: Map<String, DownloadSpec> = emptyMap(),
        val assetIndex: AssetIndexDto? = null,
        val libraries: List<LibraryDto> = emptyList(),
    )

    private class AssetIndexDto(val id: String = "", val url: String = "", val sha1: String = "", val size: Long = 0L)
    private class LibraryDto(
        val name: String? = null,
        val rules: JsonArray? = null,
        val natives: Map<String, String>? = null,
    )

    private val CLIENT_ONLY_PREFIXES = listOf(
        "org.lwjgl:",
        "com.mojang:text2speech:",
        "com.mojang:jtracy:",
        "com.mojang:blocklist:",
        "com.mojang:patchy:",
        "ca.weblite:",
    )

    fun resolveVersionUrl(manifestJson: String, mcVersion: String): String =
        GSON.fromJson(manifestJson, ManifestDto::class.java).versions
            .firstOrNull { it.id == mcVersion && it.url.isNotBlank() }?.url
            ?: error("Minecraft version '$mcVersion' not found in Mojang version manifest")

    fun parseVersionInfo(
        versionJson: String,
        os: OsFamily = HostOs.current,
        arch: String = HostOs.currentArch,
    ): VersionInfo {
        val dto = GSON.fromJson(versionJson, VersionDto::class.java)
        val idx = dto.assetIndex?.takeIf { it.id.isNotBlank() && it.url.isNotBlank() }
            ?: error("Missing assetIndex in Mojang version JSON")

        val runtimeCoords = LinkedHashSet<String>()
        val sharedCoords = LinkedHashSet<String>()
        val clientOnlyCoords = LinkedHashSet<String>()

        for (lib in dto.libraries) {
            val name = lib.name ?: continue
            if (!HostOs.allowsMojangRules(lib.rules, os, arch)) continue

            runtimeCoords += "$name@jar"
            if (name.count { it == ':' } == 2) {
                if (CLIENT_ONLY_PREFIXES.any { name.startsWith(it) }) {
                    clientOnlyCoords += name
                } else {
                    sharedCoords += name
                }
            }
            lib.natives?.get(os.mojangName)
                ?.replace("\${arch}", if (arch == "x86") "32" else "64")
                ?.let { runtimeCoords += "$name:$it@jar" }
        }

        return VersionInfo(
            client = dto.downloads["client"],
            server = dto.downloads["server"],
            assetIndexId = idx.id,
            assetIndex = DownloadSpec(idx.url, idx.sha1, idx.size),
            runtimeCoordinates = runtimeCoords.toList(),
            sharedCompileCoordinates = sharedCoords.toList(),
            clientOnlyCompileCoordinates = clientOnlyCoords.toList(),
        )
    }
}

internal object FabricProfileMeta {
    private class ProfileDto(val libraries: List<LibEntry> = emptyList())
    private class LibEntry(val name: String? = null)

    fun parseLibraries(profileJson: String): List<String> =
        GSON.fromJson(profileJson, ProfileDto::class.java).libraries
            .mapNotNull { it.name }
            .distinct()
            .also { check(it.isNotEmpty()) { "No libraries found in Fabric profile JSON" } }
}

internal object FmlConfigMeta {

    data class FmlRunTemplate(
        val main: String = "",
        val args: List<String> = emptyList(),
        val jvmArgs: List<String> = emptyList(),
        val env: Map<String, String> = emptyMap(),
        val props: Map<String, String> = emptyMap(),
    )

    private class ConfigDto(
        val modules: List<String>? = null,
        val libraries: List<String>? = null,
        val runs: Map<String, FmlRunTemplate>? = null,
    )

    fun parseModdevLibraries(moddevJson: String): List<String> {
        val dto = GSON.fromJson(moddevJson, ConfigDto::class.java)
        return (dto.modules.orEmpty() + dto.libraries.orEmpty()).distinct()
    }

    fun parseRun(configJson: String, side: String): FmlRunTemplate? =
        runCatching { GSON.fromJson(configJson, ConfigDto::class.java) }
            .getOrNull()
            ?.runs
            ?.get(side)
            ?.takeIf { it.main.isNotBlank() }

    fun parseFlatRuns(runsJson: String, side: String): FmlRunTemplate? =
        runCatching {
            val root = JsonParser.parseString(runsJson).asJsonObject
            val entry = root.get(side) ?: return@runCatching null
            GSON.fromJson(entry, FmlRunTemplate::class.java)
        }.getOrNull()?.takeIf { it.main.isNotBlank() }

    fun substitute(value: String, vars: Map<String, String>): String =
        vars.entries.fold(value) { acc, (k, v) -> acc.replace("{$k}", v) }

    fun substitute(args: List<String>, vars: Map<String, String>): List<String> =
        args.map { substitute(it, vars) }
}

internal object PaperFillMeta {
    data class PaperDownload(val url: String, val sha256: String)

    fun parseBuildDownload(fillJson: String): PaperDownload {
        val downloads = JsonParser.parseString(fillJson).asJsonObject.getAsJsonObject("downloads")
            ?: error("Missing 'downloads' in Paper Fill v3 response")
        val entry = downloads.getAsJsonObject("server:default")
            ?: downloads.entrySet().asSequence()
                .map { it.value.asJsonObject }
                .firstOrNull { it.get("url")?.asString?.endsWith(".jar") == true }
            ?: error("No server jar found in Paper Fill v3 response")
        val url = entry.get("url")?.asString ?: error("Missing download URL in Paper Fill v3 response")
        val sha256 = entry.getAsJsonObject("checksums")?.get("sha256")?.asString
            ?: entry.get("sha256")?.asString
            .orEmpty()
        return PaperDownload(url, sha256)
    }
}
