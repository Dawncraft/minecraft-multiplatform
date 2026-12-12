package com.example.demo.forge

import com.example.demo.ExampleBlocks
import com.example.demo.Greeting
import com.example.demo.MOD_ID
import com.example.demo.getLogger
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.level.block.Block
import net.minecraftforge.fml.common.Mod
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext
import net.minecraftforge.registries.DeferredRegister
import net.minecraftforge.registries.ForgeRegistries
import net.minecraftforge.registries.RegistryObject

@Mod(MOD_ID)
class ExampleForgeMod(context: FMLJavaModLoadingContext) {
    private val logger = getLogger()

    init {
        logger.info(Greeting().greet())

        val modBusGroup = context.modBusGroup
        BLOCKS.register(modBusGroup)
        ITEMS.register(modBusGroup)
        logger.info("Registered block ${ExampleBlocks.EXAMPLE_BLOCK_ID}")
    }

    companion object {
        val BLOCKS: DeferredRegister<Block> = DeferredRegister.create(ForgeRegistries.BLOCKS, MOD_ID)
        val ITEMS: DeferredRegister<Item> = DeferredRegister.create(ForgeRegistries.ITEMS, MOD_ID)

        val EXAMPLE_BLOCK: RegistryObject<Block> =
            BLOCKS.register(ExampleBlocks.EXAMPLE_BLOCK_NAME, ExampleBlocks::createExampleBlock)

        val EXAMPLE_BLOCK_ITEM: RegistryObject<BlockItem> =
            ITEMS.register(ExampleBlocks.EXAMPLE_BLOCK_NAME) {
                ExampleBlocks.createExampleBlockItem(EXAMPLE_BLOCK.get())
            }
    }
}
