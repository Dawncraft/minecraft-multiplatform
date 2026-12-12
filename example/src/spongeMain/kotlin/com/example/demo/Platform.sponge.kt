package com.example.demo

class SpongePlatform : Platform {
    override val name: String = "Sponge"
}

actual fun getPlatform(): Platform = SpongePlatform()
