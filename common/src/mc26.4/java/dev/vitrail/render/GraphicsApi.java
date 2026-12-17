package dev.vitrail.render;

import com.mojang.blaze3d.pipeline.PipelineBuilder;
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import dev.vitrail.Vitrail;
import dev.vitrail.mixin.access.GpuDeviceAccessor;
import dev.vitrail.mixin.access.RenderPipelineAccessor;
import dev.vitrail.mixin.access.TextureManagerAccessor;
import dev.vitrail.mixin.game.PipelineCacheAccessor;
import dev.vitrail.mixin.game.RenderSystemAccessor;
import dev.vitrail.mixin.game.TextureManagerEntryAccessor;
import it.unimi.dsi.fastutil.bytes.ByteList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.GuiRenderPipelineVariant;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureProvider2d;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * The calls into the game's graphics API that differ between Minecraft 26.2, 26.3, and 26.4.
 * <p>
 * <strong>This is the 26.4 half.</strong> Renderpearl 26.4 moved attachment formats out of
 * {@link ColorTargetState} into {@link RenderPassLayout} / {@link RenderPassLayout.Subpass}, moved
 * pipeline compilation onto {@link PipelineBuilder}, switched windowing from GLFW to SDL3, and
 * replaced {@code AbstractTexture} with {@link TextureHandle}.
 */
public final class GraphicsApi {

	private static final boolean KEEP_ACROSS_RELOAD = Boolean.parseBoolean(
			System.getProperty("vitrail.keepPackAcrossReload", "true"));

	/** Compiled Vitrail pipelines keyed by (RenderPipeline, RenderPassLayout.Subpass). */
	private static final Map<PipelineKey, Held> COMPILED = new ConcurrentHashMap<>();

	/** The ShaderSource each Vitrail RenderPipeline was compiled with, for lazy subpass variants. */
	private static final Map<RenderPipeline, ShaderSource> PIPELINE_SOURCES = new ConcurrentHashMap<>();

	/** Backend pipeline -> RenderPipeline description for descriptor push lookups. */
	private static final Map<Object, RenderPipeline> DESCRIBED = new ConcurrentHashMap<>();

	/** CompiledRenderPipeline -> RenderPipeline description for pass hooks. */
	private static final Map<Same, RenderPipeline> SOURCES = new ConcurrentHashMap<>();

	/** Cached single-subpass RenderPassLayouts keyed by color slot formats + optional depth format. */
	private static final Map<LayoutKey, RenderPassLayout> LAYOUTS = new ConcurrentHashMap<>();

	/** Fast cache for single-colour layouts (depthOrdinal 0 = no depth, else depth.ordinal() + 1). */
	private static final RenderPassLayout[][] SINGLE_COLOR_LAYOUTS =
			new RenderPassLayout[GpuFormat.values().length][GpuFormat.values().length + 1];

	/** Dropped vanilla entity pipeline subpasses awaiting immediate recompile in EntityMesh.settle. */
	private static final Map<RenderPipeline, List<RenderPassLayout.Subpass>> DROPPED_SUBPASSES =
			new ConcurrentHashMap<>();

	private static final int SODIUM_PUSH_CONSTANTS = 20;

	private GraphicsApi() {
	}

	private record PipelineKey(RenderPipeline pipeline, RenderPassLayout.Subpass subpass) {
	}

	private record Held(@Nullable CompiledRenderPipeline compiled) {
	}

	private record LayoutKey(List<@Nullable GpuFormat> colors, @Nullable GpuFormat depth) {
	}

	private record Same(Object held) {

		@Override
		public boolean equals(Object other) {
			return other instanceof Same same && same.held == this.held;
		}

		@Override
		public int hashCode() {
			return System.identityHashCode(this.held);
		}
	}

	/** Binds one sampled image by the name a shader declares it under. */
	public static void bindTexture(RenderPass pass, String name, GpuTextureView view,
			GpuSampler sampler) {
		pass.setUniform(name, view, sampler);
	}

	/** Adds a colour target state at slot 0 and records its format for 26.4 subpass derivation. */
	public static RenderPipeline.Builder withColorTarget(RenderPipeline.Builder builder,
			Optional<BlendFunction> blend, GpuFormat format, int writeMask) {
		builder.withColorTargetState(new ColorTargetState(blend, writeMask));
		((RenderPipelineFormats) (Object) builder).vitrail$recordColorFormat(0, format);
		return builder;
	}

	/** Adds a colour target state at {@code slot} and records its format for 26.4 subpass derivation. */
	public static RenderPipeline.Builder withColorTarget(RenderPipeline.Builder builder, int slot,
			Optional<BlendFunction> blend, GpuFormat format, int writeMask) {
		builder.withColorTargetState(slot, new ColorTargetState(blend, writeMask));
		((RenderPipelineFormats) (Object) builder).vitrail$recordColorFormat(slot, format);
		return builder;
	}

	/** Marks {@code slot} unused on a pipeline builder and records null format for that slot. */
	public static RenderPipeline.Builder withUnusedColorTarget(RenderPipeline.Builder builder,
			int slot) {
		builder.withUnusedColorTargetState(slot);
		((RenderPipelineFormats) (Object) builder).vitrail$recordColorFormat(slot, null);
		return builder;
	}

	/** Copies colour target states and recorded formats from an existing pipeline onto a builder. */
	public static void copyColorTargets(RenderPipeline.Builder builder, RenderPipeline from) {
		List<@Nullable ColorTargetState> states = colorTargets(from);
		List<@Nullable GpuFormat> formats =
				((RenderPipelineFormats) (Object) from).vitrail$colorFormats();
		for (int slot = 0; slot < states.size(); slot++) {
			ColorTargetState state = states.get(slot);
			GpuFormat format = formats != null && slot < formats.size() ? formats.get(slot) : null;
			if (state == null) {
				withUnusedColorTarget(builder, slot);
			} else {
				builder.withColorTargetState(slot, state);
				if (format != null) {
					((RenderPipelineFormats) (Object) builder).vitrail$recordColorFormat(slot, format);
				}
			}
		}
	}

	/** Returns a cached single-subpass RenderPassLayout for the given colour slots and optional depth. */
	public static RenderPassLayout layoutFor(List<@Nullable GpuFormat> colorFormats,
			@Nullable GpuFormat depthFormat) {
		if (colorFormats.size() == 1) {
			GpuFormat single = colorFormats.get(0);
			if (single != null) {
				return singleColorLayout(single, depthFormat);
			}
		}

		LayoutKey probe = new LayoutKey(colorFormats, depthFormat);
		RenderPassLayout cached = LAYOUTS.get(probe);
		if (cached != null) {
			return cached;
		}

		LayoutKey key = new LayoutKey(new ArrayList<>(colorFormats), depthFormat);
		return LAYOUTS.computeIfAbsent(key, k -> {
			RenderPassLayout.Builder builder = RenderPassLayout.builder("Vitrail");
			RenderPassLayout.Builder.Subpass subpass = builder.withSubpass("Main");
			for (int i = 0; i < k.colors().size(); i++) {
				GpuFormat fmt = k.colors().get(i);
				if (fmt == null) {
					subpass.withColorAttachment(null, i);
				} else {
					subpass.withColorAttachment(builder.withAttachment(fmt), i);
				}
			}

			if (k.depth() != null) {
				subpass.withDepthAttachment(builder.withAttachment(k.depth()));
			}

			return builder.build();
		});
	}

	private static RenderPassLayout singleColorLayout(GpuFormat colorFormat,
			@Nullable GpuFormat depthFormat) {
		int c = colorFormat.ordinal();
		int d = depthFormat == null ? 0 : depthFormat.ordinal() + 1;
		RenderPassLayout layout = SINGLE_COLOR_LAYOUTS[c][d];
		if (layout != null) {
			return layout;
		}

		LayoutKey key = new LayoutKey(List.of(colorFormat), depthFormat);
		layout = LAYOUTS.computeIfAbsent(key, k -> {
			RenderPassLayout.Builder builder = RenderPassLayout.builder("Vitrail");
			RenderPassLayout.Builder.Subpass subpass = builder.withSubpass("Main");
			subpass.withColorAttachment(builder.withAttachment(colorFormat), 0);
			if (depthFormat != null) {
				subpass.withDepthAttachment(builder.withAttachment(depthFormat));
			}

			return builder.build();
		});
		SINGLE_COLOR_LAYOUTS[c][d] = layout;
		return layout;
	}

	/** Derives the default subpass a Vitrail pipeline compiles against ahead of time. */
	public static RenderPassLayout.Subpass defaultSubpass(RenderPipeline pipeline) {
		List<@Nullable GpuFormat> recorded =
				((RenderPipelineFormats) (Object) pipeline).vitrail$colorFormats();
		List<@Nullable GpuFormat> colors;
		if (recorded != null) {
			colors = recorded;
		} else {
			List<@Nullable ColorTargetState> states = pipeline.getColorTargetStates();
			colors = new ArrayList<>(states.size());
			for (ColorTargetState state : states) {
				colors.add(state == null ? null : GpuFormat.RGBA8_UNORM);
			}
		}

		GpuFormat depth = pipeline.wantsDepthTexture() ? GpuFormat.D32_FLOAT : null;
		if (colors.stream().allMatch(f -> f == null) && depth == null) {
			return RenderPassLayouts.COLOR_ONLY.subpass(0);
		}

		return layoutFor(colors, depth).subpass(0);
	}

	/** Opens a single-colour render pass without depth, deriving the matching RenderPassLayout. */
	public static RenderPass createRenderPass(CommandEncoder encoder, Supplier<String> label,
			GpuTextureView color, Optional<Vector4fc> clearColor) {
		return createRenderPass(encoder, label, color, clearColor, null, OptionalDouble.empty());
	}

	/** Opens a render pass with one colour and optional depth attachment, deriving its layout. */
	public static RenderPass createRenderPass(CommandEncoder encoder, Supplier<String> label,
			GpuTextureView color, Optional<Vector4fc> clearColor, @Nullable GpuTextureView depth,
			OptionalDouble clearDepth) {
		GpuFormat depthFmt = depth == null ? null : depth.texture().getFormat();
		RenderPassLayout layout = singleColorLayout(color.texture().getFormat(), depthFmt);
		return encoder.createRenderPass(label, layout, color, clearColor, depth, clearDepth);
	}

	/** Sets the pipeline a pass draws with, matching {@code pass.activeSubpass()}. */
	public static void setPipeline(RenderPass pass, RenderPipeline pipeline) {
		RenderPassLayout.Subpass subpass = pass.activeSubpass();
		CompiledRenderPipeline compiled = held(pipeline, subpass);
		if (compiled == null) {
			compiled = RenderSystem.getCompiledPipelineNullable(pipeline, subpass);
		}

		if (compiled == null || compiled.isClosed()) {
			throw new IllegalStateException("There is no compiled pipeline for "
					+ pipeline.getLocation());
		}

		pass.setPipeline(compiled);
	}

	/**
	 * Compiles a pipeline against its default subpass (or recompiles dropped vanilla subpasses when
	 * {@code source == null}).
	 */
	public static @Nullable CompiledRenderPipeline compile(GpuDevice device, RenderPipeline pipeline,
			@Nullable ShaderSource source) {
		if (source == null) {
			List<RenderPassLayout.Subpass> dropped = DROPPED_SUBPASSES.remove(pipeline);
			if (dropped != null && !dropped.isEmpty()) {
				CompiledRenderPipeline last = null;
				for (RenderPassLayout.Subpass subpass : dropped) {
					last = RenderSystem.getCompiledPipelineNullable(pipeline, subpass);
				}

				return last;
			}

			return RenderSystem.getCompiledPipelineNullable(pipeline, defaultSubpass(pipeline));
		}

		PIPELINE_SOURCES.putIfAbsent(pipeline, source);
		return compileForSubpass(pipeline, defaultSubpass(pipeline), source);
	}

	private static @Nullable CompiledRenderPipeline compileForSubpass(RenderPipeline pipeline,
			RenderPassLayout.Subpass subpass, ShaderSource source) {
		PipelineKey key = new PipelineKey(pipeline, subpass);
		Held held = COMPILED.get(key);
		if (held != null) {
			return held.compiled();
		}

		PipelineBuilder builder = RenderSystemAccessor.vitrail$pipelineBuilder();
		if (builder == null) {
			return null;
		}

		CompiledRenderPipeline built = builder.compilePipeline(pipeline, subpass, source)
				.finishCompile();
		Held raced = COMPILED.putIfAbsent(key, new Held(built));
		if (raced != null) {
			if (built != null) {
				built.close();
			}

			return raced.compiled();
		}

		describe(pipeline, built);
		return built;
	}

	/** Whether a compiled pipeline can be drawn with. */
	public static boolean valid(@Nullable CompiledRenderPipeline compiled) {
		return compiled != null && !compiled.isClosed();
	}

	/** Files a pipeline compiled ahead of time on a worker thread. */
	static boolean adopt(RenderPipeline pipeline, RenderPassLayout.Subpass subpass,
			ShaderSource source, CompiledRenderPipeline compiled) {
		PIPELINE_SOURCES.putIfAbsent(pipeline, source);
		if (COMPILED.putIfAbsent(new PipelineKey(pipeline, subpass), new Held(compiled)) != null) {
			return false;
		}

		describe(pipeline, compiled);
		return true;
	}

	/** Looks up or lazily compiles a Vitrail pipeline for the active subpass. */
	public static @Nullable CompiledRenderPipeline held(RenderPipeline pipeline,
			RenderPassLayout.Subpass subpass) {
		PipelineKey key = new PipelineKey(pipeline, subpass);
		Held held = COMPILED.get(key);
		if (held != null) {
			return held.compiled();
		}

		ShaderSource source = PIPELINE_SOURCES.get(pipeline);
		if (source != null) {
			return compileForSubpass(pipeline, subpass, source);
		}

		return null;
	}

	/** The description a backend pipeline of this engine was compiled from, or null. */
	public static @Nullable RenderPipeline describing(@Nullable Object backend) {
		return backend == null ? null : DESCRIBED.get(backend);
	}

	private static void describe(RenderPipeline pipeline, @Nullable CompiledRenderPipeline compiled) {
		if (compiled instanceof FrontendRenderPipeline front) {
			DESCRIBED.put(front.backendRenderPipeline(), pipeline);
		}

		if (compiled != null) {
			SOURCES.put(new Same(compiled), pipeline);
		}
	}

	/** Notes the description the game compiled a pipeline of its own from. */
	public static void noteGameCompiled(RenderPipeline pipeline,
			@Nullable CompiledRenderPipeline compiled) {
		if (compiled != null) {
			SOURCES.putIfAbsent(new Same(compiled), pipeline);
		}
	}

	/** The description a compiled pipeline was compiled from, or null where nothing noted it. */
	public static @Nullable RenderPipeline descriptionOf(@Nullable CompiledRenderPipeline compiled) {
		return compiled == null ? null : SOURCES.get(new Same(compiled));
	}

	/** The compiled pipeline to set for a description against the given subpass. */
	public static @Nullable CompiledRenderPipeline compiledFor(RenderPipeline pipeline,
			RenderPassLayout.Subpass subpass) {
		CompiledRenderPipeline ours = held(pipeline, subpass);
		return ours != null ? ours : RenderSystem.getCompiledPipelineNullable(pipeline, subpass);
	}

	private static void undescribe(@Nullable CompiledRenderPipeline compiled) {
		if (compiled instanceof FrontendRenderPipeline front) {
			DESCRIBED.remove(front.backendRenderPipeline());
		}

		if (compiled != null) {
			SOURCES.remove(new Same(compiled));
		}
	}

	/** Forgets and closes every compiled subpass variant for one pipeline description. */
	public static void forget(RenderPipeline pipeline) {
		PIPELINE_SOURCES.remove(pipeline);
		Iterator<Map.Entry<PipelineKey, Held>> it = COMPILED.entrySet().iterator();
		while (it.hasNext()) {
			Map.Entry<PipelineKey, Held> entry = it.next();
			if (entry.getKey().pipeline().equals(pipeline)) {
				CompiledRenderPipeline compiled = entry.getValue().compiled();
				it.remove();
				if (compiled != null) {
					undescribe(compiled);
					compiled.close();
				}
			}
		}
	}

	/** Purges compiled pipelines at a resource reload, carrying the live pack across if enabled. */
	public static void purge() {
		int load = PackChain.liveLoad();
		String live = load == 0 ? null : "pipeline/pack/" + load + "/";
		int ofThePack = 0;
		int carried = 0;

		Iterator<Map.Entry<PipelineKey, Held>> held = COMPILED.entrySet().iterator();
		while (held.hasNext()) {
			Map.Entry<PipelineKey, Held> entry = held.next();
			RenderPipeline pipeline = entry.getKey().pipeline();
			boolean pack = ofAPack(pipeline);
			if (pack) {
				ofThePack++;
				if (KEEP_ACROSS_RELOAD && live != null
						&& pipeline.getLocation().getPath().startsWith(live)) {
					carried++;
					continue;
				}
			}

			CompiledRenderPipeline compiled = entry.getValue().compiled();
			held.remove();
			if (compiled != null) {
				undescribe(compiled);
				compiled.close();
			}
		}

		PIPELINE_SOURCES.keySet().removeIf(pipeline -> !(KEEP_ACROSS_RELOAD && live != null
				&& ofAPack(pipeline) && pipeline.getLocation().getPath().startsWith(live)));

		SOURCES.keySet().removeIf(key -> COMPILED.values().stream()
				.noneMatch(kept -> kept.compiled() == key.held()));

		Vitrail.logger().info("Pipeline purge: {} pipelines of the pack held, {} carried over it, "
				+ "property=vitrail.keepPackAcrossReload", ofThePack, carried);
	}

	private static boolean ofAPack(RenderPipeline pipeline) {
		Identifier location = pipeline.getLocation();
		String namespace = location.getNamespace();

		return (namespace.equals(Vitrail.MOD_ID) || namespace.startsWith(Vitrail.MOD_ID + "_"))
				&& location.getPath().startsWith("pipeline/pack/");
	}

	public static ShaderSource source(BiFunction<Identifier, ShaderType, @Nullable String> shaders) {
		return new ShaderSource() {
			@Override
			public @Nullable String getShader(Identifier id, ShaderType type) {
				return shaders.apply(id, type);
			}

			@Override
			public ShaderSource.@Nullable CachedIncludeSource getInclude(Identifier id) {
				return null;
			}

			@Override
			public void close() {
			}
		};
	}

	public static @Nullable String shaderText(ShaderSource source, Identifier id, ShaderType type) {
		return source.getShader(id, type);
	}

	public static BindGroupLayout samplers(String... names) {
		BindGroupLayout.Builder builder = BindGroupLayout.builder();
		for (String name : names) {
			builder.withUniform(name, UniformType.COMBINED_IMAGE_SAMPLER);
		}

		return builder.build();
	}

	public static BindGroupLayout blockAndSamplers(String block, String... samplers) {
		BindGroupLayout.Builder builder = BindGroupLayout.builder()
				.withUniform(block, UniformType.UNIFORM_BUFFER);
		for (String name : samplers) {
			withSampler(builder, name);
		}

		return builder.build();
	}

	public static BindGroupLayout.Builder withSampler(BindGroupLayout.Builder builder, String name) {
		return builder.withUniform(name, UniformType.COMBINED_IMAGE_SAMPLER);
	}

	public static Identifier vertexShader(RenderPipeline pipeline) {
		return pipeline.getShaders().get(ShaderType.VERTEX);
	}

	public static Identifier fragmentShader(RenderPipeline pipeline) {
		return pipeline.getShaders().get(ShaderType.FRAGMENT);
	}

	public static @Nullable ColorTargetState colorTarget(RenderPipeline pipeline) {
		List<@Nullable ColorTargetState> states = pipeline.getColorTargetStates();
		return states.isEmpty() ? null : states.getFirst();
	}

	public static List<@Nullable ColorTargetState> colorTargets(RenderPipeline pipeline) {
		return pipeline.getColorTargetStates();
	}

	public static TextureTarget textureTarget(@Nullable String label, int width, int height,
			boolean depth, GpuFormat colour) {
		return new TextureTarget(label, width, height, colour, depth ? GpuFormat.D32_FLOAT : null);
	}

	public static boolean hasDepth(RenderTarget target) {
		return target.hasDepth();
	}

	public static RenderPass.@Nullable RenderArea renderArea(RenderPassDescriptor descriptor) {
		return descriptor.renderArea();
	}

	/** Returns the colour textures per colour slot of a 26.4 RenderPassDescriptor (null for unused). */
	public static @Nullable GpuTexture[] colorTextures(RenderPassDescriptor descriptor) {
		RenderPassLayout.Subpass subpass = descriptor.layout().subpasses().getFirst();
		ByteList slots = subpass.colorAttachments();
		@Nullable GpuTexture[] result = new GpuTexture[slots.size()];
		for (int i = 0; i < slots.size(); i++) {
			int idx = slots.getByte(i);
			if (idx >= 0 && idx < descriptor.attachments().size()) {
				GpuTextureView view = descriptor.attachments().get(idx).textureView();
				result[i] = view == null ? null : view.texture();
			}
		}

		return result;
	}

	/** Returns the depth texture of a 26.4 RenderPassDescriptor, or null if none. */
	public static @Nullable GpuTexture depthTexture(RenderPassDescriptor descriptor) {
		int idx = descriptor.layout().subpasses().getFirst().depthStencilAttachment();
		if (idx < 0 || idx >= descriptor.attachments().size()) {
			return null;
		}

		GpuTextureView view = descriptor.attachments().get(idx).textureView();
		return view == null ? null : view.texture();
	}

	/** Whether any attachment of a 26.4 RenderPassDescriptor specifies a clear value. */
	public static boolean clears(RenderPassDescriptor descriptor) {
		for (RenderPassDescriptor.Attachment attachment : descriptor.attachments()) {
			if (attachment.clearValue() != null) {
				return true;
			}
		}

		return false;
	}

	/** Returns a copy of {@code descriptor} with its depth attachment replaced by {@code view}. */
	public static RenderPassDescriptor withDepthAttachment(RenderPassDescriptor descriptor,
			GpuTextureView view, OptionalDouble clear) {
		RenderPassLayout.Subpass subpass = descriptor.layout().subpasses().getFirst();
		ByteList colorIndices = subpass.colorAttachments();
		List<@Nullable GpuFormat> colorFormats = new ArrayList<>(colorIndices.size());
		List<RenderPassDescriptor.Attachment> newAttachments = new ArrayList<>();
		for (int i = 0; i < colorIndices.size(); i++) {
			int idx = colorIndices.getByte(i);
			if (idx < 0) {
				colorFormats.add(null);
			} else {
				RenderPassDescriptor.Attachment att = descriptor.attachments().get(idx);
				colorFormats.add(att.textureView().texture().getFormat());
				newAttachments.add(att);
			}
		}

		RenderPassLayout newLayout = layoutFor(colorFormats, view.texture().getFormat());
		RenderPassDescriptor.Builder builder = RenderPassDescriptor.builder(descriptor.label(),
				newLayout);
		for (RenderPassDescriptor.Attachment att : newAttachments) {
			builder.withAttachment(att);
		}

		if (clear.isPresent()) {
			builder.withAttachment(view, (float) clear.getAsDouble());
		} else {
			builder.withAttachment(view);
		}

		return builder.build(descriptor.renderArea());
	}

	public static @Nullable List<RenderPipeline> dropEntityPipelines(GpuDevice device) {
		List<RenderPipeline> dropped = new ArrayList<>();
		for (PipelineCache cache : new PipelineCache[] {RenderSystemAccessor.vitrail$current(),
				RenderSystemAccessor.vitrail$fallback()}) {
			if (cache == null) {
				continue;
			}

			Iterator<Map.Entry<PipelineCache.Key, CompiledRenderPipeline>> held =
					((PipelineCacheAccessor) cache).vitrail$cache().entrySet().iterator();
			while (held.hasNext()) {
				Map.Entry<PipelineCache.Key, CompiledRenderPipeline> entry = held.next();
				PipelineCache.Key key = entry.getKey();
				RenderPipeline pipeline = key.pipeline();
				if (!declaresGameEntity(pipeline)) {
					continue;
				}

				CompiledRenderPipeline compiled = entry.getValue();
				held.remove();
				compiled.close();
				DROPPED_SUBPASSES.computeIfAbsent(pipeline, k -> new ArrayList<>())
						.add(key.subpass());
				if (!dropped.contains(pipeline)) {
					dropped.add(pipeline);
				}
			}
		}

		return dropped;
	}

	private static boolean declaresGameEntity(RenderPipeline pipeline) {
		if (EntityMesh.movingBlock(pipeline)) {
			return true;
		}

		for (VertexFormat format : ((RenderPipelineAccessor) pipeline).vitrail$declaredFormats()) {
			@SuppressWarnings("ReferenceEquality")
			boolean entity = format == DefaultVertexFormat.ENTITY;
			if (entity) {
				return true;
			}
		}

		return false;
	}

	public static void suspendLevelPass() {
		LevelPass.suspendCurrent();
	}

	public static void withSodiumPushConstants(RenderPipeline.Builder builder) {
		builder.withPushConstantSize(SODIUM_PUSH_CONSTANTS);
	}

	public static void copyPushConstants(RenderPipeline.Builder builder, RenderPipeline from) {
		builder.withPushConstantSize(from.pushConstantSize());
	}

	/** Uploads a whole NativeImage to a GpuTexture on Minecraft 26.4. */
	public static void writeToTexture(CommandEncoder encoder, GpuTexture texture, NativeImage image) {
		image.writeToGpuTexture(encoder, texture);
	}

	/** Uploads a NativeImage into a mip level and offset of a GpuTexture on Minecraft 26.4. */
	public static void writeToTexture(CommandEncoder encoder, GpuTexture texture, NativeImage image,
			int mipLevel, int depthOrLayer, int destX, int destY) {
		image.writeToGpuTexture(encoder, texture, mipLevel, depthOrLayer, destX, destY);
	}

	/** Maximum simultaneous colour attachments the Vulkan device supports. */
	public static int maxColorAttachments(GpuDevice device) {
		if (((GpuDeviceAccessor) device).vitrail$backend() instanceof VulkanDevice vulkan) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
				VK10.vkGetPhysicalDeviceProperties(vulkan.vkDevice().getPhysicalDevice(), props);
				return Math.max(1, props.limits().maxColorAttachments());
			}
		}

		return ColorTargetState.MAX_COLOR_TARGETS;
	}

	/** Refresh rate of the display the game window is on, queried through SDL3 on 26.4. */
	public static int displayRefreshRate() {
		try {
			long window = Minecraft.getInstance().getWindow().handle();
			int display = SDLVideo.SDL_GetDisplayForWindow(window);
			if (display == 0) {
				display = SDLVideo.SDL_GetPrimaryDisplay();
			}

			SDL_DisplayMode mode = display == 0 ? null : SDLVideo.SDL_GetCurrentDisplayMode(display);
			if (mode != null && mode.refresh_rate() > 0.0F) {
				return Math.round(mode.refresh_rate());
			}
		} catch (RuntimeException e) {
			// Fall back below.
		}

		return 60;
	}

	/** Returns the GpuTexture of a stitched atlas on 26.4, or null if not yet created. */
	public static @Nullable GpuTexture atlasTexture(TextureAtlas atlas) {
		TextureResources resources = atlas.getTexture();
		return resources == null ? null : resources.texture();
	}

	/** Returns the GpuTexture of a stitched atlas on 26.4, or null if not yet created. */
	public static @Nullable GpuTexture atlasTexture(Identifier atlasId) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft == null) {
			return null;
		}

		TextureAtlas atlas = minecraft.getAtlasManager().getAtlasOrThrow(atlasId);
		TextureHandle handle = minecraft.getTextureManager().getTexture(atlas.location());
		return handle instanceof TextureResources resources ? resources.texture() : null;
	}

	/** Looks up the identifier of a loaded texture view in TextureManager on 26.4, or null. */
	public static @Nullable Identifier textureIdOf(GpuTextureView view) {
		Minecraft minecraft = Minecraft.getInstance();
		TextureManager manager = minecraft == null ? null : minecraft.getTextureManager();
		if (manager == null) {
			return null;
		}

		Map<Identifier, Object> loaded = ((TextureManagerAccessor) manager).vitrail$byPath();
		for (Map.Entry<Identifier, Object> entry : loaded.entrySet()) {
			TextureHandle handle = ((TextureManagerEntryAccessor) entry.getValue()).vitrail$current();
			if (handle != null && view.equals(handle.textureView())) {
				return entry.getKey();
			}
		}

		return null;
	}

	/** Looks up a held TextureManager view by identifier without triggering a load, falling back to missing. */
	public static @Nullable GpuTextureView heldTextureView(Identifier location) {
		Minecraft minecraft = Minecraft.getInstance();
		TextureManager manager = minecraft == null ? null : minecraft.getTextureManager();
		if (manager == null || location == null) {
			return null;
		}

		Map<Identifier, Object> loaded = ((TextureManagerAccessor) manager).vitrail$byPath();
		Object entry = loaded.get(location);
		if (entry != null) {
			TextureHandle handle = ((TextureManagerEntryAccessor) entry).vitrail$current();
			if (handle != null) {
				return handle.textureView();
			}
		}

		Object missing = loaded.get(MissingTextureAtlasSprite.getLocation());
		if (missing != null) {
			TextureHandle handle = ((TextureManagerEntryAccessor) missing).vitrail$current();
			if (handle != null) {
				return handle.textureView();
			}
		}

		return null;
	}

	/** Returns the resource identifier of a plain 2D resource texture holding {@code wanted}, or null. */
	@SuppressWarnings("ReferenceEquality")
	public static @Nullable Identifier simpleTextureId(GpuTexture wanted) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft == null) {
			return null;
		}

		Map<Identifier, Object> loaded =
				((TextureManagerAccessor) minecraft.getTextureManager()).vitrail$byPath();
		for (Object raw : loaded.values()) {
			TextureManagerEntryAccessor entry = (TextureManagerEntryAccessor) raw;
			if (entry.vitrail$provider() instanceof TextureProvider2d
					&& entry.vitrail$current() instanceof TextureResources resources
					&& resources.texture() == wanted) {
				return entry.vitrail$identifier();
			}
		}

		return null;
	}

	/** The solid GUI fill pipeline on Minecraft 26.4. */
	public static GuiPipeline guiPipeline() {
		return GuiPipeline.DEFAULT;
	}

	/** The textured GUI blit pipeline on Minecraft 26.4. */
	public static GuiPipeline guiTexturedPipeline() {
		return GuiPipeline.TEXTURED;
	}
}
