package com.example.demo

class ForgePlatform : Platform {
    override val name: String = "Forge"
}

actual fun getPlatform(): Platform = ForgePlatform()
