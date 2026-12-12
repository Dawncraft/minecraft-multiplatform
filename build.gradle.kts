import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    `kotlin-dsl`
    id("com.gradle.plugin-publish") version "2.2.1"
}

group = "io.github.dawncraft"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20")
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("org.ow2.asm:asm:9.11")
    implementation("org.ow2.asm:asm-commons:9.11")

    testImplementation("junit:junit:4.13.2")
    testImplementation(gradleTestKit())
}

gradlePlugin {
    website.set("https://github.com/Dawncraft/minecraft-multiplatform")
    vcsUrl.set("https://github.com/Dawncraft/minecraft-multiplatform.git")
    plugins {
        create("mmp") {
            id = "io.github.dawncraft.mmp"
            implementationClass = "io.github.dawncraft.mmp.MmpPlugin"
            displayName = "MMP — Minecraft Multiplatform"
            description = "Build Fabric, Forge, NeoForge, Paper, Spigot, Sponge, Velocity, and BungeeCord jars from a single Kotlin Multiplatform module (Minecraft 26.1+)."
            tags.set(
                listOf(
                    "minecraft",
                    "kotlin",
                    "kotlin-multiplatform",
                    "fabric",
                    "neoforge",
                    "paper",
                )
            )
        }
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/licenses/MIT")
                }
            }
        }
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

val functionalTest = sourceSets.create("functionalTest")

dependencies {
    "functionalTestImplementation"("junit:junit:4.13.2")
    "functionalTestImplementation"(gradleTestKit())
}

tasks.register<Test>("functionalTest") {
    testClassesDirs = functionalTest.output.classesDirs
    classpath = functionalTest.runtimeClasspath
    useJUnit()
    systemProperty("plugin.dir", project.projectDir.absolutePath)
    // Propagate the active Gradle user home to TestKit runners so warm caches hit immediately.
    systemProperty("mmp.gradleUserHome", gradle.gradleUserHomeDir.absolutePath)
    shouldRunAfter(tasks.named("test"))
}

tasks.withType<Test>().configureEach {
    useJUnit()
}

tasks.named("check") {
    dependsOn("functionalTest")
}
