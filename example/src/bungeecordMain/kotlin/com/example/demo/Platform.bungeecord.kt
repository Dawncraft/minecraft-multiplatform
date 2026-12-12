package com.example.demo

class BungeeCordPlatform : Platform {
    override val name: String = "BungeeCord"
}

actual fun getPlatform(): Platform = BungeeCordPlatform()
