package com.example.demo.fabric

import com.example.demo.ExampleBlocks
import com.example.demo.Greeting
import com.example.demo.getLogger
import net.fabricmc.api.ModInitializer
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries

class ExampleFabricMod : ModInitializer {
    private val logger = getLogger()

    override fun onInitialize() {
        logger.info(Greeting().greet())

        val block = Registry.register(
            BuiltInRegistries.BLOCK,
            ExampleBlocks.EXAMPLE_BLOCK_KEY,
            ExampleBlocks.createExampleBlock(),
        )
        Registry.register(
            BuiltInRegistries.ITEM,
            ExampleBlocks.EXAMPLE_BLOCK_ITEM_KEY,
            ExampleBlocks.createExampleBlockItem(block),
        )
        logger.info("Registered block ${ExampleBlocks.EXAMPLE_BLOCK_ID}")
    }
}
