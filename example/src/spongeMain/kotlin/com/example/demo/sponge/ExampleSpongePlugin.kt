package com.example.demo.sponge

import com.example.demo.Greeting
import com.example.demo.MOD_ID
import com.example.demo.getLogger
import com.google.inject.Inject
import org.spongepowered.plugin.PluginContainer
import org.spongepowered.plugin.builtin.jvm.Plugin

@Plugin(MOD_ID)
class ExampleSpongePlugin @Inject constructor(private val container: PluginContainer) {
    init {
        getLogger().info(Greeting().greet())
    }
}
