package io.github.dawncraft.mmp.internal

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.Configuration
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import java.io.File

internal class VanillaArtifacts(
    val mojangMeta: MojangMetaService,
    val prepareTask: TaskProvider<Task>,
    val clientJar: File,
    val serverBundlerJar: File,
    val serverClassesJar: File,
    val joinedJar: File,
    val clientRuntimeLibs: Configuration?,
    val assetsTask: TaskProvider<Task>?,
)

internal object VanillaPipeline {

    fun wire(
        project: Project,
        kotlin: KotlinMultiplatformExtension,
        model: BuildModel,
    ): VanillaArtifacts? {
        if (!model.anyGame) return null

        val mc = model.mcVersion
        val refresh = model.refreshMeta
        val caches = model.caches
        val gameDir = caches.gameDir
        val mojangMeta = MojangMetaService(mc, caches.metaDir, refresh)

        val clientJar = File(gameDir, "client-$mc.jar")
        val serverBundlerJar = File(gameDir, "server-$mc.jar")
        val serverClassesJar = File(gameDir, "server-$mc-classes.jar")
        val joinedJar = File(gameDir, "joined-$mc.jar")
        val gameSurfaceJar = File(gameDir, "game-$mc-surface.jar")

        var refreshedVanillaOnce = false
        fun materialize() {
            val force = refresh && !refreshedVanillaOnce
            val repo = caches.syntheticRepoDir
            val ready = !force && clientJar.isFile && serverBundlerJar.isFile && serverClassesJar.isFile &&
                joinedJar.isFile && gameSurfaceJar.isFile &&
                SyntheticRepo.isInstalled(repo, SyntheticRepo.GAME, mc) &&
                SyntheticRepo.isInstalled(repo, SyntheticRepo.MOD, mc) &&
                SyntheticRepo.isInstalled(repo, SyntheticRepo.SERVER, mc)
            if (ready) return
            if (force) refreshedVanillaOnce = true

            val info = mojangMeta.versionInfo
            val clientSpec = info.client ?: error("No client jar published for Minecraft $mc")
            val serverSpec = info.server ?: error("No server jar published for Minecraft $mc")

            FileDownloads.download(clientSpec.url, clientJar, expectedSha1 = clientSpec.sha1, refresh = force)
            FileDownloads.download(serverSpec.url, serverBundlerJar, expectedSha1 = serverSpec.sha1, refresh = force)

            if (force || !serverClassesJar.isFile) SideJarDiff.extractBundlerServerJar(serverBundlerJar, serverClassesJar)
            if (force || !joinedJar.isFile) SideJarDiff.mergeJoinedJar(clientJar, serverClassesJar, joinedJar)
            if (force || !gameSurfaceJar.isFile) SideJarDiff.buildGameSurfaceJar(clientJar, serverClassesJar, gameSurfaceJar)

            SyntheticRepo.install(repo, SyntheticRepo.GAME, mc, gameSurfaceJar, force = force)
            SyntheticRepo.install(repo, SyntheticRepo.MOD, mc, joinedJar, force = force)
            SyntheticRepo.install(repo, SyntheticRepo.SERVER, mc, serverClassesJar, force = force)
        }

        val projRepo = model.projectSyntheticRepoDir
        val stubVer = model.modStubVersion
        val sharedSpec = model.sharedModSpec
        var refreshedStubOnce = false
        fun materializeModStub() {
            if (projRepo == null) return
            val force = refresh && !refreshedStubOnce
            if (!force && SyntheticRepo.isInstalled(projRepo, SyntheticRepo.MOD, stubVer)) return
            if (force) refreshedStubOnce = true
            val tmpJar = File(projRepo, "mod-stub-$stubVer.tmp.jar")
            try {
                JarBytecodeTransformer.applyClassTweaker(joinedJar, tmpJar, sharedSpec)
                SyntheticRepo.install(projRepo, SyntheticRepo.MOD, stubVer, tmpJar, force = force)
            } finally {
                tmpJar.delete()
            }
        }

        val prepareTask = project.tasks.register("mmpPrepareVanilla") {
            group = "mmp"
            inputs.properties(mapOf("mc" to mc, "refresh" to model.refreshMeta))
            outputs.files(clientJar, serverBundlerJar, serverClassesJar, joinedJar, gameSurfaceJar)
            doLast { materialize() }
        }

        if (model.projectSyntheticRepoDir != null) {
            val stubDir = model.projectSyntheticRepoDir.resolve(
                "${SyntheticRepo.GROUP.replace('.', '/')}/${SyntheticRepo.MOD}/${model.modStubVersion}"
            )
            project.tasks.register("mmpPrepareModStub") {
                group = "mmp"
                dependsOn(prepareTask)
                model.sharedModAccessFile?.let { inputs.file(it) }
                outputs.files(
                    stubDir.resolve("${SyntheticRepo.MOD}-${model.modStubVersion}.jar"),
                    stubDir.resolve("${SyntheticRepo.MOD}-${model.modStubVersion}.pom"),
                )
                doLast { materializeModStub() }
            }
        }

        if (System.getProperty("idea.sync.active") == "true") {
            materialize()
            materializeModStub()
            val cachedCb = model.paperBuildNumber?.let { File(caches.rootDir, "paper/$mc-$it/versions/$mc/paper-$mc.jar") }?.takeIf { it.isFile }
                ?: File(gameDir, "spigot/$mc/spigot-$mc-unpacked.jar").takeIf { it.isFile }
            if (cachedCb != null) installCraftBukkitStub(caches.syntheticRepoDir, mc, cachedCb)
        }

        val clientRuntimeLibs = if (model.anyClient) {
            project.configurations.maybeCreate("mmpMojangClientRuntime").apply {
                isCanBeConsumed = false
                isCanBeResolved = true
                isTransitive = false
                withDependencies {
                    mojangMeta.versionInfo.runtimeCoordinates.forEach { add(project.dependencies.create(it)) }
                }
            }
        } else null

        val assetsTask = if (model.anyClient) registerDownloadAssetsTask(project, mojangMeta, caches, refresh) else null

        kotlin.sourceSets.getByName("gameMain").dependencies {
            compileOnly(SyntheticRepo.coordinate(SyntheticRepo.GAME, mc))
        }
        project.configurations.getByName("gameMainCompileOnly").withDependencies {
            materialize()
            materializeModStub()
            mojangMeta.versionInfo.sharedCompileCoordinates.forEach { add(project.dependencies.create(it)) }
        }

        if (model.anyMod) {
            kotlin.sourceSets.getByName("modMain").dependencies {
                compileOnly(SyntheticRepo.coordinate(SyntheticRepo.MOD, model.modStubVersion))
            }
            project.configurations.getByName("modMainCompileOnly").withDependencies {
                materialize()
                materializeModStub()
                mojangMeta.versionInfo.clientOnlyCompileCoordinates.forEach { add(project.dependencies.create(it)) }
            }
        }

        if (model.anyPlugin) {
            kotlin.sourceSets.getByName("pluginMain").dependencies {
                compileOnly(SyntheticRepo.coordinate(SyntheticRepo.SERVER, mc))
            }
        }

        if (model.anyBukkit && SyntheticRepo.isInstalled(caches.syntheticRepoDir, SyntheticRepo.CRAFTBUKKIT, mc)) {
            kotlin.sourceSets.getByName("bukkitMain").dependencies {
                compileOnly(SyntheticRepo.coordinate(SyntheticRepo.CRAFTBUKKIT, mc))
            }
        }

        return VanillaArtifacts(
            mojangMeta = mojangMeta,
            prepareTask = prepareTask,
            clientJar = clientJar,
            serverBundlerJar = serverBundlerJar,
            serverClassesJar = serverClassesJar,
            joinedJar = joinedJar,
            clientRuntimeLibs = clientRuntimeLibs,
            assetsTask = assetsTask,
        )
    }

    internal fun installCraftBukkitStub(
        syntheticRepoDir: File,
        mcVersion: String,
        serverJar: File,
        force: Boolean = false,
    ) {
        if (!serverJar.isFile) return
        if (!force && SyntheticRepo.isInstalled(syntheticRepoDir, SyntheticRepo.CRAFTBUKKIT, mcVersion)) return
        val tmpStub = File(syntheticRepoDir, "craftbukkit-$mcVersion.tmp.jar")
        try {
            if (SideJarDiff.extractPrefixJar(serverJar, tmpStub, "org/bukkit/craftbukkit/") > 0) {
                SyntheticRepo.install(syntheticRepoDir, SyntheticRepo.CRAFTBUKKIT, mcVersion, tmpStub, force = force)
            }
        } finally {
            tmpStub.delete()
        }
    }
}
