package dev.vitrail.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import dev.vitrail.render.RenderPipelineFormats;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Records the colour attachment formats passed through {@code GraphicsApi.withColorTarget} on a
 * {@code RenderPipeline.Builder} and copies them onto the built {@code RenderPipeline}.
 * <p>
 * On 26.4, the independent-blend check moved from this builder to {@code PipelineValidator}, where
 * {@code PipelineBuilderMixin} lifts it instead.
 */
@Mixin(RenderPipeline.Builder.class)
public abstract class RenderPipelineBuilderMixin implements RenderPipelineFormats {

	@Shadow
	private int activeColorTargetStateCount;

	@Unique
	private @Nullable GpuFormat @Nullable [] vitrail$formats;

	@Override
	public void vitrail$recordColorFormat(int slot, @Nullable GpuFormat format) {
		if (slot < 0 || slot >= ColorTargetState.MAX_COLOR_TARGETS) {
			return;
		}

		if (this.vitrail$formats == null) {
			this.vitrail$formats = new GpuFormat[ColorTargetState.MAX_COLOR_TARGETS];
		}

		this.vitrail$formats[slot] = format;
	}

	@Inject(method = "build()Lcom/mojang/blaze3d/pipeline/RenderPipeline;", at = @At("RETURN"),
			require = 1)
	private void vitrail$attachFormats(CallbackInfoReturnable<RenderPipeline> callback) {
		if (this.vitrail$formats == null || this.activeColorTargetStateCount <= 0) {
			return;
		}

		RenderPipeline built = callback.getReturnValue();
		if (built != null) {
			List<@Nullable GpuFormat> list = Collections.unmodifiableList(
					Arrays.asList(Arrays.copyOf(this.vitrail$formats, this.activeColorTargetStateCount)));
			((RenderPipelineFormats) (Object) built).vitrail$colorFormats(list);
		}
	}
}
