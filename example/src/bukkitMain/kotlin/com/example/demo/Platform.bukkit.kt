package com.example.demo

import org.bukkit.Bukkit

class BukkitPlatform : Platform {
    override val name: String = runCatching { Bukkit.getName() }.getOrDefault("Bukkit")
}

actual fun getPlatform(): Platform = BukkitPlatform()
