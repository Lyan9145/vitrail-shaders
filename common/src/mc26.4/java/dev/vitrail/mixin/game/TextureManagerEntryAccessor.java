package dev.vitrail.mixin.game;

import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureProvider;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Opens the package-private {@code TextureManager.Entry} on Minecraft 26.4 so Vitrail can resolve
 * a bound {@code GpuTextureView} or {@code GpuTexture} back to its resource identifier and
 * provider.
 */
@Mixin(targets = "net.minecraft.client.renderer.texture.TextureManager$Entry")
public interface TextureManagerEntryAccessor {

	@Accessor("identifier")
	Identifier vitrail$identifier();

	@Accessor("provider")
	TextureProvider<?, ?> vitrail$provider();

	@Accessor("current")
	@Nullable TextureHandle vitrail$current();
}
