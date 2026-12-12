package io.github.dawncraft.mmp.internal

import io.github.dawncraft.mmp.PlatformId
import org.gradle.api.Project
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import java.io.File
import java.net.URI

internal object MmpRepositories {

    fun register(project: Project, model: BuildModel) {
        if (!model.autoRepositories) return
        val repos = project.repositories

        fun releaseRepo(name: String, url: URI, extra: MavenArtifactRepository.() -> Unit = {}) {
            repos.maven {
                this.name = name
                this.url = url
                mavenContent { releasesOnly() }
                extra()
            }
        }

        if (model.anyGame) {
            repos.exclusiveContent {
                forRepository {
                    repos.maven {
                        name = "MmpSynthetic"
                        url = model.caches.syntheticRepoDir.toURI()
                    }
                }
                filter { includeGroup(SyntheticRepo.GROUP) }
            }
        }

        if (model.isEnabled(PlatformId.FORGE)) {
            val forgeTag = "${model.mcVersion}-${requireNotNull(model.forgeBuild)}"
            releaseRepo("MmpMavenizedForge", File(model.caches.rootDir, "mavenizer/forge-$forgeTag/repo").toURI())
        }

        if (model.anyGame) {
            releaseRepo("Mojang", URI.create("https://libraries.minecraft.net/")) {
                metadataSources {
                    mavenPom()
                    artifact()
                }
            }
        }

        repos.mavenCentral { mavenContent { releasesOnly() } }

        if (model.isEnabled(PlatformId.FABRIC)) {
            releaseRepo("Fabric", URI.create("https://maven.fabricmc.net/"))
        }
        if (model.anyBukkit || model.isEnabled(PlatformId.VELOCITY)) {
            repos.maven {
                name = "PaperMC"
                url = URI.create("https://repo.papermc.io/repository/maven-public/")
            }
        }
        if (model.isEnabled(PlatformId.NEOFORGE)) {
            releaseRepo("NeoForged", URI.create("https://maven.neoforged.net/releases"))
        }
        if (model.isEnabled(PlatformId.FORGE)) {
            releaseRepo("MinecraftForge", URI.create("https://maven.minecraftforge.net/")) {
                // Force net.minecraftforge:forge to resolve from MmpMavenizedForge rather than the empty upstream POM.
                content { excludeModule("net.minecraftforge", "forge") }
            }
        }
        if (model.isEnabled(PlatformId.SPIGOT)) {
            val localSpigot = File(System.getProperty("user.home"), ".m2/repository/org/spigotmc/spigot-api/${model.spigotApiVersion}")
            if (localSpigot.isDirectory) {
                repos.exclusiveContent {
                    forRepository { repos.mavenLocal() }
                    filter { includeGroup("org.spigotmc") }
                }
            } else {
                val spigotGroups = listOf("org.spigotmc", "org.bukkit", "net.md-5")
                repos.mavenLocal { content { spigotGroups.forEach(::includeGroup) } }
                repos.maven {
                    name = "SpigotSnapshots"
                    url = URI.create("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
                    content { spigotGroups.forEach(::includeGroup) }
                }
            }
        }
        if (model.isEnabled(PlatformId.SPONGE)) {
            repos.maven {
                name = "Sponge"
                url = URI.create("https://repo.spongepowered.org/repository/maven-public/")
            }
        }
    }
}
