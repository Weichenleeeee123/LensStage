package com.lensstage.app.render

import com.pico.spatial.core.ecs.resource.*

internal fun mipmappedTexture(name: String, linear: Boolean = false) = TextureCreateOption().apply {
    this.name = name
    colorSpace = if (linear) TextureColorSpace.RAW else TextureColorSpace.SRGB
    mipmapMode = TextureMipmapMode.GENERATE_ALL
}

internal fun trilinearSampler(
    s: SamplerWrapMode = SamplerWrapMode.CLAMP_TO_EDGE,
    t: SamplerWrapMode = SamplerWrapMode.CLAMP_TO_EDGE,
) = MaterialTextureSampler().apply {
    sWrapMode = s
    tWrapMode = t
    minFilter = SamplerMinFilter.LINEAR_MIPMAP_LINEAR
    magFilter = SamplerMagFilter.LINEAR
}
