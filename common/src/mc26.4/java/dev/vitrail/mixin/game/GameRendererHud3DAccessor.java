package dev.vitrail.mixin.game;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes {@code GameRenderer.hud3DTarget} on Minecraft 26.4 so {@code RenderScale} can keep the
 * 3D HUD depth target matched to the scaled world target during {@code renderLevel()}.
 */
@Mixin(GameRenderer.class)
public interface GameRendererHud3DAccessor {

	@Accessor("hud3DTarget")
	RenderTarget vitrail$hud3DTarget();
}
