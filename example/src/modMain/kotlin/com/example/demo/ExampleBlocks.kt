package com.example.demo

import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.material.MapColor

object ExampleBlocks {

    const val EXAMPLE_BLOCK_NAME = "example_block"

    val EXAMPLE_BLOCK_ID: Identifier = Identifier.fromNamespaceAndPath(MOD_ID, EXAMPLE_BLOCK_NAME)

    val EXAMPLE_BLOCK_KEY: ResourceKey<Block> =
        ResourceKey.create(Registries.BLOCK, EXAMPLE_BLOCK_ID)

    val EXAMPLE_BLOCK_ITEM_KEY: ResourceKey<Item> =
        ResourceKey.create(Registries.ITEM, EXAMPLE_BLOCK_ID)

    fun createExampleBlock(): Block = Block(
        BlockBehaviour.Properties.of()
            .setId(EXAMPLE_BLOCK_KEY)
            .mapColor(MapColor.STONE)
            .strength(1.5f, 6.0f),
    )

    fun createExampleBlockItem(block: Block): BlockItem = BlockItem(
        block,
        Item.Properties()
            .setId(EXAMPLE_BLOCK_ITEM_KEY)
            .useBlockDescriptionPrefix(),
    )
}
