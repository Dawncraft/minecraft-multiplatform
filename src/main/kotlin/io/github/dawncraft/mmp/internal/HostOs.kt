package io.github.dawncraft.mmp.internal

import com.google.gson.JsonArray
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.AttributeDisambiguationRule
import org.gradle.api.attributes.MultipleCandidatesDetails

internal enum class OsFamily(val mojangName: String, val forgeNativeName: String) {
    WINDOWS("windows", "windows"),
    MACOS("osx", "macos"),
    LINUX("linux", "linux"),
}

internal object HostOs {
    val FORGE_NATIVE_OS_ATTRIBUTE: Attribute<String> =
        Attribute.of("net.minecraftforge.native.operatingSystem", String::class.java)

    val current: OsFamily by lazy { detectOs(System.getProperty("os.name").orEmpty()) }
    val currentArch: String by lazy { normalizeArch(System.getProperty("os.arch").orEmpty()) }

    fun detectOs(osName: String): OsFamily {
        val lower = osName.lowercase()
        return when {
            lower.contains("win") -> OsFamily.WINDOWS
            lower.contains("mac") || lower.contains("darwin") -> OsFamily.MACOS
            else -> OsFamily.LINUX
        }
    }

    fun normalizeArch(rawArch: String): String = when (rawArch.lowercase()) {
        "aarch64", "arm64" -> "arm64"
        "x86", "i386", "i686" -> "x86"
        else -> "x86_64"
    }

    fun allowsMojangRules(
        rules: JsonArray?,
        os: OsFamily = current,
        arch: String = currentArch,
    ): Boolean {
        if (rules == null || rules.isEmpty) return true
        var allowed = false
        for (elem in rules) {
            val rule = elem.asJsonObject
            if (rule.has("features")) continue
            val osObj = rule.getAsJsonObject("os")
            val nameOk = osObj?.get("name")?.asString?.let { it == os.mojangName } ?: true
            val archOk = osObj?.get("arch")?.asString?.let { normalizeArch(it) == normalizeArch(arch) } ?: true
            if (nameOk && archOk) {
                allowed = rule.get("action")?.asString == "allow"
            }
        }
        return allowed
    }
}

abstract class CurrentOsDisambiguationRule : AttributeDisambiguationRule<String> {
    override fun execute(details: MultipleCandidatesDetails<String>) {
        val target = HostOs.current.forgeNativeName
        details.candidateValues.firstOrNull { it == target }?.let { details.closestMatch(it) }
    }
}
