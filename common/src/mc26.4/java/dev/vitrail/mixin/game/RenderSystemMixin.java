package dev.vitrail.mixin.game;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import dev.vitrail.render.GraphicsApi;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Purges Vitrail's compiled pipelines on resource reload and answers the game's pipeline lookup
 * out of Vitrail's cache first on Minecraft 26.4.
 */
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {

	@Inject(method = "setCurrentPipelineCache", at = @At("HEAD"), require = 1)
	private static void vitrail$purge(PipelineCache cache,
			CallbackInfoReturnable<@Nullable PipelineCache> callback) {
		GraphicsApi.purge();
	}

	@Inject(method = "getCompiledPipelineNullable", at = @At("HEAD"), cancellable = true,
			require = 1)
	private static void vitrail$ours(RenderPipeline pipeline, RenderPassLayout.Subpass subpass,
			CallbackInfoReturnable<@Nullable CompiledRenderPipeline> callback) {
		CompiledRenderPipeline ours = GraphicsApi.held(pipeline, subpass);
		if (ours != null) {
			callback.setReturnValue(ours);
		}
	}

	@Inject(method = "getCompiledPipelineNullable", at = @At("RETURN"), require = 1)
	private static void vitrail$note(RenderPipeline pipeline, RenderPassLayout.Subpass subpass,
			CallbackInfoReturnable<@Nullable CompiledRenderPipeline> callback) {
		GraphicsApi.noteGameCompiled(pipeline, callback.getReturnValue());
	}
}
