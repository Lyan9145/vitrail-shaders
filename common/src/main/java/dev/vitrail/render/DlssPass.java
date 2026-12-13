package dev.vitrail.render;

import dev.vitrail.mixin.access.CommandEncoderAccessor;
import dev.vitrail.mixin.access.VulkanCommandEncoderAccessor;
import dev.vitrail.render.dlss.DlssFrameGeneration;
import dev.vitrail.render.dlss.DlssSettings;
import dev.vitrail.render.dlss.DlssUpscaling;
import dev.vitrail.uniform.WorldState;
import dev.vitrail.Vitrail;

import com.mojang.blaze3d.GpuDeviceLossException;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vulkan.VulkanCommandEncoder;
import com.mojang.blaze3d.vulkan.VulkanConst;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import com.mojang.blaze3d.vulkan.VulkanGpuTextureView;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;

import org.joml.Matrix4f;
import org.joml.Vector3dc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The frame's DLSS work: the upscale of the world on Streamline viewport one, and the inputs frame
 * generation reads at present on viewport nought.
 * <p>
 * <strong>The upscale stands exactly where FSR stands.</strong> {@link RenderScale} has already put
 * the window-sized target back when this runs, and the scaled world is finished, the pack's whole
 * chain and the hand included. DLSS is handed that picture, the opaque depth {@link PackDepth}
 * took for the pack, and the vectors {@link MotionVectors} drew from it, and writes the window-sized
 * picture into an image of this class's own that is then drawn onto the game's colour target. The
 * image is the engine's own rather than the game's colour target because DLSS writes its output as
 * a storage image, and the game creates no target with that usage.
 * <p>
 * <strong>The depth is forward.</strong> {@link PackDepth} stores {@code 1 - d}, near at nought, so
 * DLSS is told the depth is not inverted, and the matrices it is handed are moved into the same
 * volume: {@code z' = w - z} in clip space, which is that same conversion before the divide.
 * <p>
 * <strong>Everything is recorded into the command buffer the game has open</strong>, outside any
 * render pass, between two full barriers. Streamline is initialised without command list state
 * tracking, so it restores nothing it binds; nothing needs restoring, because every pass the game
 * opens afterwards binds its own pipeline and its own sets.
 * <p>
 * The images are the game's, so all of them are in {@code VK_IMAGE_LAYOUT_GENERAL}, the one layout
 * this backend keeps every image in, and that is the state each is described to Streamline in.
 */
final class DlssPass {

	/** What the game asks for its own targets, in Vulkan's bits: both copies, sampled, a colour attachment. */
	private static final int TARGET_USAGE = 0x1 | 0x2 | 0x4 | 0x10;
	private static final int STORAGE_USAGE = 0x8;

	private static final int BUFFER_DEPTH = 0;
	private static final int BUFFER_MOTION_VECTORS = 1;
	private static final int BUFFER_HUDLESS = 2;
	private static final int BUFFER_SCALING_INPUT = 3;
	private static final int BUFFER_SCALING_OUTPUT = 4;
	private static final int BUFFER_BIAS_CURRENT_COLOR = 29;
	private static final int BUFFER_UI_ALPHA = 69;

	private static final int VALID_UNTIL_PRESENT = 1;
	private static final int VALID_UNTIL_EVALUATE = 2;


	private static final String SAMPLER = "InSampler";
	private static final int VERTICES = 6;

	private static final String LABEL = "Vitrail DLSS";

	private static final Identifier VERTEX_ID =
			Identifier.fromNamespaceAndPath(Vitrail.MOD_ID, "dlss/flip_vertex");

	private static final String VERTEX = """
			#version 460 core

			in vec3 Position;
			in vec2 UV0;

			void main() {
				gl_Position = vec4(Position.xy * 2.0 - 1.0, 0.0, 1.0);
			}
			""";

	/**
	 * One image read upside down, which is the swapchain's orientation, scaled per channel: the
	 * motion vectors have their vertical component turned round with the rows they describe.
	 */
	private static String flip(String type, String swizzle, String scale) {
		return """
				#version 460 core

				uniform sampler2D InSampler;

				layout(location = 0) out %s ofFragData0;

				void main() {
					ivec2 size = textureSize(InSampler, 0);
					ivec2 here = ivec2(gl_FragCoord.xy);
					ofFragData0 = texelFetch(InSampler, ivec2(here.x, size.y - 1 - here.y), 0).%s * %s;
				}
				""".formatted(type, swizzle, scale);
	}

	/** A flip into one format, with the latch a refusal raises. */
	private static final class Flip {

		private final Identifier fragment;
		private final String source;
		private final GpuFormat format;
		private RenderPipeline pipeline;
		private boolean refused;

		private Flip(String name, String source, GpuFormat format) {
			this.fragment = Identifier.fromNamespaceAndPath(Vitrail.MOD_ID, "dlss/" + name);
			this.source = source;
			this.format = format;
		}

		private RenderPipeline get(GpuDevice device) {
			if (this.refused) {
				return null;
			}

			if (this.pipeline == null) {
				RenderPipeline.Builder builder = RenderPipeline.builder()
						.withLocation(Identifier.fromNamespaceAndPath(Vitrail.MOD_ID,
								"pipeline/" + this.fragment.getPath().replace('/', '_')))
						.withVertexShader(VERTEX_ID)
						.withFragmentShader(this.fragment)
						.withBindGroupLayout(BindGroupLayouts.GLOBALS)
						.withBindGroupLayout(GraphicsApi.samplers(SAMPLER))
						.withVertexBinding(0, DefaultVertexFormat.POSITION_TEX)
						.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
						.withCull(false);
				GraphicsApi.withColorTarget(builder, Optional.empty(), this.format,
						ColorTargetState.WRITE_ALL);
				this.pipeline = builder.build();
			}

			try {
				if (GraphicsApi.valid(GraphicsApi.compile(device, this.pipeline, SOURCE))) {
					return this.pipeline;
				}
			} catch (GpuDeviceLossException e) {
				throw e;
			} catch (RuntimeException e) {
				Vitrail.logger().error("The {} pass of frame generation did not compile",
						this.fragment.getPath(), e);
			}

			this.refused = true;
			this.pipeline = null;

			return null;
		}
	}

	private static final Flip FLIP_COLOUR = new Flip("flip_colour",
			flip("vec4", "rgba", "vec4(1.0)"), GpuFormat.RGBA8_UNORM);
	private static final Flip FLIP_DEPTH = new Flip("flip_depth",
			flip("float", "r", "1.0"), GpuFormat.R32_FLOAT);
	private static final Flip FLIP_VECTORS = new Flip("flip_vectors",
			flip("vec2", "rg", "vec2(1.0, -1.0)"), GpuFormat.RG16_FLOAT);

	/**
	 * The depth DLSS is handed while the pack draws the hand: the opaque depth, with the hand's own
	 * pixels put at the near plane. The hand is drawn through a volume of its own whose depths sit in
	 * a band in the middle of the range, so as the pack stores them the hand is not in front of
	 * anything, and DLSS, which finds the pixels the hand has just uncovered by a jump in depth, did
	 * not find them: their history was the hand, and the hand's colour trailed behind it across the
	 * world, the faster the player moved the longer. Forward depth, so the near plane is nought.
	 */
	private static final String HAND_DEPTH = """
			#version 460 core

			uniform sampler2D DepthSampler;
			uniform sampler2D HandlessSampler;

			layout(location = 0) out float ofFragData0;

			void main() {
				ivec2 here = ivec2(gl_FragCoord.xy);
				float depth = texelFetch(DepthSampler, here, 0).r;
				ofFragData0 = depth != texelFetch(HandlessSampler, here, 0).r ? 0.0 : depth;
			}
			""";

	/**
	 * DLSS's bias towards the current frame, raised on every pixel of the world whose history is the
	 * hand, and on the hand itself by {@code hand.bias}. The hand's history is wrong whenever it moves
	 * on its own, swaying behind the camera or swinging, because that animation is in its model and in
	 * no matrix its motion can be rebuilt from; at a render scale under a hundred DLSS leans on history
	 * hard enough for that to show as a ghost, and the bias is what stops it leaning there.
	 * <p>
	 * <strong>Found by following each pixel's own vector, not by a band of a fixed width.</strong>
	 * The history of a pixel is read where its motion vector points. The hand is held to the screen,
	 * so where it covers now is where it covered then, give or take the bob the small neighbourhood
	 * below allows for; a vector that lands on it means the history there is the hand. Walking
	 * forward, the world streams out of the centre past the hand fastest at the hand's own corner,
	 * so the pixels it uncovers in one frame run far wider than any fixed band, and a band let the
	 * hand's colour through to drift outward with the world. The neighbourhood of the pixel itself is
	 * kept as well, for the edge where nothing moves at all.
	 */
	private static final String HAND_MASK = """
			#version 460 core

			uniform sampler2D DepthSampler;
			uniform sampler2D HandlessSampler;
			uniform sampler2D MotionSampler;

			layout(location = 0) out float ofFragData0;

			bool hand(ivec2 at, ivec2 last) {
				ivec2 clamped = clamp(at, ivec2(0), last);

				return texelFetch(DepthSampler, clamped, 0).r != texelFetch(HandlessSampler, clamped, 0).r;
			}

			void main() {
				ivec2 last = textureSize(DepthSampler, 0) - 1;
				ivec2 here = ivec2(gl_FragCoord.xy);
				float bias = 0.0;
				if (hand(here, last)) {
					bias = HAND_BIAS;
				} else {
					vec2 vector = texelFetch(MotionSampler, here, 0).rg;
					ivec2 was = ivec2(floor(gl_FragCoord.xy + vector));
					for (int y = -2; y <= 2 && bias == 0.0; y += 2) {
						for (int x = -2; x <= 2; x += 2) {
							if (hand(was + ivec2(x, y), last) || hand(here + ivec2(x, y), last)) {
								bias = 1.0;
								break;
							}
						}
					}
				}

				ofFragData0 = bias;
			}
			""";

	/** A pass over the opaque depth, the depth without the hand and maybe the vectors, into one format. */
	private static final class HandPass {

		private final Identifier fragment;
		private final Supplier<String> source;
		private final GpuFormat format;
		private final String[] samplers;
		private RenderPipeline pipeline;
		private boolean refused;

		private HandPass(String name, Supplier<String> source, GpuFormat format,
				String... samplers) {
			this.fragment = Identifier.fromNamespaceAndPath(Vitrail.MOD_ID, "dlss/" + name);
			this.source = source;
			this.format = format;
			this.samplers = samplers;
		}

		private RenderPipeline get(GpuDevice device) {
			if (this.refused) {
				return null;
			}

			if (this.pipeline == null) {
				RenderPipeline.Builder builder = RenderPipeline.builder()
						.withLocation(Identifier.fromNamespaceAndPath(Vitrail.MOD_ID,
								"pipeline/" + this.fragment.getPath().replace('/', '_')))
						.withVertexShader(VERTEX_ID)
						.withFragmentShader(this.fragment)
						.withBindGroupLayout(BindGroupLayouts.GLOBALS)
						.withBindGroupLayout(GraphicsApi.samplers(this.samplers))
						.withVertexBinding(0, DefaultVertexFormat.POSITION_TEX)
						.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
						.withCull(false);
				GraphicsApi.withColorTarget(builder, Optional.empty(), this.format,
						ColorTargetState.WRITE_ALL);
				this.pipeline = builder.build();
			}

			try {
				if (GraphicsApi.valid(GraphicsApi.compile(device, this.pipeline, SOURCE))) {
					return this.pipeline;
				}
			} catch (GpuDeviceLossException e) {
				throw e;
			} catch (RuntimeException e) {
				Vitrail.logger().error("The {} pass of DLSS did not compile", this.fragment.getPath(), e);
			}

			this.refused = true;
			this.pipeline = null;

			return null;
		}
	}

	/**
	 * What frame generation is told is interface, in the swapchain's orientation and at its size:
	 * every pixel the interface drew over the picture, found as a difference from the copy taken
	 * before it was drawn, and the hand with a pixel of margin. Generated frames take those pixels
	 * from the rendered frame instead of interpolating them, which is the right answer for a hand
	 * held to the screen; interpolated, its colour was carried into the world rushing past it.
	 * Telling it the interface is not optional once anything is told: with an alpha tagged, frame
	 * generation reads it instead of finding the interface itself, and a hotbar left out of it would
	 * be warped with the world behind it.
	 */
	private static final String UI_ALPHA = """
			#version 460 core

			uniform sampler2D FinalSampler;
			uniform sampler2D HudlessSampler;
			uniform sampler2D DepthSampler;
			uniform sampler2D HandlessSampler;

			layout(location = 0) out float ofFragData0;

			bool hand(ivec2 at, ivec2 last) {
				ivec2 clamped = clamp(at, ivec2(0), last);

				return texelFetch(DepthSampler, clamped, 0).r != texelFetch(HandlessSampler, clamped, 0).r;
			}

			void main() {
				ivec2 size = textureSize(FinalSampler, 0);
				ivec2 here = ivec2(gl_FragCoord.xy);
				ivec2 stored = ivec2(here.x, size.y - 1 - here.y);
				bool drawnOver = texelFetch(FinalSampler, stored, 0) != texelFetch(HudlessSampler, here, 0);

				ivec2 render = textureSize(DepthSampler, 0);
				ivec2 at = ivec2((vec2(stored) + 0.5) * vec2(render) / vec2(size));
				bool held = false;
				for (int y = -1; y <= 1 && !held; y++) {
					for (int x = -1; x <= 1; x++) {
						if (hand(at + ivec2(x, y), render - 1)) {
							held = true;
							break;
						}
					}
				}

				ofFragData0 = drawnOver || held ? 1.0 : 0.0;
			}
			""";

	private static final String FINAL_SAMPLER = "FinalSampler";
	private static final String HUDLESS_SAMPLER = "HudlessSampler";

	private static final String DEPTH_SAMPLER = "DepthSampler";
	private static final String HANDLESS_SAMPLER = "HandlessSampler";
	private static final String MOTION_SAMPLER = "MotionSampler";

	private static final HandPass HAND_DEPTH_PASS = new HandPass("hand_depth", () -> HAND_DEPTH,
			GpuFormat.R32_FLOAT, DEPTH_SAMPLER, HANDLESS_SAMPLER);
	// The hand's bias is baked into the source when the pass is compiled, the settings file having
	// been read once at startup.
	private static final HandPass HAND_MASK_PASS = new HandPass("hand_mask",
			() -> HAND_MASK.replace("HAND_BIAS",
					String.format(Locale.ROOT, "%.3f", DlssSettings.handBias())),
			GpuFormat.R8_UNORM, DEPTH_SAMPLER, HANDLESS_SAMPLER, MOTION_SAMPLER);
	private static final HandPass UI_ALPHA_PASS = new HandPass("ui_alpha", () -> UI_ALPHA,
			GpuFormat.R8_UNORM, FINAL_SAMPLER, HUDLESS_SAMPLER, DEPTH_SAMPLER, HANDLESS_SAMPLER);

	private static final ShaderSource SOURCE = GraphicsApi.source((id, type) -> {
		if (type == ShaderType.VERTEX) {
			return VERTEX_ID.equals(id) ? VERTEX : null;
		}

		for (Flip flip : new Flip[] {FLIP_COLOUR, FLIP_DEPTH, FLIP_VECTORS}) {
			if (flip.fragment.equals(id)) {
				return flip.source;
			}
		}

		for (HandPass pass : new HandPass[] {HAND_DEPTH_PASS, HAND_MASK_PASS, UI_ALPHA_PASS}) {
			if (pass.fragment.equals(id)) {
				return pass.source.get();
			}
		}

		return null;
	});

	/** The upscaled world, a storage image at the window's size. */
	private TargetSurface output;

	/** Frame generation's turned over copies: depth and vectors at the render size, the picture at the window's. */
	private TargetSurface flippedDepth;
	private TargetSurface flippedVectors;
	private TargetSurface hudless;

	/** The hand-aware depth and the bias band, at the render size, on frames the pack draws the hand. */
	private TargetSurface handDepth;
	private TargetSurface handMask;

	/** The depth this frame's upscale was handed, which frame generation is handed too. */
	private GpuTextureView frameDepth;

	/** Frame generation's interface alpha, at the window's size, and whether this frame's inputs went out. */
	private TargetSurface interfaceAlpha;
	private boolean generationTagged;
	private long generationToken;

	private final Matrix4f current = new Matrix4f();
	private final Matrix4f previous = new Matrix4f();
	private final Matrix4f toPrevious = new Matrix4f();
	private final Matrix4f scratch = new Matrix4f();

	private int lastRenderWidth;
	private int lastRenderHeight;
	private int lastOutputWidth;
	private int lastOutputHeight;
	private boolean evaluatedLastFrame;
	private boolean broken;
	private long frames;

	/** Whether the upscale can run, which is the player's choice and the session's answer. */
	boolean available() {
		return !this.broken && DlssUpscaling.available();
	}

	/**
	 * Upscales this frame's world, and answers the window-sized result, or null when it could not
	 * run, in which case the caller draws what it would have drawn without DLSS.
	 *
	 * @param world the scaled world's colour, finished
	 */
	GpuTextureView upscale(CommandEncoder encoder, GpuDevice device, GpuBuffer quad,
			GpuTextureView world, int renderWidth, int renderHeight, int outputWidth,
			int outputHeight) {
		GpuTextureView depth = PackChain.opaqueDepth();
		this.frameDepth = null;
		GpuTextureView vectors = PackChain.motionVectors();
		PackValues values = PackChain.frameValues();
		if (!available() || depth == null || vectors == null || values == null) {
			this.evaluatedLastFrame = false;
			return null;
		}

		try {
			if (!ensure(outputWidth, outputHeight)) {
				return null;
			}

			long token = DlssUpscaling.frameToken();
			if (token == 0L) {
				return fail("Streamline handed out no frame token");
			}

			boolean reset = !this.evaluatedLastFrame || renderWidth != this.lastRenderWidth
					|| renderHeight != this.lastRenderHeight || outputWidth != this.lastOutputWidth
					|| outputHeight != this.lastOutputHeight || teleported(values.world());
			matrices(values.view(), values.world(), renderWidth, renderHeight);

			int result = DlssUpscaling.options(outputWidth, outputHeight,
					(float) renderWidth / outputWidth, DlssSettings.preset());
			if (result != 0) {
				return fail("slDLSSSetOptions answered " + result);
			}

			result = DlssUpscaling.constants(DlssUpscaling.VIEWPORT, token, this.current,
					this.toPrevious, values.view().gbufferModelView(), values.world().cameraPosition(),
					values.view().far(), false, renderWidth, renderHeight, reset);
			if (result != 0) {
				return fail("slSetConstants answered " + result);
			}

			GpuTextureView mask = handInputs(encoder, device, quad, depth, vectors, renderWidth,
					renderHeight);
			GpuTextureView dlssDepth = mask == null ? depth : this.handDepth.view();
			this.frameDepth = dlssDepth;

			if (D3D12DlssInterop.active()) {
				result = D3D12DlssInterop.upscale(encoder, token, world, dlssDepth, vectors, mask,
						this.output.view(), renderWidth, renderHeight, outputWidth, outputHeight);
				if (result != 0) {
					return fail("DXGI D3D12 DLSS evaluate answered " + result);
				}
			} else {
				VkCommandBuffer commands = commandBuffer(encoder);
				try (MemoryStack stack = MemoryStack.stackPush()) {
					VulkanCommandEncoder.memoryBarrier(commands, stack);
					describe(0, BUFFER_DEPTH, VALID_UNTIL_EVALUATE, dlssDepth, false);
					describe(1, BUFFER_MOTION_VECTORS, VALID_UNTIL_EVALUATE, vectors, false);
					describe(2, BUFFER_SCALING_INPUT, VALID_UNTIL_EVALUATE, world, false);
					describe(3, BUFFER_SCALING_OUTPUT, VALID_UNTIL_EVALUATE, this.output.storageView(),
							true);
					int tags = 4;
					if (mask != null) {
						describe(tags++, BUFFER_BIAS_CURRENT_COLOR, VALID_UNTIL_EVALUATE, mask, false);
					}

					result = DlssUpscaling.tag(DlssUpscaling.VIEWPORT, token, tags, commands.address());
					if (result != 0) {
						return fail("slSetTagForFrame answered " + result);
					}

					result = DlssUpscaling.evaluate(token, commands.address());
					if (result != 0) {
						return fail("slEvaluateFeature answered " + result);
					}

					VulkanCommandEncoder.memoryBarrier(commands, stack);
				}
			}

			if (this.frames == 0L) {
				Vitrail.logger().info("DLSS is upscaling the world, {}x{} to {}x{}, preset {}",
						renderWidth, renderHeight, outputWidth, outputHeight, DlssSettings.preset());
			}

			this.frames++;
			this.evaluatedLastFrame = true;
			this.lastRenderWidth = renderWidth;
			this.lastRenderHeight = renderHeight;
			this.lastOutputWidth = outputWidth;
			this.lastOutputHeight = outputHeight;

			return this.output.view();
		} catch (GpuDeviceLossException e) {
			throw e;
		} catch (Throwable e) {
			this.broken = true;
			Vitrail.logger().error("DLSS failed, so the render scale goes back to FSR for this "
					+ "session", e);
			return null;
		}
	}

	/**
	 * Hands frame generation this frame's inputs, turned over into the swapchain's orientation, on
	 * viewport nought. Runs after the upscaled world has reached the game's colour target and before
	 * the interface is drawn onto it, which is what makes that target the picture without the
	 * interface. Answers whether the inputs were tagged.
	 */
	boolean tagFrameGeneration(CommandEncoder encoder, GpuDevice device, GpuBuffer quad,
			GpuTextureView picture, int renderWidth, int renderHeight, int outputWidth,
			int outputHeight) {
		GpuTextureView depth = this.frameDepth;
		GpuTextureView vectors = PackChain.motionVectors();
		PackValues values = PackChain.frameValues();
		if (!DlssFrameGeneration.running() || !this.evaluatedLastFrame || depth == null
				|| vectors == null || values == null) {
			return false;
		}

		RenderPipeline colour = FLIP_COLOUR.get(device);
		RenderPipeline depthFlip = FLIP_DEPTH.get(device);
		RenderPipeline vectorFlip = FLIP_VECTORS.get(device);
		if (colour == null || depthFlip == null || vectorFlip == null) {
			return false;
		}

		try {
			this.flippedDepth = sized(this.flippedDepth, "Vitrail frame generation depth",
					GpuFormat.R32_FLOAT, renderWidth, renderHeight);
			this.flippedVectors = sized(this.flippedVectors, "Vitrail frame generation vectors",
					GpuFormat.RG16_FLOAT, renderWidth, renderHeight);
			this.hudless = sized(this.hudless, "Vitrail frame generation picture",
					GpuFormat.RGBA8_UNORM, outputWidth, outputHeight);

			draw(encoder, quad, depthFlip, depth, this.flippedDepth.view());
			draw(encoder, quad, vectorFlip, vectors, this.flippedVectors.view());
			draw(encoder, quad, colour, picture, this.hudless.view());

			long token = DlssUpscaling.frameToken();
			// The same matrices the upscale was handed, turned over into the swapchain's rows.
			int result = DlssUpscaling.constants(DlssFrameGeneration.VIEWPORT, token, this.current,
					this.toPrevious, values.view().gbufferModelView(), values.world().cameraPosition(),
					values.view().far(), true, renderWidth, renderHeight, false);
			if (result != 0) {
				Vitrail.logger().error("slSetConstants for frame generation answered {}", result);
				return false;
			}

			if (D3D12DlssInterop.active()) {
				result = D3D12DlssInterop.tagFrameGeneration(encoder, token,
						this.flippedDepth.view(), this.flippedVectors.view(), this.hudless.view(),
						renderWidth, renderHeight, outputWidth, outputHeight);
			} else {
				VkCommandBuffer commands = commandBuffer(encoder);
				try (MemoryStack stack = MemoryStack.stackPush()) {
					VulkanCommandEncoder.memoryBarrier(commands, stack);
					describe(0, BUFFER_DEPTH, VALID_UNTIL_PRESENT, this.flippedDepth.view(), false);
					describe(1, BUFFER_MOTION_VECTORS, VALID_UNTIL_PRESENT, this.flippedVectors.view(),
							false);
					describe(2, BUFFER_HUDLESS, VALID_UNTIL_PRESENT, this.hudless.view(), false);
					result = DlssUpscaling.tag(DlssFrameGeneration.VIEWPORT, token, 3, commands.address());
				}
			}

			if (result != 0) {
				Vitrail.logger().error("slSetTagForFrame for frame generation answered {}", result);
				return false;
			}

			this.generationTagged = true;
			this.generationToken = token;

			return true;
		} catch (GpuDeviceLossException e) {
			throw e;
		} catch (Throwable e) {
			Vitrail.logger().error("Frame generation's inputs could not be tagged this frame", e);
			return false;
		}
	}

	/** Frees every image this pass holds. */
	void release() {
		D3D12DlssInterop.releaseTextures();
		for (TargetSurface surface : new TargetSurface[] {this.output, this.flippedDepth,
				this.flippedVectors, this.hudless, this.handDepth, this.handMask,
				this.interfaceAlpha}) {
			if (surface != null) {
				surface.close();
			}
		}

		this.output = null;
		this.flippedDepth = null;
		this.flippedVectors = null;
		this.hudless = null;
		this.handDepth = null;
		this.handMask = null;
		this.interfaceAlpha = null;
		this.generationTagged = false;
		this.frameDepth = null;
		this.evaluatedLastFrame = false;
	}

	/**
	 * Tags what frame generation is to take from the rendered frame rather than interpolate: the
	 * interface, now that it has been drawn, and the hand. Runs at the very end of the frame, just
	 * before the game blits its colour target to the swapchain, and only on a frame whose inputs were
	 * tagged, on the same token. Outside any render pass.
	 *
	 * @param picture the game's colour target as it will be presented, interface included
	 */
	void tagInterface(CommandEncoder encoder, GpuDevice device, GpuBuffer quad,
			GpuTextureView picture) {
		boolean tagged = this.generationTagged;
		this.generationTagged = false;
		GpuTextureView depth = PackChain.opaqueDepth();
		GpuTextureView handless = PackChain.handlessDepth();
		if (!tagged || this.hudless == null || picture == null || quad == null || depth == null) {
			return;
		}

		RenderPipeline pipeline = UI_ALPHA_PASS.get(device);
		if (pipeline == null) {
			return;
		}

		try {
			this.interfaceAlpha = sized(this.interfaceAlpha, "Vitrail frame generation interface",
					GpuFormat.R8_UNORM, this.hudless.width(), this.hudless.height());
			// Without a hand this frame the depth stands in for the image without it, so no pixel is
			// taken for the hand and the alpha is the interface alone.
			drawWith(encoder, quad, pipeline, this.interfaceAlpha.view(),
					new String[] {FINAL_SAMPLER, HUDLESS_SAMPLER, DEPTH_SAMPLER, HANDLESS_SAMPLER},
					new GpuTextureView[] {picture, this.hudless.view(), depth,
							handless == null ? depth : handless});

			int result;
			if (D3D12DlssInterop.active()) {
				result = D3D12DlssInterop.tagInterface(encoder, this.generationToken,
						this.interfaceAlpha.view(), this.hudless.width(), this.hudless.height());
			} else {
				VkCommandBuffer commands = commandBuffer(encoder);
				try (MemoryStack stack = MemoryStack.stackPush()) {
					VulkanCommandEncoder.memoryBarrier(commands, stack);
					describe(0, BUFFER_UI_ALPHA, VALID_UNTIL_PRESENT, this.interfaceAlpha.view(), false);
					result = DlssUpscaling.tag(DlssFrameGeneration.VIEWPORT, this.generationToken, 1,
							commands.address());
				}
			}

			if (result != 0) {
				Vitrail.logger().error("slSetTagForFrame for the interface alpha answered {}", result);
			}
		} catch (GpuDeviceLossException e) {
			throw e;
		} catch (Throwable e) {
			Vitrail.logger().error("Frame generation's interface alpha could not be tagged this frame",
					e);
		}
	}

	private static void drawWith(CommandEncoder encoder, GpuBuffer quad, RenderPipeline pipeline,
			GpuTextureView into, String[] names, GpuTextureView[] views) {
		try (RenderPass pass = GraphicsApi.createRenderPass(encoder, () -> LABEL, into,
				Optional.empty())) {
			GraphicsApi.setPipeline(pass, pipeline);
			RenderSystem.bindDefaultUniforms(pass);
			pass.setVertexBuffer(0, quad.slice());
			for (int i = 0; i < names.length; i++) {
				GraphicsApi.bindTexture(pass, names[i], views[i],
						RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			}

			pass.draw(VERTICES, 1, 0, 0);
		}
	}

	/** The frame DLSS did not run on, so the next one it runs on starts without history. */
	void skipped() {
		this.evaluatedLastFrame = false;
	}

	/**
	 * Draws the hand-aware depth and the bias band, and answers the band, or null on a frame the
	 * pack draws no hand, or when either pass would not compile, in which case DLSS is handed the
	 * opaque depth as it is and no band.
	 */
	private GpuTextureView handInputs(CommandEncoder encoder, GpuDevice device, GpuBuffer quad,
			GpuTextureView depth, GpuTextureView vectors, int width, int height) {
		GpuTextureView handless = PackChain.handlessDepth();
		if (handless == null || quad == null) {
			return null;
		}

		RenderPipeline depthPass = HAND_DEPTH_PASS.get(device);
		RenderPipeline maskPass = HAND_MASK_PASS.get(device);
		if (depthPass == null || maskPass == null) {
			return null;
		}

		this.handDepth = sized(this.handDepth, "Vitrail DLSS depth", GpuFormat.R32_FLOAT, width,
				height);
		this.handMask = sized(this.handMask, "Vitrail DLSS hand band", GpuFormat.R8_UNORM, width,
				height);
		drawHand(encoder, quad, depthPass, depth, handless, null, this.handDepth.view());
		drawHand(encoder, quad, maskPass, depth, handless, vectors, this.handMask.view());

		return this.handMask.view();
	}

	private static void drawHand(CommandEncoder encoder, GpuBuffer quad, RenderPipeline pipeline,
			GpuTextureView depth, GpuTextureView handless, GpuTextureView vectors,
			GpuTextureView into) {
		try (RenderPass pass = GraphicsApi.createRenderPass(encoder, () -> LABEL, into,
				Optional.empty())) {
			GraphicsApi.setPipeline(pass, pipeline);
			RenderSystem.bindDefaultUniforms(pass);
			pass.setVertexBuffer(0, quad.slice());
			GraphicsApi.bindTexture(pass, DEPTH_SAMPLER, depth,
					RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			GraphicsApi.bindTexture(pass, HANDLESS_SAMPLER, handless,
					RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			if (vectors != null) {
				GraphicsApi.bindTexture(pass, MOTION_SAMPLER, vectors,
						RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			}

			pass.draw(VERTICES, 1, 0, 0);
		}
	}

	private GpuTextureView fail(String why) {
		this.broken = true;
		this.evaluatedLastFrame = false;
		Vitrail.logger().error("{}, so DLSS is off for this session and the render scale goes back "
				+ "to FSR", why);

		return null;
	}

	private boolean ensure(int width, int height) {
		try {
			if (this.output == null) {
				this.output = new TargetSurface("Vitrail DLSS output", GpuFormat.RGBA8_UNORM, false,
						true, width, height);
			} else {
				this.output.resize(width, height);
			}

			return true;
		} catch (GpuDeviceLossException e) {
			throw e;
		} catch (RuntimeException e) {
			this.broken = true;
			Vitrail.logger().error("Could not allocate the DLSS output at {}x{}", width, height, e);
			return false;
		}
	}

	private static TargetSurface sized(TargetSurface surface, String label, GpuFormat format,
			int width, int height) {
		if (surface == null) {
			return new TargetSurface(label, format, false, width, height);
		}

		surface.resize(width, height);

		return surface;
	}

	/**
	 * The frame's camera with the jitter taken back out, and the matrix that carries a clip position
	 * of this frame to the frame before, both in the device's own volume. The same composition
	 * {@link MotionVectors} draws with, so the vectors and the matrices describe one motion.
	 */
	private void matrices(ViewMatrices view, WorldState world, int renderWidth, int renderHeight) {
		this.current.set(view.rendered());
		DlssUpscaling.removeJitter(this.current);
		this.current.mul(view.gbufferModelView());

		this.previous.set(view.previousRendered());
		DlssUpscaling.removePreviousJitter(this.previous,
				this.lastRenderWidth == 0 ? renderWidth : this.lastRenderWidth,
				this.lastRenderHeight == 0 ? renderHeight : this.lastRenderHeight);
		Vector3dc now = world.cameraPosition();
		Vector3dc before = world.previousCameraPosition();
		this.previous.mul(view.gbufferPreviousModelView())
				.translate((float) (now.x() - before.x()), (float) (now.y() - before.y()),
						(float) (now.z() - before.z()));

		this.current.invert(this.scratch);
		this.previous.mul(this.scratch, this.toPrevious);

		// Handed on as the projection alone, which is what cameraViewToClip asks for.
		this.current.set(view.rendered());
		DlssUpscaling.removeJitter(this.current);
	}

	private static boolean teleported(WorldState world) {
		Vector3dc now = world.cameraPosition();
		Vector3dc before = world.previousCameraPosition();

		return now.distanceSquared(before) > 32.0 * 32.0;
	}

	private static VkCommandBuffer commandBuffer(CommandEncoder encoder) {
		VulkanCommandEncoder backend =
				(VulkanCommandEncoder) ((CommandEncoderAccessor) encoder).vitrail$backend();

		return ((VulkanCommandEncoderAccessor) backend).vitrail$commandBuffer();
	}

	private static void draw(CommandEncoder encoder, GpuBuffer quad, RenderPipeline pipeline,
			GpuTextureView from, GpuTextureView into) {
		try (RenderPass pass = GraphicsApi.createRenderPass(encoder, () -> LABEL, into,
				Optional.empty())) {
			GraphicsApi.setPipeline(pass, pipeline);
			RenderSystem.bindDefaultUniforms(pass);
			pass.setVertexBuffer(0, quad.slice());
			GraphicsApi.bindTexture(pass, SAMPLER, from,
					RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			pass.draw(VERTICES, 1, 0, 0);
		}
	}

	/** Describes a view into a tag slot from its Vulkan handles, which is what Streamline is handed. */
	private static void describe(int slot, int type, int lifecycle, GpuTextureView view,
			boolean storage) {
		VulkanGpuTexture texture = (VulkanGpuTexture) view.texture();
		DlssUpscaling.describe(slot, type, lifecycle, texture.vkImage(),
				((VulkanGpuTextureView) view).vkImageView(), VulkanConst.toVk(texture.getFormat()),
				view.getWidth(0), view.getHeight(0), TARGET_USAGE | (storage ? STORAGE_USAGE : 0));
	}
}
