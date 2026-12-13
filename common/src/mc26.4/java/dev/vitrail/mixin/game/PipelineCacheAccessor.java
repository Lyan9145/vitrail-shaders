package dev.vitrail.mixin.game;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** The map behind one of the game's pipeline caches on Minecraft 26.4. */
@Mixin(PipelineCache.class)
public interface PipelineCacheAccessor {

	@Accessor("cache")
	Map<PipelineCache.Key, CompiledRenderPipeline> vitrail$cache();
}
