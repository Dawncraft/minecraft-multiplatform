# Minecraft Multiplatform

[![Gradle Plugin Portal](https://img.shields.io/gradle-plugin-portal/v/io.github.dawncraft.mmp)](https://plugins.gradle.org/plugin/io.github.dawncraft.mmp)
![Minecraft](https://img.shields.io/badge/Minecraft-26.1%2B-62B47A)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-7F52FF?logo=kotlin&logoColor=white)
![Java](https://img.shields.io/badge/Java-25%2B-ED8B00?logo=openjdk&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-9.0%2B-02303A?logo=gradle&logoColor=white)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

English | [中文](README_zh.md)

Build Fabric, Forge, NeoForge, Paper, Spigot, Sponge, Velocity, and BungeeCord jars from a single Kotlin Multiplatform module for **Minecraft 26.1+**.

Requires **JDK 25+** and **Gradle 9.0+** (plus `git` if you enable Spigot).

## Features

- Single-module multiplatform builds for 8 Minecraft platforms with no runtime dependency
- Shared source sets across mods, server plugins, Bukkit/CraftBukkit, and proxies
- Access Widener, Class Tweaker, Access Transformer, and Interface Injection support
- Mixin support (including shared Java mixins across mod platforms)
- Dependency nesting (Jar-in-Jar / JarJar) and shading with package relocation
- Local client, server, DataGen, GameTest runs, and IntelliJ IDEA run configuration generation

## Usage

### 1. Apply the plugin

Enable only the platforms you need in `build.gradle.kts`:

```kotlin
plugins {
    id("io.github.dawncraft.mmp") version "0.1.0"
}

group = "com.example"
version = "1.0.0"

minecraft {
    minecraftVersion = "26.4"
    modId = "my_mod"                            // required when using forge or neoforge

    fabric {
        version = "0.20.1"
        adapterVersion = "1.14.1+kotlin.2.4.20"
    }
    forge      { version = "67.0.4" }
    neoforge   { version = "0.24-beta" }
    paper      { version = "64-alpha" }
    spigot     { version = "R0.1-SNAPSHOT" }
    sponge {
        version = "22.0.0-SNAPSHOT"
        vanillaBuild = "22.0.0-RC2952"
    }
    velocity   { version = "4.3.1" }
    bungeecord { version = "1.21-R0.4" }
}
```

### 2. Organize your code

Place shared and platform-specific code in the corresponding source sets:

```text
src/
 ├─ commonMain/         # shared across all platforms
 ├─ proxyMain/          # shared between Velocity and BungeeCord
 └─ gameMain/           # shared across all mods and server plugins
     ├─ modMain/        # shared across Fabric, Forge, and NeoForge
     │   ├─ fabricMain/
     │   ├─ forgeMain/
     │   └─ neoforgeMain/
     └─ pluginMain/     # shared across Paper, Spigot, and Sponge
         ├─ bukkitMain/ # shared between Paper and Spigot
         │   ├─ paperMain/
         │   └─ spigotMain/
         └─ spongeMain/
```

Put each platform's descriptor file in its `resources/` folder (`fabric.mod.json`, `META-INF/mods.toml`, `META-INF/neoforge.mods.toml`, `plugin.yml`, `META-INF/sponge_plugins.json`, `velocity-plugin.json`). You can use `${VERSION}`, `${MC_VERSION}`, `${KOTLIN_VERSION}`, `${MOD_ID}`, and `${FLK_VERSION}` as placeholders.

### 3. Optional platform features

**Access Widener / Access Transformer / Interface Injection**

```kotlin
minecraft {
    mods {
        accessWidener = file("src/modMain/resources/my_mod.accesswidener")
    }
    fabric {
        classTweaker = file("src/fabricMain/resources/my_mod.classtweaker")
    }
    forge {
        accessTransformers.from("src/forgeMain/resources/META-INF/accesstransformer.cfg")
    }
    neoforge {
        accessTransformers.from("src/neoforgeMain/resources/META-INF/accesstransformer.cfg")
        interfaceInjectionData.from("src/neoforgeMain/resources/interfaces.json")
    }
}
```

**Mixins**

```kotlin
minecraft {
    mods {
        mixinHotSwap = true
    }
    forge {
        mixinConfigs.add("my_mod.mixins.json")
    }
}
```

Shared Java mixins can be placed in `src/modMain/java/`.

**Nesting & shading dependencies**

```kotlin
dependencies {
    modInclude("com.example:shared-lib:1.0.0")
    fabricInclude("com.example:fabric-lib:1.0.0")
    forgeJarJar("com.example:forge-lib:1.0.0")
    neoforgeJarJar("com.example:neoforge-lib:1.0.0")
    pluginShade("com.example:plugin-lib:1.0.0") // or paperShade / spigotShade / spongeShade
    proxyShade("com.example:proxy-lib:1.0.0")   // or velocityShade / bungeecordShade
}

minecraft {
    plugins {
        relocate("com.example.lib", "com.myplugin.shaded.lib")
    }
    proxies {
        relocate("com.example.proxylib", "com.myproxy.shaded.lib")
    }
}
```

**Custom runs & DataGen**

```kotlin
minecraft {
    runs {
        dir = "run"
        eula = true
        jvmArgs = listOf("-Xmx4G")
    }
    fabric   { runs { datagen { outputDir.set(file("src/modMain/generated")) } } }
    forge    { runs { data { programArgs("--all", "--mod", "my_mod") }; clientData { }; gameTestServer { } } }
    neoforge { runs { clientData { }; serverData { }; gameTestServer { } } }
    paper    { runs { server { devPlugins.from(fileTree("dev-plugins")) } } }
}
```

### 4. Build and run

```bash
./gradlew build                 # build jars for all enabled platforms (output in build/libs/)
./gradlew check                 # run checks
./gradlew <platform>RunClient   # launch client (fabric / forge / neoforge)
./gradlew <platform>RunServer   # launch server (fabric / forge / neoforge / paper / spigot / sponge)
./gradlew mmpGenIdeaRuns        # generate IntelliJ IDEA run configurations
```

See [example/](example/) for a complete multi-platform project.

## License

[MIT](LICENSE)
