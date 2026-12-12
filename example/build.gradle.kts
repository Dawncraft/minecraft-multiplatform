plugins {
    id("io.github.dawncraft.mmp")
}

group = "com.example.demo"
version = "0.1.0"

minecraft {
    minecraftVersion = "26.4"
    modId = "mmp_demo"

    fabric {
        version = "0.20.1"
        adapterVersion = "1.14.1+kotlin.2.4.20"
    }
    neoforge   { version = "0.24-beta" }
    forge      { version = "67.0.4" }
    paper      { version = "64-alpha" }
    spigot     { version = "R0.1-SNAPSHOT" }
    sponge {
        version = "22.0.0-SNAPSHOT"
        vanillaBuild = "22.0.0-RC2952"
    }
    velocity   { version = "4.3.1" }
    bungeecord { version = "1.21-R0.4" }
}
