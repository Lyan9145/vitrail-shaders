package dev.vitrail.render.dlss;

import dev.vitrail.Vitrail;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3dc;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

/**
 * The structures DLSS Super Resolution is handed each frame, kept in native memory for the whole
 * session and refilled in place: the options, the per-frame constants, the resource descriptions
 * and the tags that point at them.
 * <p>
 * Every offset is the one the SDK 2.14.16 headers place the field at, which {@link Streamline}
 * says how it was read. Streamline copies what it is handed before each call returns, so one set
 * of structures serves both viewports.
 */
public final class DlssUpscaling {

	private static final Arena ARENA = Arena.global();

	/** Viewport one, the upscaler's own: frame generation has nought. */
	public static final MemorySegment VIEWPORT = DlssFrameGeneration.viewport(1);

	private static final int MAX_TAGS = 6;
	private static final long RESOURCE_BYTES = 112;
	private static final long TAG_BYTES = 64;

	private static final MemorySegment CONSTANTS =
			Streamline.structure(ARENA, 456, Streamline.CONSTANTS, 2);
	private static final MemorySegment OPTIONS =
			Streamline.structure(ARENA, 88, Streamline.DLSS_OPTIONS, 3);
	private static final MemorySegment OPTIMAL =
			Streamline.structure(ARENA, 64, Streamline.DLSS_OPTIMAL, 1);
	private static final MemorySegment RESOURCES = ARENA.allocate(RESOURCE_BYTES * MAX_TAGS, 8);
	private static final MemorySegment TAGS = ARENA.allocate(TAG_BYTES * MAX_TAGS, 8);
	private static final MemorySegment[] RESOURCE_SLOTS = new MemorySegment[MAX_TAGS];
	private static final MemorySegment[] TAG_SLOTS = new MemorySegment[MAX_TAGS];
	private static final MemorySegment INPUTS = ARENA.allocate(ADDRESS);

	private static final int MODE_MAX_PERFORMANCE = 1;
	private static final int MODE_BALANCED = 2;
	private static final int MODE_MAX_QUALITY = 3;
	private static final int MODE_ULTRA_PERFORMANCE = 4;
	private static final int MODE_DLAA = 6;

	private static final float[] MATRIX = new float[16];
	private static final Matrix4f CONVERSION_NORMAL = new Matrix4f().m22(-1.0F).m32(1.0F);
	private static final Matrix4f CONVERSION_NORMAL_INVERSE =
			new Matrix4f(CONVERSION_NORMAL).invert();
	private static final Matrix4f CONVERSION_FLIPPED =
			new Matrix4f(CONVERSION_NORMAL).mulLocal(new Matrix4f().m11(-1.0F));
	private static final Matrix4f CONVERSION_FLIPPED_INVERSE =
			new Matrix4f(CONVERSION_FLIPPED).invert();
	private static final Matrix4f WORK = new Matrix4f();

	private static int sentWidth;
	private static int sentHeight;
	private static int sentMode = -1;
	private static int sentPreset = -1;

	static {
		for (int slot = 0; slot < MAX_TAGS; slot++) {
			MemorySegment resource = RESOURCES.asSlice(slot * RESOURCE_BYTES, RESOURCE_BYTES);
			Streamline.header(resource, Streamline.RESOURCE, 1);
			RESOURCE_SLOTS[slot] = resource;
			MemorySegment tag = TAGS.asSlice(slot * TAG_BYTES, TAG_BYTES);
			Streamline.header(tag, Streamline.RESOURCE_TAG, 1);
			tag.set(ADDRESS, 32, resource);
			TAG_SLOTS[slot] = tag;
		}
	}

	private DlssUpscaling() {
	}

	/** Whether the player chose DLSS and this session can run it. */
	public static boolean available() {
		return DlssSettings.upscaler() == DlssSettings.Upscaler.DLSS && Streamline.dlssAvailable();
	}

	/** The frame's one token, shared with frame generation and the latency markers. */
	public static long frameToken() {
		return Streamline.frameToken();
	}

	/**
	 * Sends the options when the output size, the mode or the preset moved, and answers
	 * {@code sl::Result}. The mode follows the render scale: the nearest of DLSS's own ratios, and
	 * DLAA at the window's own size.
	 */
	public static int options(int outputWidth, int outputHeight, float ratio, DlssSettings.Preset preset)
			throws Throwable {
		int mode = mode(ratio);
		int presetValue = preset.nativeValue();
		if (mode == sentMode && presetValue == sentPreset && outputWidth == sentWidth
				&& outputHeight == sentHeight) {
			return Streamline.OK;
		}

		OPTIONS.set(JAVA_INT, 32, mode);
		OPTIONS.set(JAVA_INT, 36, outputWidth);
		OPTIONS.set(JAVA_INT, 40, outputHeight);
		OPTIONS.set(JAVA_FLOAT, 44, 0.0F);
		OPTIONS.set(JAVA_FLOAT, 48, 1.0F);
		OPTIONS.set(JAVA_FLOAT, 52, 1.0F);
		// The picture DLSS is handed is the pack's finished, tone mapped one, eight bits a channel.
		OPTIONS.set(JAVA_BYTE, 56, (byte) 0);
		OPTIONS.set(JAVA_BYTE, 57, (byte) 0);
		OPTIONS.set(JAVA_BYTE, 58, (byte) 0);
		for (long offset = 60; offset <= 80; offset += 4) {
			OPTIONS.set(JAVA_INT, offset, presetValue);
		}

		OPTIONS.set(JAVA_BYTE, 84, (byte) 1);
		OPTIONS.set(JAVA_BYTE, 85, (byte) 0);

		int result = Streamline.dlssSetOptions(VIEWPORT, OPTIONS);
		if (result == Streamline.OK) {
			sentMode = mode;
			sentPreset = presetValue;
			sentWidth = outputWidth;
			sentHeight = outputHeight;
			logRange(mode, outputWidth, outputHeight);
		}

		return result;
	}

	private static int mode(float ratio) {
		if (ratio >= 0.99F) {
			return MODE_DLAA;
		}

		if (ratio >= 0.62F) {
			return MODE_MAX_QUALITY;
		}

		if (ratio >= 0.54F) {
			return MODE_BALANCED;
		}

		if (ratio >= 0.42F) {
			return MODE_MAX_PERFORMANCE;
		}

		return MODE_ULTRA_PERFORMANCE;
	}

	private static void logRange(int mode, int outputWidth, int outputHeight) {
		try {
			int result = Streamline.dlssGetOptimalSettings(OPTIONS, OPTIMAL);
			if (result == Streamline.OK) {
				Vitrail.logger().info("DLSS mode {} for {}x{}: optimal {}x{}, accepts {}x{} to {}x{}",
						mode, outputWidth, outputHeight, OPTIMAL.get(JAVA_INT, 32),
						OPTIMAL.get(JAVA_INT, 36), OPTIMAL.get(JAVA_INT, 44), OPTIMAL.get(JAVA_INT, 48),
						OPTIMAL.get(JAVA_INT, 52), OPTIMAL.get(JAVA_INT, 56));
			}
		} catch (Throwable e) {
			Vitrail.logger().warn("Could not ask DLSS for its render size range", e);
		}
	}

	/**
	 * Fills and sends one viewport's constants for this frame.
	 *
	 * @param projection the camera's projection without the jitter, in the device's volume
	 * @param toPrevious this frame's clip space to the previous frame's, in the same volume
	 * @param modelView  the rotation from the world to the camera
	 * @param flipped    whether the viewport sees the images turned over, which frame generation's does
	 */
	public static int constants(MemorySegment viewport, long token, Matrix4fc projection,
			Matrix4fc toPrevious, Matrix4fc modelView, Vector3dc camera, float far, boolean flipped,
			int renderWidth, int renderHeight, boolean reset) throws Throwable {
		// Into the volume the tagged depth is in, and for frame generation into the rows of the
		// swapchain: z' = w - z, then y' = -y.
		Matrix4f conversion = flipped ? CONVERSION_FLIPPED : CONVERSION_NORMAL;
		Matrix4f conversionInverse = flipped ? CONVERSION_FLIPPED_INVERSE : CONVERSION_NORMAL_INVERSE;

		MemorySegment c = CONSTANTS;
		WORK.set(conversion).mul(projection);
		put(c, 32, WORK);
		WORK.invert();
		put(c, 96, WORK);
		put(c, 160, WORK.identity());
		WORK.set(conversion).mul(toPrevious).mul(conversionInverse);
		put(c, 224, WORK);
		WORK.invert();
		put(c, 288, WORK);

		c.set(JAVA_FLOAT, 352, DlssJitter.reportedX());
		c.set(JAVA_FLOAT, 356, flipped ? -DlssJitter.reportedY() : DlssJitter.reportedY());
		c.set(JAVA_FLOAT, 360, 1.0F / renderWidth);
		c.set(JAVA_FLOAT, 364, 1.0F / renderHeight);
		c.set(JAVA_FLOAT, 368, 0.0F);
		c.set(JAVA_FLOAT, 372, 0.0F);

		c.set(JAVA_FLOAT, 376, (float) camera.x());
		c.set(JAVA_FLOAT, 380, (float) camera.y());
		c.set(JAVA_FLOAT, 384, (float) camera.z());
		c.set(JAVA_FLOAT, 388, modelView.m01());
		c.set(JAVA_FLOAT, 392, modelView.m11());
		c.set(JAVA_FLOAT, 396, modelView.m21());
		c.set(JAVA_FLOAT, 400, modelView.m00());
		c.set(JAVA_FLOAT, 404, modelView.m10());
		c.set(JAVA_FLOAT, 408, modelView.m20());
		c.set(JAVA_FLOAT, 412, -modelView.m02());
		c.set(JAVA_FLOAT, 416, -modelView.m12());
		c.set(JAVA_FLOAT, 420, -modelView.m22());

		float m00 = Math.abs(projection.m00());
		float m11 = Math.abs(projection.m11());
		c.set(JAVA_FLOAT, 424, 0.05F);
		c.set(JAVA_FLOAT, 428, Math.max(far, 1.0F));
		c.set(JAVA_FLOAT, 432, (float) (2.0 * Math.atan(1.0 / Math.max(m11, 1.0e-6F))));
		c.set(JAVA_FLOAT, 436, m00 == 0.0F ? 1.0F : m11 / m00);
		c.set(JAVA_FLOAT, 440, Float.MAX_VALUE);

		c.set(JAVA_BYTE, 444, (byte) 0);
		c.set(JAVA_BYTE, 445, (byte) 1);
		c.set(JAVA_BYTE, 446, (byte) 0);
		c.set(JAVA_BYTE, 447, (byte) (reset ? 1 : 0));
		c.set(JAVA_BYTE, 448, (byte) 0);
		c.set(JAVA_BYTE, 449, (byte) 0);
		c.set(JAVA_BYTE, 450, (byte) 0);
		c.set(JAVA_FLOAT, 452, 40.0F);

		return Streamline.setConstants(c, token, viewport);
	}

	/**
	 * JOML keeps a matrix column after column and Streamline reads rows multiplied from the left, so
	 * the columns written out as they are stored are exactly the rows it wants.
	 */
	private static void put(MemorySegment c, long offset, Matrix4fc matrix) {
		matrix.get(MATRIX);
		MemorySegment.copy(MATRIX, 0, c, JAVA_FLOAT, offset, 16);
	}

	/** Describes one image into a tag slot: which buffer it is, for how long it holds, and its Vulkan handles. */
	public static void describe(int slot, int type, int lifecycle, long image, long view, int format,
			int width, int height, int usage) {
		MemorySegment resource = RESOURCE_SLOTS[slot];
		resource.set(JAVA_INT, 32, 0);
		resource.set(JAVA_LONG, 40, image);
		resource.set(JAVA_LONG, 48, 0L);
		resource.set(JAVA_LONG, 56, view);
		resource.set(JAVA_INT, 64, 1);
		resource.set(JAVA_INT, 68, width);
		resource.set(JAVA_INT, 72, height);
		resource.set(JAVA_INT, 76, format);
		resource.set(JAVA_INT, 80, 1);
		resource.set(JAVA_INT, 84, 1);
		resource.set(JAVA_LONG, 88, 0L);
		resource.set(JAVA_INT, 96, 0);
		resource.set(JAVA_INT, 100, usage);
		resource.set(JAVA_SHORT, 104, (short) 0);
		resource.set(JAVA_SHORT, 106, (short) 0);

		MemorySegment tag = TAG_SLOTS[slot];
		tag.set(JAVA_INT, 40, type);
		tag.set(JAVA_INT, 44, lifecycle);
		tag.set(JAVA_INT, 48, 0);
		tag.set(JAVA_INT, 52, 0);
		tag.set(JAVA_INT, 56, 0);
		tag.set(JAVA_INT, 60, 0);
	}

	/** Describes one D3D12 texture into a tag slot for DXGI present interop. */
	public static void describeD3D12(int slot, int type, int lifecycle, long d3dResource, int state) {
		MemorySegment resource = RESOURCE_SLOTS[slot];
		resource.set(JAVA_INT, 32, 0);
		resource.set(JAVA_LONG, 40, d3dResource);
		resource.set(JAVA_LONG, 48, 0L);
		resource.set(JAVA_LONG, 56, 0L);
		resource.set(JAVA_INT, 64, state);
		resource.set(JAVA_INT, 68, 0);
		resource.set(JAVA_INT, 72, 0);
		resource.set(JAVA_INT, 76, 0);
		resource.set(JAVA_INT, 80, 0);
		resource.set(JAVA_INT, 84, 0);
		resource.set(JAVA_LONG, 88, 0L);
		resource.set(JAVA_INT, 96, 0);
		resource.set(JAVA_INT, 100, 0);
		resource.set(JAVA_SHORT, 104, (short) 0);
		resource.set(JAVA_SHORT, 106, (short) 0);

		MemorySegment tag = TAG_SLOTS[slot];
		tag.set(JAVA_INT, 40, type);
		tag.set(JAVA_INT, 44, lifecycle);
		tag.set(JAVA_INT, 48, 0);
		tag.set(JAVA_INT, 52, 0);
		tag.set(JAVA_INT, 56, 0);
		tag.set(JAVA_INT, 60, 0);
	}

	/** Hands the first {@code count} described slots to Streamline for this frame. */
	public static int tag(MemorySegment viewport, long token, int count, long commandBuffer)
			throws Throwable {
		return Streamline.setTags(token, viewport, TAGS, count, commandBuffer);
	}

	/** Records the upscale into the command buffer. */
	public static int evaluate(long token, long commandBuffer) throws Throwable {
		INPUTS.set(ADDRESS, 0, VIEWPORT);

		return Streamline.evaluate(Streamline.FEATURE_DLSS, token, INPUTS, 1, commandBuffer);
	}

	/** Takes this frame's jitter back out of a projection. */
	public static Matrix4f removeJitter(Matrix4f projection) {
		return DlssJitter.remove(projection);
	}

	/** Takes the previous frame's jitter back out of its projection. */
	public static Matrix4f removePreviousJitter(Matrix4f projection, int width, int height) {
		return DlssJitter.removePrevious(projection, width, height);
	}
}
