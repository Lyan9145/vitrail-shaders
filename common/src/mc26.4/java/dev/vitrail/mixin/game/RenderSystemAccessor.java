package dev.vitrail.mixin.game;

import com.mojang.blaze3d.pipeline.PipelineBuilder;
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The two pipeline caches and the pipeline builder on Minecraft 26.4. */
@Mixin(RenderSystem.class)
public interface RenderSystemAccessor {

	@Accessor("currentPipelineCache")
	static @Nullable PipelineCache vitrail$current() {
		throw new AssertionError();
	}

	@Accessor("fallbackPipelineCache")
	static @Nullable PipelineCache vitrail$fallback() {
		throw new AssertionError();
	}

	@Accessor("PIPELINE_BUILDER")
	static @Nullable PipelineBuilder vitrail$pipelineBuilder() {
		throw new AssertionError();
	}
}
