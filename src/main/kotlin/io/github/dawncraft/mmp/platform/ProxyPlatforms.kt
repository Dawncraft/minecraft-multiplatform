package io.github.dawncraft.mmp.platform

import io.github.dawncraft.mmp.PlatformId

internal object ProxyPlatforms {

    fun wireVelocity(ctx: PlatformContext) {
        ctx.target(PlatformId.VELOCITY)
        ctx.kotlin.sourceSets.getByName(PlatformId.VELOCITY.sourceSetName).dependencies {
            compileOnly("com.velocitypowered:velocity-api:${requireNotNull(ctx.model.velocityApiVersion)}")
        }
    }

    fun wireBungeeCord(ctx: PlatformContext) {
        ctx.target(PlatformId.BUNGEECORD)
        ctx.kotlin.sourceSets.getByName(PlatformId.BUNGEECORD.sourceSetName).dependencies {
            compileOnly("net.md-5:bungeecord-api:${requireNotNull(ctx.model.bungeecordApiVersion)}")
        }
    }
}
