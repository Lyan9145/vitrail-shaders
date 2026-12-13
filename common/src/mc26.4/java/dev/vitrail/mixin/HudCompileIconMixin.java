package dev.vitrail.mixin;

import dev.vitrail.screen.CompileCard;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hands the HUD's extraction to {@link CompileCard#extract}, which pulses the mod's mark
 * in a corner while the pack-load workers still compile the leftover families.
 * <p>
 * In 26.4 {@link Hud#extractRenderState(GuiGraphicsExtractor)} no longer takes a delta tracker.
 */
@Mixin(Hud.class)
public abstract class HudCompileIconMixin {

	@Inject(method = "extractRenderState", at = @At("TAIL"), require = 1)
	private void vitrail$compileIcon(GuiGraphicsExtractor graphics, CallbackInfo callback) {
		CompileCard.extract(graphics);
	}
}
