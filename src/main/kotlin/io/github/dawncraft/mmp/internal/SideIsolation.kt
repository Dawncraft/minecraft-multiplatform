package io.github.dawncraft.mmp.internal

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

internal object SideIsolation {

    const val KGP_CHECK_TASK = "checkKotlinGradlePluginConfigurationErrors"

    data class Violation(val line: Int, val prefix: String, val snippet: String)

    fun registerSanityCheck(project: Project): TaskProvider<Task> =
        project.tasks.register("mmpSanityCheck") {
            group = "mmp"
            doLast {
                val check = project.tasks.findByName(KGP_CHECK_TASK)
                    ?: throw GradleException(
                        "KGP task '$KGP_CHECK_TASK' not found — this KGP version requires MMP adaptation."
                    )
                if (check.enabled) {
                    throw GradleException("KGP task '$KGP_CHECK_TASK' is still enabled.")
                }
            }
        }

    fun registerBoundaryCheck(project: Project, kotlin: KotlinMultiplatformExtension) {
        val mcPkg = "net.minecraft"
        val clientPkg = "net.minecraft.client"
        val dedicatedPkg = "net.minecraft.server.dedicated"
        val rules = listOf(
            "commonMain" to listOf(mcPkg),
            "proxyMain" to listOf(mcPkg),
            "gameMain" to listOf(clientPkg, dedicatedPkg),
            "pluginMain" to listOf(clientPkg),
            "bukkitMain" to listOf(clientPkg),
        )

        val scanTask = project.tasks.register("mmpCheckSideIsolation") {
            group = "mmp"
            doLast {
                val offenders = mutableListOf<String>()
                for ((setName, forbidden) in rules) {
                    val sourceSet = kotlin.sourceSets.findByName(setName) ?: continue
                    sourceSet.kotlin.srcDirs.filter { it.isDirectory }.forEach { root ->
                        root.walkTopDown()
                            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                            .forEach { file ->
                                findViolations(file.readText(), forbidden).forEach { v ->
                                    offenders += "${file.relativeTo(project.projectDir)}:${v.line}: " +
                                        "'${v.snippet}' (${v.prefix}.* forbidden in $setName)"
                                }
                            }
                    }
                }
                if (offenders.isNotEmpty()) {
                    throw GradleException(
                        "Side isolation violation:\n" + offenders.joinToString("\n") { "  $it" }
                    )
                }
            }
        }

        project.tasks.matching { it.name == "check" }.configureEach { dependsOn(scanTask) }
    }

    internal fun findViolations(source: String, forbiddenPrefixes: List<String>): List<Violation> {
        val stripped = stripCommentsAndStrings(source)
        val regexes = forbiddenPrefixes.map { prefix ->
            prefix to Regex("""(?<![A-Za-z0-9_$.])${Regex.escape(prefix)}\.""")
        }
        val rawLines = source.lines()
        val violations = mutableListOf<Violation>()
        stripped.lines().forEachIndexed { idx, line ->
            val hit = regexes.firstOrNull { (_, regex) -> regex.containsMatchIn(line) } ?: return@forEachIndexed
            violations += Violation(
                line = idx + 1,
                prefix = hit.first,
                snippet = rawLines.getOrElse(idx) { line }.trim(),
            )
        }
        return violations
    }

    private fun stripCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'
            when {
                c == '/' && next == '/' -> {
                    i += 2
                    while (i < n && source[i] != '\n') i++
                }
                c == '/' && next == '*' -> {
                    i += 2
                    var depth = 1
                    while (i < n && depth > 0) {
                        if (source[i] == '\n') out.append('\n')
                        if (i + 1 < n && source[i] == '/' && source[i + 1] == '*') {
                            depth++; i += 2
                        } else if (i + 1 < n && source[i] == '*' && source[i + 1] == '/') {
                            depth--; i += 2
                        } else {
                            i++
                        }
                    }
                }
                c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    i += 3
                    while (i < n) {
                        if (source[i] == '\n') out.append('\n')
                        if (i + 2 < n && source[i] == '"' && source[i + 1] == '"' && source[i + 2] == '"') {
                            i += 3
                            break
                        }
                        i++
                    }
                }
                c == '\'' -> {
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            i += 2
                        } else if (source[i] == '\'') {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                }
                c == '"' -> {
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            i += 2
                        } else if (source[i] == '"') {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }
}
