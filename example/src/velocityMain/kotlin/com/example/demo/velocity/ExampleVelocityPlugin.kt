package com.example.demo.velocity

import com.example.demo.Greeting
import com.example.demo.getLogger

class ExampleVelocityPlugin {
    init {
        getLogger().info(Greeting().greet())
    }
}
