package io.github.dawncraft.mmp

import io.github.dawncraft.mmp.internal.BuildModel
import io.github.dawncraft.mmp.internal.KotlinPackaging
import io.github.dawncraft.mmp.internal.MixinSupport
import io.github.dawncraft.mmp.internal.MmpRepositories
import io.github.dawncraft.mmp.internal.ResourceTokens
import io.github.dawncraft.mmp.internal.SideIsolation
import io.github.dawncraft.mmp.internal.SourceSetGraph
import io.github.dawncraft.mmp.internal.ToolingTasks
import io.github.dawncraft.mmp.internal.VanillaPipeline
import io.github.dawncraft.mmp.platform.FabricPlatform
import io.github.dawncraft.mmp.platform.ForgePlatform
import io.github.dawncraft.mmp.platform.NeoForgePlatform
import io.github.dawncraft.mmp.platform.PaperPlatform
import io.github.dawncraft.mmp.platform.PlatformContext
import io.github.dawncraft.mmp.platform.ProxyPlatforms
import io.github.dawncraft.mmp.platform.SpigotPlatform
import io.github.dawncraft.mmp.platform.SpongePlatform
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

class MmpPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        if (!project.hasProperty("kotlin.mpp.applyDefaultHierarchyTemplate")) {
            project.extensions.extraProperties.set("kotlin.mpp.applyDefaultHierarchyTemplate", "false")
        }
        appendKgpCsvProperty(
            project,
            "kotlin.suppressGradlePluginWarnings",
            listOf("KotlinTargetAlreadyDeclaredWarning"),
        )

        // Register before applying KGP so targets exist before KGP's own afterEvaluate finalizer runs.
        lateinit var extension: MinecraftExtension
        project.afterEvaluate { configureBuild(project, extension) }

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        suppressKgpDuplicateTargetDiagnostic(project, kotlin)
        extension = project.extensions.create("minecraft", MinecraftExtension::class.java, project)
        extension.onPlatformEnabled = { platform -> SourceSetGraph.ensureBranch(kotlin, platform) }
        KotlinPackaging.precreateConfigurations(project)

        project.tasks.matching { it.name == SideIsolation.KGP_CHECK_TASK }
            .configureEach { enabled = false }

        ToolingTasks.registerDiagnostics(project)
    }

    private fun configureBuild(project: Project, extension: MinecraftExtension) {
        val model = BuildModel.resolve(project, extension)
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)

        MmpRepositories.register(project, model)

        val sanityTask = SideIsolation.registerSanityCheck(project)
        val targets = SourceSetGraph.wireTargetsAndHierarchy(project, kotlin, model, sanityTask)
        val vanilla = VanillaPipeline.wire(project, kotlin, model)

        SideIsolation.registerBoundaryCheck(project, kotlin)

        val ctx = PlatformContext(project, kotlin, model, targets, vanilla)
        for (platform in model.enabledPlatforms) {
            when (platform) {
                PlatformId.FABRIC -> FabricPlatform.wire(ctx)
                PlatformId.FORGE -> ForgePlatform.wire(ctx)
                PlatformId.NEOFORGE -> NeoForgePlatform.wire(ctx)
                PlatformId.PAPER -> PaperPlatform.wire(ctx)
                PlatformId.SPIGOT -> SpigotPlatform.wire(ctx)
                PlatformId.SPONGE -> SpongePlatform.wire(ctx)
                PlatformId.VELOCITY -> ProxyPlatforms.wireVelocity(ctx)
                PlatformId.BUNGEECORD -> ProxyPlatforms.wireBungeeCord(ctx)
            }
        }

        ResourceTokens.wireProcessResources(project, model)
        KotlinPackaging.wireAll(project, model)
        MixinSupport.wireSharedModJava(project, kotlin, model)
        MixinSupport.wireMixinManifestsAndChecks(project, model)
        ToolingTasks.registerIdeRuns(project, ctx.registeredRunTasks)
    }

    private fun appendKgpCsvProperty(project: Project, key: String, additions: List<String>) {
        val existing = project.findProperty(key)?.toString()
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val merged = (existing + additions).distinct().joinToString(",")
        project.extensions.extraProperties.set(key, merged)
    }

    /**
     * Suppresses KGP's `KotlinTargetAlreadyDeclaredError` directly on the project's ToolingDiagnosticsContext
     * so multiple named `jvm(...)` platform targets do not log a false configuration error or trigger KGP's
     * internal-properties usage warning.
     */
    private fun suppressKgpDuplicateTargetDiagnostic(project: Project, kotlin: KotlinMultiplatformExtension) {
        runCatching {
            val cl = kotlin.javaClass.classLoader
            val ctxKt = cl.loadClass("org.jetbrains.kotlin.gradle.plugin.diagnostics.ToolingDiagnosticsContextKt")
            val ctx = ctxKt.getMethod("getToolingDiagnosticsContext", Project::class.java).invoke(null, project)
            val options = ctx.javaClass.getMethod("getRenderingOptions").invoke(ctx)
            val field = options.javaClass.getDeclaredField("suppressedErrorIds").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val current = field.get(options) as? List<String> ?: emptyList()
            if ("KotlinTargetAlreadyDeclaredError" !in current) {
                field.set(options, current + "KotlinTargetAlreadyDeclaredError")
            }
        }
    }
}
