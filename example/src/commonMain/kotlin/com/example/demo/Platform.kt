package com.example.demo

const val MOD_ID = "mmp_demo"

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
