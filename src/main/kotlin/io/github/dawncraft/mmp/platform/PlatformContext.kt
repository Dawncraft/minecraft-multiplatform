package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId
import io.github.dawncraft.mmp.internal.BuildModel
import io.github.dawncraft.mmp.internal.VanillaArtifacts
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RelativePath
import org.gradle.api.provider.Provider
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.jvm.toolchain.JavaToolchainService
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import java.io.File

internal class PlatformContext(
    val project: Project,
    val kotlin: KotlinMultiplatformExtension,
    val model: BuildModel,
    val targets: Map<PlatformId, KotlinJvmTarget>,
    val vanilla: VanillaArtifacts?,
) {
    val javaLauncher: Provider<JavaLauncher> =
        project.extensions.getByType(JavaToolchainService::class.java).launcherFor {
            languageVersion.set(JavaLanguageVersion.of(model.jvmReleaseInt))
        }

    fun target(id: PlatformId): KotlinJvmTarget =
        targets[id] ?: error("Target ${id.targetName} is not enabled")

    fun requireVanilla(): VanillaArtifacts =
        vanilla ?: error("Vanilla artifacts not initialized")

    fun modOutputs(target: KotlinJvmTarget): FileCollection =
        target.compilations.getByName("main").output.allOutputs

    fun singleJar(notation: String): Configuration =
        project.configurations.detachedConfiguration(project.dependencies.create(notation))
            .apply { isTransitive = false }

    fun runDir(subdir: String): File =
        project.projectDir.resolve("${model.runDirBase}/$subdir")

    fun prepareRunDir(dir: File, writeEula: Boolean = true) {
        dir.mkdirs()
        if (writeEula && model.runEula) {
            dir.resolve("eula.txt").writeText("eula=true\n")
        }
    }

    fun runJavaTool(workingDir: File, args: List<String>, failureLabel: String) {
        val javaBin = javaLauncher.get().executablePath.asFile.absolutePath
        val proc = ProcessBuilder(listOf(javaBin) + args)
            .directory(workingDir)
            .redirectErrorStream(true)
            .start()
        val log = proc.inputStream.bufferedReader().readText()
        val exit = proc.waitFor()
        if (exit != 0) error("$failureLabel failed (exit $exit):\n${log.takeLast(3000)}")
    }

    fun extractNatives(runtimeLibs: FileCollection, nativesDir: File) {
        if (nativesDir.isDirectory && nativesDir.listFiles()?.isNotEmpty() == true) return
        val nativeJars = runtimeLibs.files.filter { it.name.contains("natives") }
        if (nativeJars.isEmpty()) return
        project.copy {
            from(nativeJars.map(project::zipTree)) {
                include("**/*.dll", "**/*.so", "**/*.dylib", "**/*.jnilib")
                exclude("META-INF/**")
                eachFile { relativePath = RelativePath(true, name) }
                includeEmptyDirs = false
            }
            into(nativesDir)
        }
    }
}
