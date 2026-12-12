package com.example.demo

class FabricPlatform : Platform {
    override val name: String = "Fabric"
}

actual fun getPlatform(): Platform = FabricPlatform()
