package dev.vitrail.render.dlss;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * The sub-pixel offset DLSS needs each frame to be drawn at, which is what it rebuilds detail out of.
 * <p>
 * <strong>Applied once, to the projection, and everything follows it.</strong> The offset is a
 * translation pre-multiplied into the level's projection in clip space, so a point lands
 * {@code (x, y)} render pixels away from where it would have, along the axes of the image as it is
 * stored: x to the right and y down the rows, which on this backend is also the way the viewport
 * runs. The matrix the game uploads for the level and the one this engine publishes to the pack are
 * both moved, so the geometry the pack draws and the positions it rebuilds from depth stay one and
 * the same; the hand keeps its own projection and is not moved.
 * <p>
 * <strong>The sequence is Halton (2, 3)</strong>, the one NVIDIA's guide names, with a phase count
 * of eight times the square of the upscale ratio so that every output pixel is visited by enough
 * different samples, capped so that a very small render scale does not stretch a cycle over seconds.
 * <p>
 * The motion vectors are drawn through the jittered pair of matrices, so they carry the difference
 * of two offsets as well as the motion; {@link #motionCorrectionX} is what takes it back out, since
 * DLSS is told its vectors are not jittered.
 */
public final class DlssJitter {

	private static final int MIN_PHASES = 8;
	private static final int MAX_PHASES = 64;

	private static int index;
	private static boolean active;
	private static boolean previousActive;
	private static float x;
	private static float y;
	private static float previousX;
	private static float previousY;
	private static int width;
	private static int height;

	private DlssJitter() {
	}

	/**
	 * Moves to the next offset for a frame drawn at {@code renderWidth} by {@code renderHeight} for a
	 * window of {@code outputWidth} by {@code outputHeight}. Called where the world phase begins,
	 * before the level's projection is uploaded.
	 */
	public static void advance(int renderWidth, int renderHeight, int outputWidth, int outputHeight) {
		previousActive = active;
		previousX = active ? x : 0.0F;
		previousY = active ? y : 0.0F;

		float ratio = (float) outputWidth / Math.max(1, renderWidth);
		int phases = Math.clamp(Math.round(MIN_PHASES * ratio * ratio), MIN_PHASES, MAX_PHASES);
		index = (index + 1) % phases;
		x = halton(index + 1, 2) - 0.5F;
		y = halton(index + 1, 3) - 0.5F;
		width = renderWidth;
		height = renderHeight;
		active = true;
	}

	/** Stops jittering, from the next frame on, for every frame DLSS does not draw. */
	public static void stop() {
		previousActive = active;
		active = false;
		previousX = 0.0F;
		previousY = 0.0F;
		x = 0.0F;
		y = 0.0F;
	}

	/** Whether this frame is being drawn with an offset. */
	public static boolean active() {
		return active;
	}

	/** Whether the frame before was, which a reset needs to know. */
	static boolean previousActive() {
		return previousActive;
	}

	/** The offset in render pixels, right being positive. */
	public static float x() {
		return active ? x : 0.0F;
	}

	/** The offset in render pixels, down the stored rows being positive. */
	public static float y() {
		return active ? y : 0.0F;
	}

	/** What to add to a motion vector drawn through the jittered matrices, in render pixels. */
	public static float motionCorrectionX() {
		return active ? x - previousX : 0.0F;
	}

	/** {@link #motionCorrectionX}'s other half. */
	public static float motionCorrectionY() {
		return active ? y - previousY : 0.0F;
	}

	/** The offset as reported to DLSS, which a settings file may turn round on either axis. */
	static float reportedX() {
		return DlssSettings.jitterSignX() * x();
	}

	static float reportedY() {
		return DlssSettings.jitterSignY() * y();
	}

	/**
	 * Moves a projection by this frame's offset, in place, and hands it back. Does nothing on a frame
	 * that is not jittered.
	 */
	public static Matrix4f apply(Matrix4f projection) {
		if (active && width > 0 && height > 0) {
			projection.translateLocal(2.0F * x / width, 2.0F * y / height, 0.0F);
		}

		return projection;
	}

	/** A jittered copy of a projection, or the projection itself on a frame that is not jittered. */
	public static Matrix4fc applied(Matrix4fc projection) {
		return active ? apply(new Matrix4f(projection)) : projection;
	}

	/** Takes this frame's offset back out of a projection that carries it, in place. */
	static Matrix4f remove(Matrix4f projection) {
		if (active && width > 0 && height > 0) {
			projection.translateLocal(-2.0F * x / width, -2.0F * y / height, 0.0F);
		}

		return projection;
	}

	/** Takes the previous frame's offset back out of the previous frame's projection, in place. */
	static Matrix4f removePrevious(Matrix4f projection, int previousWidth, int previousHeight) {
		if (previousActive && previousWidth > 0 && previousHeight > 0) {
			projection.translateLocal(-2.0F * previousX / previousWidth,
					-2.0F * previousY / previousHeight, 0.0F);
		}

		return projection;
	}

	private static float halton(int index, int base) {
		float fraction = 1.0F;
		float result = 0.0F;
		int i = index;
		while (i > 0) {
			fraction /= base;
			result += fraction * (i % base);
			i /= base;
		}

		return result;
	}
}
