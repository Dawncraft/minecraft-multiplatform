package com.example.demo

import java.util.logging.Level
import java.util.logging.Logger

actual fun getLogger(name: String): ExampleLogger {
    val delegate = Logger.getLogger(name)
    return object : ExampleLogger {
        override fun info(message: String) = delegate.info(message)
        override fun warn(message: String) = delegate.warning(message)
        override fun error(message: String, throwable: Throwable?) =
            if (throwable != null) delegate.log(Level.SEVERE, message, throwable) else delegate.severe(message)
    }
}
