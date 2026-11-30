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

import java.util.Optional;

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

	private static final int VALID_UNTIL_PRESENT = 1;
	private static final int VALID_UNTIL_EVALUATE = 2;

	private static final int TAGS = 4;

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
				this.pipeline = RenderPipeline.builder()
						.withLocation(Identifier.fromNamespaceAndPath(Vitrail.MOD_ID,
								"pipeline/" + this.fragment.getPath().replace('/', '_')))
						.withVertexShader(VERTEX_ID)
						.withFragmentShader(this.fragment)
						.withBindGroupLayout(BindGroupLayouts.GLOBALS)
						.withBindGroupLayout(GraphicsApi.samplers(SAMPLER))
						.withVertexBinding(0, DefaultVertexFormat.POSITION_TEX)
						.withColorTargetState(new ColorTargetState(Optional.empty(), this.format,
								ColorTargetState.WRITE_ALL))
						.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
						.withCull(false)
						.build();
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

	private static final ShaderSource SOURCE = GraphicsApi.source((id, type) -> {
		if (type == ShaderType.VERTEX) {
			return VERTEX_ID.equals(id) ? VERTEX : null;
		}

		for (Flip flip : new Flip[] {FLIP_COLOUR, FLIP_DEPTH, FLIP_VECTORS}) {
			if (flip.fragment.equals(id)) {
				return flip.source;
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
	GpuTextureView upscale(CommandEncoder encoder, GpuTextureView world, int renderWidth,
			int renderHeight, int outputWidth, int outputHeight) {
		GpuTextureView depth = PackChain.opaqueDepth();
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

			VkCommandBuffer commands = commandBuffer(encoder);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VulkanCommandEncoder.memoryBarrier(commands, stack);
				describe(0, BUFFER_DEPTH, VALID_UNTIL_EVALUATE, depth, false);
				describe(1, BUFFER_MOTION_VECTORS, VALID_UNTIL_EVALUATE, vectors, false);
				describe(2, BUFFER_SCALING_INPUT, VALID_UNTIL_EVALUATE, world, false);
				describe(3, BUFFER_SCALING_OUTPUT, VALID_UNTIL_EVALUATE, this.output.storageView(),
						true);
				result = DlssUpscaling.tag(DlssUpscaling.VIEWPORT, token, TAGS, commands.address());
				if (result != 0) {
					return fail("slSetTagForFrame answered " + result);
				}

				result = DlssUpscaling.evaluate(token, commands.address());
				if (result != 0) {
					return fail("slEvaluateFeature answered " + result);
				}

				VulkanCommandEncoder.memoryBarrier(commands, stack);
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
		GpuTextureView depth = PackChain.opaqueDepth();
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

			VkCommandBuffer commands = commandBuffer(encoder);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VulkanCommandEncoder.memoryBarrier(commands, stack);
				describe(0, BUFFER_DEPTH, VALID_UNTIL_PRESENT, this.flippedDepth.view(), false);
				describe(1, BUFFER_MOTION_VECTORS, VALID_UNTIL_PRESENT, this.flippedVectors.view(),
						false);
				describe(2, BUFFER_HUDLESS, VALID_UNTIL_PRESENT, this.hudless.view(), false);
				result = DlssUpscaling.tag(DlssFrameGeneration.VIEWPORT, token, 3, commands.address());
			}

			if (result != 0) {
				Vitrail.logger().error("slSetTagForFrame for frame generation answered {}", result);
				return false;
			}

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
		for (TargetSurface surface : new TargetSurface[] {this.output, this.flippedDepth,
				this.flippedVectors, this.hudless}) {
			if (surface != null) {
				surface.close();
			}
		}

		this.output = null;
		this.flippedDepth = null;
		this.flippedVectors = null;
		this.hudless = null;
		this.evaluatedLastFrame = false;
	}

	/** The frame DLSS did not run on, so the next one it runs on starts without history. */
	void skipped() {
		this.evaluatedLastFrame = false;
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
		try (RenderPass pass = encoder.createRenderPass(() -> LABEL, into, Optional.empty())) {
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
