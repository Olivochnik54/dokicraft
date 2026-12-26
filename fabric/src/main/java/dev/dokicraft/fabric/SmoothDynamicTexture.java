package dev.dokicraft.fabric;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.renderer.texture.DynamicTexture;

import java.util.function.Supplier;

/** Dynamic texture with linear minification/magnification instead of the default pixelated sampling. */
final class SmoothDynamicTexture extends DynamicTexture {
    SmoothDynamicTexture(Supplier<String> label, NativeImage image) {
        super(label, image);
        // Reuse Minecraft's sampler cache; no sampler is allocated per image.
        this.sampler = RenderSystem.getSamplerCache().getSampler(
                AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                FilterMode.LINEAR, FilterMode.LINEAR, false);
    }
}
