package dev.vitrail.mixin;

import dev.vitrail.render.SkyDraw;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Keeps the sky out of a frame drawn from inside a fluid when the game's own sky renderer is
 * drawing it (replacing Sodium's disabled sky mixin).
 * <p>
 * In 26.4 both {@code addSkyPass} and {@code addMainPass} consult
 * {@link LevelRenderer#shouldRenderSky()}, so gating that predicate handles both paths.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererSkyMixin {

	@Shadow
	@Final
	private LevelRenderState levelRenderState;

	@ModifyReturnValue(method = "shouldRenderSky", at = @At("RETURN"), require = 1)
	private boolean vitrail$sky(boolean original) {
		if (!original) {
			return false;
		}
		if (this.levelRenderState.cameraRenderState.fogType != FogType.NONE && !SkyDraw.serves()) {
			return false;
		}
		return true;
	}
}
