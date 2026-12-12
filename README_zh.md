# Minecraft Multiplatform

[![Gradle Plugin Portal](https://img.shields.io/gradle-plugin-portal/v/io.github.dawncraft.mmp)](https://plugins.gradle.org/plugin/io.github.dawncraft.mmp)
![Minecraft](https://img.shields.io/badge/Minecraft-26.1%2B-62B47A)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-7F52FF?logo=kotlin&logoColor=white)
![Java](https://img.shields.io/badge/Java-25%2B-ED8B00?logo=openjdk&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-9.0%2B-02303A?logo=gradle&logoColor=white)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[English](README.md) | 中文

一个面向 **Minecraft 26.1+** 的 Kotlin Multiplatform Gradle 插件，用于在单个模块内同时构建 Fabric、Forge、NeoForge、Paper、Spigot、Sponge、Velocity 和 BungeeCord 的 Jar 包。

需要 **JDK 25+** 和 **Gradle 9.0+**（如果启用 Spigot，还需要本机安装 `git`）。

## 主要功能

- 单模块同时构建 8 个 Minecraft 平台的 Mod 与插件，无运行期依赖
- 按层级共享代码：通用代码、Mod 共用、服务端插件共用、Bukkit 共用、代理端共用
- 支持 Access Widener、Class Tweaker、Access Transformer 与接口注入
- 支持 Mixin（包括跨 Mod 端共用的 Java Mixin）
- 支持依赖嵌套打包（Jar-in-Jar / JarJar）与插件端 Shade、包名重定位
- 支持一键启动本地客户端、服务端、DataGen、GameTest，以及生成 IntelliJ IDEA 运行配置

## 使用方法

### 1. 引入插件并启用平台

在 `build.gradle.kts` 中配置需要的平台（未写出的平台不会启用）：

```kotlin
plugins {
    id("io.github.dawncraft.mmp") version "0.1.0"
}

group = "com.example"
version = "1.0.0"

minecraft {
    minecraftVersion = "26.4"
    modId = "my_mod"                            // 启用 forge 或 neoforge 时必填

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

### 2. 目录结构

按代码共享范围放进对应的源集目录：

```text
src/
 ├─ commonMain/         # 全平台共用
 ├─ proxyMain/          # Velocity 与 BungeeCord 共用
 └─ gameMain/           # 所有 Mod 与服务端插件共用
     ├─ modMain/        # Fabric、Forge、NeoForge 共用
     │   ├─ fabricMain/
     │   ├─ forgeMain/
     │   └─ neoforgeMain/
     └─ pluginMain/     # Paper、Spigot、Sponge 共用
         ├─ bukkitMain/ # Paper 与 Spigot 共用
         │   ├─ paperMain/
         │   └─ spigotMain/
         └─ spongeMain/
```

各平台的描述文件直接放在对应 `resources/` 目录下（`fabric.mod.json`、`META-INF/mods.toml`、`META-INF/neoforge.mods.toml`、`plugin.yml`、`META-INF/sponge_plugins.json`、`velocity-plugin.json`），支持 `${VERSION}`、`${MC_VERSION}`、`${KOTLIN_VERSION}`、`${MOD_ID}`、`${FLK_VERSION}` 占位符。

### 3. 常用功能配置

**Access Widener / Access Transformer / 接口注入**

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

**Mixin**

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

跨三端共用的 Java Mixin 可直接放在 `src/modMain/java/`。

**依赖嵌套与 Shade**

```kotlin
dependencies {
    modInclude("com.example:shared-lib:1.0.0")
    fabricInclude("com.example:fabric-lib:1.0.0")
    forgeJarJar("com.example:forge-lib:1.0.0")
    neoforgeJarJar("com.example:neoforge-lib:1.0.0")
    pluginShade("com.example:plugin-lib:1.0.0") // 单平台可使用 paperShade / spigotShade / spongeShade
    proxyShade("com.example:proxy-lib:1.0.0")   // 单平台可使用 velocityShade / bungeecordShade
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

**运行配置与 DataGen**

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

### 4. 构建与运行

```bash
./gradlew build                 # 构建所有已启用平台的 Jar（输出在 build/libs/）
./gradlew check                 # 运行检查
./gradlew <platform>RunClient   # 启动客户端（fabric / forge / neoforge）
./gradlew <platform>RunServer   # 启动服务端（fabric / forge / neoforge / paper / spigot / sponge）
./gradlew mmpGenIdeaRuns        # 生成 IntelliJ IDEA 运行配置
```

完整示例工程见 [example/](example/)。

## 许可证

[MIT](LICENSE)
