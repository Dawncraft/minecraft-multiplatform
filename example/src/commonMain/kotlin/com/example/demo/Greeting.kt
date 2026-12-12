package com.example.demo

class Greeting {
    private val platform: Platform = getPlatform()

    fun greet(): String = "Hello from ${platform.name}!"
}
