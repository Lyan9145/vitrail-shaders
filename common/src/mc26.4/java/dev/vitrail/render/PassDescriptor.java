package dev.vitrail.render;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

/**
 * Builds the descriptor a render pass is opened from on Minecraft 26.4, constructing the matching
 * {@link RenderPassLayout} from the attached colour and depth views.
 */
public final class PassDescriptor {

	private final Supplier<String> label;
	private final List<@Nullable ColorSlot> colors = new ArrayList<>();
	private @Nullable DepthSlot depth;
	private RenderPass.@Nullable RenderArea area;

	private record ColorSlot(GpuTextureView view, Optional<Vector4fc> clear) {
	}

	private record DepthSlot(GpuTextureView view, OptionalDouble clear) {
	}

	private PassDescriptor(Supplier<String> label) {
		this.label = label;
	}

	/** Starts a descriptor for a pass labelled as {@code label} says. */
	public static PassDescriptor create(Supplier<String> label) {
		return new PassDescriptor(label);
	}

	/** Attaches a colour image, loaded as it stands. */
	public PassDescriptor withColorAttachment(GpuTextureView view) {
		this.colors.add(new ColorSlot(view, Optional.empty()));
		return this;
	}

	/** Attaches a colour image, emptied to {@code clear} where one is given. */
	public PassDescriptor withColorAttachment(GpuTextureView view, Optional<Vector4fc> clear) {
		this.colors.add(new ColorSlot(view, clear));
		return this;
	}

	/** Holds a colour slot no image stands behind, so the next one keeps its index. */
	public PassDescriptor withUnusedColorAttachment() {
		this.colors.add(null);
		return this;
	}

	/** Attaches a depth image, loaded as it stands. */
	public PassDescriptor withDepthAttachment(GpuTextureView view) {
		this.depth = new DepthSlot(view, OptionalDouble.empty());
		return this;
	}

	/** Attaches a depth image, emptied to {@code clear} where one is given. */
	public PassDescriptor withDepthAttachment(GpuTextureView view, OptionalDouble clear) {
		this.depth = new DepthSlot(view, clear);
		return this;
	}

	/** Restricts the pass to one area of its attachments. */
	public PassDescriptor withRenderArea(RenderPass.RenderArea area) {
		this.area = area;
		return this;
	}

	/** The descriptor as the game's encoder takes it. */
	public RenderPassDescriptor build() {
		List<@Nullable GpuFormat> colorFormats = new ArrayList<>(this.colors.size());
		for (ColorSlot slot : this.colors) {
			colorFormats.add(slot == null ? null : slot.view().texture().getFormat());
		}

		GpuFormat depthFormat = this.depth == null ? null : this.depth.view().texture().getFormat();
		RenderPassLayout layout = GraphicsApi.layoutFor(colorFormats, depthFormat);
		RenderPassDescriptor.Builder builder = RenderPassDescriptor.builder(this.label, layout);

		for (ColorSlot slot : this.colors) {
			if (slot != null) {
				if (slot.clear().isPresent()) {
					builder.withAttachment(slot.view(), slot.clear().get());
				} else {
					builder.withAttachment(slot.view());
				}
			}
		}

		if (this.depth != null) {
			if (this.depth.clear().isPresent()) {
				builder.withAttachment(this.depth.view(), (float) this.depth.clear().getAsDouble());
			} else {
				builder.withAttachment(this.depth.view());
			}
		}

		return this.area != null ? builder.build(this.area) : builder.build();
	}
}
