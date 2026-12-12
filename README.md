# MMP — Minecraft Multiplatform

用 Kotlin 在**同一个模块**里写一套代码，同时打出 **Fabric、Forge、NeoForge**（Mod）、**Paper、Spigot、Sponge**（服务端插件）和 **Velocity、BungeeCord**（代理端插件）的 Jar 包。

MMP 只是一个 Gradle 构建插件（`id("io.github.dawncraft.mmp")`），不是前置框架，运行期没有任何额外依赖。跨平台差异直接用 Kotlin 原生的 `expect` / `actual` 处理。

> **仅支持 Minecraft 26.1 及以上版本。** Mojang 从 26.1 起彻底去掉了代码混淆，不再需要任何映射表（mappings）和字节码重映射（remap），这也是单模块跨 Mod 与服务端插件共用代码的前提。

---

## 目录怎么分

引入插件后，代码按用途放进对应的源码目录：

```text
src/
 ├─ commonMain/        ← 所有平台通用的纯 Kotlin 代码（不依赖任何游戏类，游戏端和代理端都能用）
 ├─ proxyMain/         ← Velocity 和 BungeeCord 共用的代理端代码（与游戏类完全隔离）
 └─ gameMain/          ← 所有游戏端共用的原版代码（含 ServerPlayer / ServerLevel / MinecraftServer 等逻辑服 NMS，禁止客户端类）
     ├─ modMain/       ← Fabric / Forge / NeoForge 共用的 Mod 代码与资源（含客户端渲染等完整原版类）
     │   ├─ fabricMain/
     │   ├─ forgeMain/
     │   └─ neoforgeMain/
     └─ pluginMain/    ← Paper / Spigot / Sponge 共用的服务端插件代码（含专用服 NMS）
         ├─ bukkitMain/← Paper 和 Spigot 共用的 Bukkit / CraftBukkit 代码
         │   ├─ paperMain/
         │   └─ spigotMain/
         └─ spongeMain/
```

### 为什么 Mod 和服务端插件能直接共用 NMS？

1. **名称天然一致**：26.1 之后，原版、Mod 加载器、Paper 和 Spigot 运行时的 `net.minecraft.*` 类名、方法名、字段名完全一致，Paper 和 Spigot 的 `org.bukkit.craftbukkit.*` 也不再带 `v1_xx_Rx` 版本号包名。
2. **按平台分别重编译**：传统多子模块项目把 `:common` 编译死成一份字节码再塞给各端，遇到服务端改过返回值或参数就会二进制不兼容。而在单模块 KMP 下，MMP 会让每个平台拿着源码**各自对着自己真实的补丁包重新编译一遍**：
   - 编译 Fabric / Forge / NeoForge 时，对着各自加载器的游戏包编译；
   - 编译 Paper 时，自动用官方 Paperclip 打出当前版本的真实 Paper 服务端包来编译；
   - 编译 Spigot 时，自动用 BuildTools 产出的真实 Spigot 服务端包来编译。
3. **Bukkit 转 NMS 也能只写一次**：在 `bukkitMain` 里可以直接写 `(player as CraftPlayer).handle` 或 `(server as CraftServer).server`，拿到 `ServerPlayer` / `MinecraftServer` 后直接传给 `gameMain` 或 `pluginMain` 里的共用函数。如果 `gameMain` / `pluginMain` 不小心调到了极少数被 Paper/Spigot 改掉方法签名的原版方法，打包编译时就会直接报错，用 `expect` / `actual` 拆开即可，不会留到开服才崩。

### 编译期防跨端误调

`gameMain` / `pluginMain` / `bukkitMain` 面向的服务端插件环境不包含 `net.minecraft.client.*`；`gameMain` 同时面向客户端与服务端，也不包含专用服专属的 `net.minecraft.server.dedicated.*`。

执行 `./gradlew check` 时，MMP 会通过 `mmpCheckSideIsolation` 对 `commonMain`、`proxyMain`、`gameMain`、`pluginMain`、`bukkitMain` 执行边界扫描，同时 Paper / Spigot / Sponge 编译直接对着真实服务端 Jar 进行，任何违规跨端引用都会在构建阶段直接拦截。

---

## 快速上手

### 环境要求

- **JDK 25+**（Minecraft 26.x 运行与编译要求 Java 25）
- **Gradle 9.0+**（仓库自带 Gradle 9.7.1 Wrapper）
- 如果启用了 **Spigot**，系统 `PATH` 里需要装有 `git`（供官方 BuildTools 拉取源码构建服务端）

### 1. 引入插件并配置目标平台（`build.gradle.kts`）

插件已发布在 Gradle Plugin Portal，直接通过 `plugins` 块引入即可（无需额外配置仓库）。写哪个平台的代码块就编译哪个平台，不写就不启用；各平台互相独立（例如只写 `paper` 时不需要配 `spigot` 或 `modId`）。所有版本号均显式指定，插件不会偷偷联网查“最新版”：

```kotlin
plugins {
    id("io.github.dawncraft.mmp") version "0.1.0"
}

group = "com.example"
version = "1.0.0"

minecraft {
    minecraftVersion = "26.4"
    modId = "my_mod"                            // 启用 forge 或 neoforge 时必填（仅限小写字母、数字、下划线）

    fabric {
        version = "0.20.1"                      // fabric-loader 版本
        adapterVersion = "1.14.1+kotlin.2.4.20" // fabric-language-kotlin 版本
    }
    neoforge   { version = "0.24-beta" }        // 对应 neoforge 26.4.0.24-beta
    forge      { version = "67.0.4" }           // 对应 forge 26.4-67.0.4
    paper      { version = "64-alpha" }         // 对应 paper-api 26.4.build.64-alpha
    spigot     { version = "R0.1-SNAPSHOT" }    // 对应 spigot-api 26.4-R0.1-SNAPSHOT
    sponge {
        version = "22.0.0-SNAPSHOT"             // spongeapi 版本
        vanillaBuild = "22.0.0-RC2952"          // SpongeVanilla 服务端版本（用于本地运行调试）
    }
    velocity   { version = "4.3.1" }
    bungeecord { version = "1.21-R0.4" }
}
```

如果你想给某几个平台单独加一层自定义共用目录（比如只给 Forge 和 NeoForge 共用的 `fmlMain`），直接用标准 KMP 语法挂载即可：

```kotlin
kotlin {
    val fmlMain = sourceSets.create("fmlMain") {
        dependsOn(sourceSets["modMain"])
    }
    targets.matching { it.name == "forge" || it.name == "neoforge" }
        .configureEach { compilations.getByName("main").defaultSourceSet.dependsOn(fmlMain) }
}
```

---

## 平台描述文件与变量替换

插件不搞黑盒元数据生成器，各平台的描述文件直接手写在对应目录的 `resources` 下：

| 平台 | 文件路径 |
|---|---|
| Fabric | `src/fabricMain/resources/fabric.mod.json` |
| Forge | `src/forgeMain/resources/META-INF/mods.toml` |
| NeoForge | `src/neoforgeMain/resources/META-INF/neoforge.mods.toml` |
| Paper | `src/paperMain/resources/plugin.yml` |
| Spigot | `src/spigotMain/resources/plugin.yml` |
| Sponge | `src/spongeMain/resources/META-INF/sponge_plugins.json` |
| Velocity | `src/velocityMain/resources/velocity-plugin.json` |
| BungeeCord | `src/bungeecordMain/resources/plugin.yml` |

文本资源文件（`json` / `toml` / `yml` / `properties` / `mcmeta` 等）里支持用 `${变量名}` 或 `@变量名@` 引用构建变量（不区分大小写）：

- `VERSION`：项目的 `version`
- `MC_VERSION`：`minecraftVersion`
- `KOTLIN_VERSION`：插件编译使用的 Kotlin 版本（当前为 `2.4.20`）
- `MOD_ID`：`modId`（配置了该项时可用）
- `FLK_VERSION`：`fabric.adapterVersion`（Fabric 默认模式下可用）

如果写错了变量名（比如 `${VRESION}`），打包时会直接报错并提示可用变量，避免把没替换的占位符静默打进包里。

---

## Kotlin 运行时怎么打进包里

默认不用操心，插件已经按各平台的惯例配好了默认策略：

- **Fabric**（默认 `ADAPTER`）：自动把 `fabric-language-kotlin` 以 Jar-in-Jar 嵌进 `META-INF/jars/`。
- **Forge / NeoForge**（默认 `NONE`）：FML 原生支持反射实例化带无参构造函数的 Kotlin `@Mod` 类；正式打包时自动通过 JarJar 把 `kotlin-stdlib` 嵌进 `META-INF/jarjar/`，开发期直接走类路径。
- **Paper / Spigot**（默认 `LIBRARIES`）：不往插件包里塞标准库，你在 `plugin.yml` 里写好 `libraries: ['org.jetbrains.kotlin:kotlin-stdlib:${KOTLIN_VERSION}']`，服务端启动时会自动下载并加载。
- **Sponge / Velocity / BungeeCord**（默认 `BUNDLE`）：这几个平台的插件类加载器互相隔离，打包时自动把 `kotlin-stdlib` 合并进插件 Jar。

如需覆盖默认行为（例如想把 Paper 插件也打成 fat jar），可在对应平台块里加 `kotlinRuntime = KotlinRuntimeStrategy.BUNDLE`。

---

## 打包与本地一键运行

```bash
# 编译并打出所有已启用平台的 Jar 包（输出在 build/libs/）
./gradlew build

# 一键在本地启动对应平台的服务端或客户端（运行目录默认在 run/<平台>-<client|server>/）
./gradlew fabricRunServer
./gradlew fabricRunClient
./gradlew forgeRunServer
./gradlew forgeRunClient
./gradlew neoforgeRunServer
./gradlew neoforgeRunClient
./gradlew paperRunServer
./gradlew spigotRunServer
./gradlew spongeRunServer

# 生成 IntelliJ IDEA 右上角的一键运行配置（不会覆盖你手动改过的同名配置）
./gradlew mmpGenIdeaRuns

# 查看当前源集树或各平台实际生效的编译依赖（排查问题时很有用）
./gradlew mmpPrintModel
./gradlew mmpPrintClasspaths
```

服务端运行默认自动生成 `eula.txt`（`eula=true`），可以通过以下配置修改运行目录、JVM 参数或关闭自动同意 EULA：

```kotlin
minecraft {
    runs {
        dir = "run"
        eula = true
        jvmArgs = listOf("-Xmx4G")
    }
}
```

### 常见问题与提示

1. **首次构建耗时**：Forge（官方 `minecraft-mavenizer`）、NeoForge（官方 `NeoForm Runtime`）和 Spigot（官方 `BuildTools`）在第一次跑的时候需要现场下载原版包并打补丁，各自大概需要 5～10 分钟。产物统一缓存在全局 `GRADLE_USER_HOME/caches/mmp/` 下，所有项目共用，做完一次之后再构建都是秒过。若需强制重新拉取元数据，加 `-Pmmp.refreshMeta`。
2. **配置期提示 `jvm() Kotlin Target Already Declared`**：这是 Kotlin Multiplatform 插件对“单模块声明多个 JVM Target”打印的提示日志，实际的拦截任务已被 MMP 关闭，不影响编译、打包和 IDE 导入，直接忽略即可。

---

## 仓库自身开发命令

本仓库根目录就是插件源码，`example/` 是一个同时开启了全部 8 个平台的完整示例工程：

```bash
./gradlew test                          # 运行插件单元测试
./gradlew functionalTest                # 运行 TestKit 端到端测试
./gradlew -p example assemble check     # 编译打包八平台示例工程并执行跨端隔离检查
```
