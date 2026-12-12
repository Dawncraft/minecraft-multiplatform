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
                model.projectSyntheticRepoDir?.let { projRepo ->
                    forRepository {
                        repos.maven {
                            name = "MmpProjectSynthetic"
                            url = projRepo.toURI()
                            content { includeVersion(SyntheticRepo.GROUP, SyntheticRepo.MOD, model.modStubVersion) }
                        }
                    }
                }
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
            repos.exclusiveContent {
                forRepository {
                    repos.maven {
                        name = "MmpForgeAtOverlay"
                        url = File(model.projectMmpBuildDir, "transformed/forge-overlay/repo").toURI()
                    }
                }
                filter { includeVersionByRegex("net\\.minecraftforge", "forge", ".+-at\\.[0-9a-f]+") }
            }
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
        if (model.anyBukkit || model.anyProxy) {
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
        val needBungeeSnapshots = model.isEnabled(PlatformId.BUNGEECORD)
        if (model.isEnabled(PlatformId.SPIGOT)) {
            val m2Base = System.getProperty("maven.repo.local")?.takeIf { it.isNotBlank() }?.let(::File)
                ?: File(System.getProperty("user.home"), ".m2/repository")
            val localSpigot = File(m2Base, "org/spigotmc/spigot-api/${model.spigotApiVersion}")
            val localFiles = localSpigot.listFiles().orEmpty()
            val hasValidLocalSpigot = localSpigot.isDirectory &&
                localFiles.any { it.extension == "pom" } &&
                localFiles.any {
                    it.extension == "jar" && !it.name.endsWith("-sources.jar") && !it.name.endsWith("-javadoc.jar")
                }
            if (hasValidLocalSpigot) {
                repos.exclusiveContent {
                    forRepository { repos.mavenLocal() }
                    filter { includeGroup("org.spigotmc") }
                }
                if (needBungeeSnapshots) {
                    repos.maven {
                        name = "SpigotSnapshots"
                        url = URI.create("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
                        content { includeGroup("net.md-5") }
                    }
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
        } else if (needBungeeSnapshots) {
            repos.maven {
                name = "SpigotSnapshots"
                url = URI.create("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
                content { includeGroup("net.md-5") }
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
