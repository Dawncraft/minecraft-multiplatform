package com.example.demo.bukkit

import com.example.demo.Greeting
import com.example.demo.getLogger
import org.bukkit.plugin.java.JavaPlugin

class ExampleBukkitPlugin : JavaPlugin() {
    override fun onEnable() {
        getLogger().info(Greeting().greet())
    }
}
