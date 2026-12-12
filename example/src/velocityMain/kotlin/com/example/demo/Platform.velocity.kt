package com.example.demo

class VelocityPlatform : Platform {
    override val name: String = "Velocity"
}

actual fun getPlatform(): Platform = VelocityPlatform()
