package com.example.demo.bungee

import com.example.demo.Greeting
import com.example.demo.getLogger
import net.md_5.bungee.api.plugin.Plugin

class ExampleBungeePlugin : Plugin() {
    override fun onEnable() {
        getLogger().info(Greeting().greet())
    }
}
