package io.github.dawncraft.mmp.internal

import org.gradle.api.Project
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.bundling.Jar
import io.github.dawncraft.mmp.KotlinRuntimeStrategy
import io.github.dawncraft.mmp.PlatformId
import org.gradle.api.GradleException

internal object ResourceTokens {

    private val TOKEN_REGEX = Regex("""\$\{(\w+)\}|@(\w+)@""")
    private val TEXT_PATTERNS = listOf(
        "**/*.json", "**/*.toml", "**/*.yml", "**/*.yaml", "**/*.properties",
        "**/*.mcmeta", "**/*.txt", "**/*.cfg", "**/*.lang",
    )

    fun expand(line: String, tokens: Map<String, String>): String =
        TOKEN_REGEX.replace(line) { match ->
            val key = match.groupValues[1].ifEmpty { match.groupValues[2] }.uppercase()
            tokens[key] ?: throw GradleException(
                "Unknown resource token '${match.value}' — known tokens: ${tokens.keys.joinToString(", ")}"
            )
        }

    fun wireProcessResources(project: Project, model: BuildModel) {
        val tokens = buildMap {
            put("VERSION", project.version.toString())
            put("MC_VERSION", model.mcVersion)
            put("KOTLIN_VERSION", Toolchain.KOTLIN)
            model.flkVersion?.let { put("FLK_VERSION", it) }
            model.modId?.let { put("MOD_ID", it) }
        }
        for (platform in model.enabledPlatforms) {
            project.tasks.matching { it.name == "${platform.targetName}ProcessResources" }
                .withType(Copy::class.java)
                .configureEach {
                    inputs.properties(tokens)
                    filesMatching(TEXT_PATTERNS) { filter { expand(it, tokens) } }
                }
        }
    }
}

internal object KotlinPackaging {

    fun wireAll(project: Project, model: BuildModel) {
        for (platform in model.enabledPlatforms) {
            val strategy = model.runtimeStrategy(platform)
            when {
                platform == PlatformId.FABRIC && strategy == KotlinRuntimeStrategy.ADAPTER && model.flkVersion != null ->
                    wireFabricJarInJar(project, model.flkVersion)
                platform.isFml && strategy == KotlinRuntimeStrategy.NONE ->
                    wireFmlJarJar(project, platform.targetName)
                strategy == KotlinRuntimeStrategy.BUNDLE ->
                    wireStdlibBundle(project, platform.targetName)
            }
        }
    }

    private fun wireFabricJarInJar(project: Project, flkVersion: String) {
        val flk = singleArtifact(project, "net.fabricmc:fabric-language-kotlin:$flkVersion")
        project.tasks.matching { it.name == "fabricJar" }
            .withType(Jar::class.java)
            .configureEach { into("META-INF/jars") { from(flk) } }
    }

    private fun wireFmlJarJar(project: Project, targetName: String) {
        val stdlib = singleArtifact(project, "org.jetbrains.kotlin:kotlin-stdlib:${Toolchain.KOTLIN}")
        val metadata = GSON.toJson(
            mapOf(
                "jars" to listOf(
                    mapOf(
                        "identifier" to mapOf("group" to "org.jetbrains.kotlin", "artifact" to "kotlin-stdlib"),
                        "version" to mapOf("range" to "[${Toolchain.KOTLIN},)", "artifactVersion" to Toolchain.KOTLIN),
                        "path" to "META-INF/jarjar/kotlin-stdlib-${Toolchain.KOTLIN}.jar",
                        "isObfuscated" to false,
                    )
                )
            )
        )
        project.tasks.matching { it.name == "${targetName}Jar" }
            .withType(Jar::class.java)
            .configureEach {
                into("META-INF/jarjar") { from(stdlib) }
                from(project.resources.text.fromString(metadata)) { rename { "META-INF/jarjar/metadata.json" } }
            }
    }

    private fun wireStdlibBundle(project: Project, targetName: String) {
        val stdlib = singleArtifact(project, "org.jetbrains.kotlin:kotlin-stdlib:${Toolchain.KOTLIN}")
        project.tasks.matching { it.name == "${targetName}Jar" }
            .withType(Jar::class.java)
            .configureEach {
                from(stdlib.elements.map { files -> files.map(project::zipTree) }) {
                    exclude(
                        "META-INF/MANIFEST.MF", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA",
                        "module-info.class", "META-INF/versions/*/module-info.class",
                    )
                }
            }
    }

    private fun singleArtifact(project: Project, notation: String) =
        project.configurations.detachedConfiguration(project.dependencies.create(notation))
            .apply { isTransitive = false }
}
