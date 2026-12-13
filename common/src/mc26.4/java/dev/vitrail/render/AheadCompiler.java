package dev.vitrail.render;

import com.mojang.blaze3d.pipeline.PipelineBuilder;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import dev.vitrail.mixin.game.RenderSystemAccessor;

/**
 * Compiles pack pipelines off the render thread on Minecraft 26.4 through the game's
 * {@link PipelineBuilder}.
 */
public final class AheadCompiler implements AutoCloseable {

	private final PipelineBuilder builder;

	private AheadCompiler(PipelineBuilder builder) {
		this.builder = builder;
	}

	/** Whether this device can compile off the render thread. */
	public static boolean available(GpuDevice device) {
		return RenderSystemAccessor.vitrail$pipelineBuilder() != null;
	}

	/** A compiler for one worker task. */
	public static AheadCompiler open(GpuDevice device) {
		PipelineBuilder builder = RenderSystemAccessor.vitrail$pipelineBuilder();
		if (builder == null) {
			throw new IllegalStateException("RenderSystem.PIPELINE_BUILDER is not initialised");
		}

		return new AheadCompiler(builder);
	}

	/** Builds one pipeline on the calling thread against its default subpass. */
	public Ahead build(RenderPipeline pipeline, ShaderSource source) throws Refused {
		RenderPassLayout.Subpass subpass = GraphicsApi.defaultSubpass(pipeline);
		CompiledRenderPipeline compiled;
		try {
			compiled = this.builder.compilePipeline(pipeline, subpass, source).finishCompile();
		} catch (RuntimeException e) {
			throw new Refused(String.valueOf(e.getMessage()));
		}

		if (compiled == null) {
			throw new Refused("the device refused it, as the line above says");
		}

		return new Ahead(subpass, source, compiled);
	}

	@Override
	public void close() {
	}

	/** A pipeline the worker built, waiting for the render thread to file it. */
	public static final class Ahead {

		private final RenderPassLayout.Subpass subpass;
		private final ShaderSource source;
		private final CompiledRenderPipeline built;

		private Ahead(RenderPassLayout.Subpass subpass, ShaderSource source,
				CompiledRenderPipeline built) {
			this.subpass = subpass;
			this.source = source;
			this.built = built;
		}

		public boolean adopt(GpuDevice device, RenderPipeline pipeline) {
			return GraphicsApi.adopt(pipeline, this.subpass, this.source, this.built);
		}

		public void destroy() {
			this.built.close();
		}
	}

	/** The pack's GLSL was refused on the worker's road. */
	public static final class Refused extends Exception {

		Refused(String message) {
			super(message);
		}
	}
}
