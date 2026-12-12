package com.example.demo

interface ExampleLogger {
    fun info(message: String)
    fun warn(message: String)
    fun error(message: String, throwable: Throwable? = null)
}

expect fun getLogger(name: String = MOD_ID): ExampleLogger
