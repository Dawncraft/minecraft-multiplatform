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

        // Register before applying KGP so targets exist before KGP's own afterEvaluate finalizer runs.
        lateinit var extension: MinecraftExtension
        project.afterEvaluate { configureBuild(project, extension) }

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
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
}
