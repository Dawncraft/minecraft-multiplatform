package com.example.demo

import org.apache.logging.log4j.LogManager

actual fun getLogger(name: String): ExampleLogger {
    val delegate = LogManager.getLogger(name)
    return object : ExampleLogger {
        override fun info(message: String) = delegate.info(message)
        override fun warn(message: String) = delegate.warn(message)
        override fun error(message: String, throwable: Throwable?) =
            if (throwable != null) delegate.error(message, throwable) else delegate.error(message)
    }
}
