package io.github.dawncraft.mmp.internal

import io.github.dawncraft.mmp.PlatformId
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import org.jetbrains.kotlin.gradle.tasks.UsesKotlinJavaToolchain

internal object SourceSetGraph {

    fun ensureBranch(kotlin: KotlinMultiplatformExtension, platform: PlatformId): KotlinSourceSet {
        val common = kotlin.sourceSets.maybeCreate("commonMain")
        if (platform.isProxy) {
            return kotlin.sourceSets.maybeCreate("proxyMain").apply { dependsOn(common) }
        }
        val game = kotlin.sourceSets.maybeCreate("gameMain").apply { dependsOn(common) }
        if (platform.isMod) {
            return kotlin.sourceSets.maybeCreate("modMain").apply { dependsOn(game) }
        }
        val plugin = kotlin.sourceSets.maybeCreate("pluginMain").apply { dependsOn(game) }
        return if (platform.isBukkit) {
            kotlin.sourceSets.maybeCreate("bukkitMain").apply { dependsOn(plugin) }
        } else {
            plugin
        }
    }

    fun wireTargetsAndHierarchy(
        project: Project,
        kotlin: KotlinMultiplatformExtension,
        model: BuildModel,
        sanityTask: TaskProvider<Task>,
    ): Map<PlatformId, KotlinJvmTarget> {
        val parents = model.enabledPlatforms.associateWith { ensureBranch(kotlin, it) }

        if (model.anyBukkit) {
            kotlin.sourceSets.getByName("bukkitMain").dependencies {
                compileOnly(requireNotNull(model.bukkitContractCoordinate))
            }
        }

        // paper-api declares the org.spigotmc:spigot-api capability; select paper-api when both land on paper.
        if (model.isEnabled(PlatformId.PAPER)) {
            project.configurations.configureEach {
                resolutionStrategy.capabilitiesResolution.withCapability("org.spigotmc:spigot-api") {
                    candidates.firstOrNull { it.id.toString().startsWith("io.papermc.paper:paper-api:") }
                        ?.let { select(it) }
                }
            }
        }

        return model.enabledPlatforms.associateWith { platform ->
            createJvmTarget(project, kotlin, platform.targetName, model, sanityTask).also {
                kotlin.sourceSets.getByName(platform.sourceSetName).dependsOn(parents.getValue(platform))
            }
        }
    }

    internal fun createJvmTarget(
        project: Project,
        kotlin: KotlinMultiplatformExtension,
        name: String,
        model: BuildModel,
        sanityTask: TaskProvider<Task>,
    ): KotlinJvmTarget {
        val target = kotlin.jvm(name) {
            compilerOptions {
                jvmTarget.set(model.jvmTarget)
                freeCompilerArgs.add("-Xexpect-actual-classes")
            }
        }

        val toolchains = project.extensions.getByType(JavaToolchainService::class.java)
        val javaCompiler = toolchains.compilerFor {
            languageVersion.set(JavaLanguageVersion.of(model.jvmReleaseInt))
        }
        val javaLauncher = toolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(model.jvmReleaseInt))
        }

        target.compilations.all {
            project.tasks.named(compileKotlinTaskName).configure {
                dependsOn(sanityTask)
                if (this is UsesKotlinJavaToolchain) {
                    kotlinJavaToolchain.toolchain.use(javaLauncher)
                }
            }
            val javaTaskName = "compile" + defaultSourceSetName.replaceFirstChar { it.uppercase() } + "Java"
            project.tasks.matching { it.name == javaTaskName }
                .withType(JavaCompile::class.java)
                .configureEach {
                    this.javaCompiler.set(javaCompiler)
                    options.encoding = "UTF-8"
                    options.release.set(model.jvmReleaseInt)
                }

            // Strip IDE synthetic stubs so real targets compile against their own patched NMS jars.
            project.configurations.matching { it.name == compileDependencyConfigurationName }
                .configureEach { exclude(mapOf("group" to SyntheticRepo.GROUP)) }
        }
        return target
    }
}
