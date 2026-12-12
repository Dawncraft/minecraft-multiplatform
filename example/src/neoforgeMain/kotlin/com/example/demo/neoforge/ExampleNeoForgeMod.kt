package com.example.demo.neoforge

import com.example.demo.ExampleBlocks
import com.example.demo.Greeting
import com.example.demo.MOD_ID
import com.example.demo.getLogger
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.block.Block
import net.neoforged.bus.api.IEventBus
import net.neoforged.fml.common.Mod
import net.neoforged.neoforge.registries.DeferredBlock
import net.neoforged.neoforge.registries.DeferredItem
import net.neoforged.neoforge.registries.DeferredRegister
import java.util.function.Supplier

@Mod(MOD_ID)
class ExampleNeoForgeMod(modEventBus: IEventBus) {
    private val logger = getLogger()

    init {
        logger.info(Greeting().greet())

        BLOCKS.register(modEventBus)
        ITEMS.register(modEventBus)
        logger.info("Registered block ${ExampleBlocks.EXAMPLE_BLOCK_ID}")
    }

    companion object {
        val BLOCKS: DeferredRegister.Blocks = DeferredRegister.createBlocks(MOD_ID)
        val ITEMS: DeferredRegister.Items = DeferredRegister.createItems(MOD_ID)

        val EXAMPLE_BLOCK: DeferredBlock<Block> =
            BLOCKS.register(ExampleBlocks.EXAMPLE_BLOCK_NAME, Supplier(ExampleBlocks::createExampleBlock))

        val EXAMPLE_BLOCK_ITEM: DeferredItem<BlockItem> =
            ITEMS.register(
                ExampleBlocks.EXAMPLE_BLOCK_NAME,
                Supplier { ExampleBlocks.createExampleBlockItem(EXAMPLE_BLOCK.get()) },
            )
    }
}
