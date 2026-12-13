package dev.vitrail.mixin.access;

import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/**
 * Opens the game's register of loaded texture entries on Minecraft 26.4, where {@code byPath}
 * holds package-private {@code TextureManager.Entry} instances instead of {@code AbstractTexture}.
 */
@Mixin(TextureManager.class)
public interface TextureManagerAccessor {

	@Accessor("byPath")
	Map<Identifier, Object> vitrail$byPath();
}
