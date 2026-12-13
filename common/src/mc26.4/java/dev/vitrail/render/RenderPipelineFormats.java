package dev.vitrail.render;

import com.mojang.renderpearl.api.GpuFormat;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Carries the colour attachment formats recorded on a {@code RenderPipeline.Builder} over onto the
 * built {@code RenderPipeline}, so Minecraft 26.4's ahead-of-time compiler can construct the
 * matching {@code RenderPassLayout.Subpass} for pipelines built by Vitrail.
 */
public interface RenderPipelineFormats {

	/** Records the format for a colour target slot on a builder. */
	default void vitrail$recordColorFormat(int slot, @Nullable GpuFormat format) {
	}

	/** The recorded colour formats per slot on a built pipeline, or null for vanilla pipelines. */
	default @Nullable List<@Nullable GpuFormat> vitrail$colorFormats() {
		return null;
	}

	/** Sets the recorded colour formats on a newly built pipeline. */
	default void vitrail$colorFormats(@Nullable List<@Nullable GpuFormat> formats) {
	}
}
