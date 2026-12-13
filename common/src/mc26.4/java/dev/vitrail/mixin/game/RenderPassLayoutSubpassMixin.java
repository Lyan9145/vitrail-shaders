package dev.vitrail.mixin.game;

import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Raises the subpass colour attachment cap on Minecraft 26.4 from four to match
 * {@link ColorTargetState#MAX_COLOR_TARGETS}, so shader packs writing up to eight drawbuffers
 * ({@code colortex0..7}) can build their render pass layouts.
 */
@Mixin(RenderPassLayout.Builder.Subpass.class)
public abstract class RenderPassLayoutSubpassMixin {

	@ModifyConstant(method = "withColorAttachment("
			+ "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Builder$Attachment;I)"
			+ "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Builder$Subpass;",
			constant = @Constant(intValue = 4), require = 1)
	private int vitrail$allowEightColorTargets(int max) {
		return ColorTargetState.MAX_COLOR_TARGETS - 1;
	}
}
