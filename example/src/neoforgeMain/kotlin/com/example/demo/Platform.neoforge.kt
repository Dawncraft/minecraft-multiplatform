package com.example.demo

class NeoForgePlatform : Platform {
    override val name: String = "NeoForge"
}

actual fun getPlatform(): Platform = NeoForgePlatform()
