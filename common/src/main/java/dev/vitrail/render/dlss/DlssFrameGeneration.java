package dev.vitrail.render.dlss;

import dev.vitrail.Vitrail;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.Locale;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * NVIDIA DLSS Frame Generation: when it is switched on and off, how many frames it makes, and the
 * Reflex mode it cannot run without.
 * <p>
 * <strong>It runs on viewport nought, and DLSS Super Resolution on viewport one.</strong> Frame
 * generation only ever reads viewport nought, and what it reads there has to be in the orientation
 * of the swapchain image it interpolates. The game stores its images bottom row first and turns
 * them over in the blit that presents them, so the depth, the motion vectors and the picture
 * without the interface are handed to frame generation as turned over copies, and its constants
 * are expressed in that orientation, while the upscaler keeps the images as they are drawn on a
 * viewport of its own. The two sets of tags then never compete for one buffer type.
 * <p>
 * <strong>It is switched by state, not by frame.</strong> The options are only sent when what is
 * asked changes: on the first frame whose inputs were tagged, off after a few frames in a row whose
 * inputs were not (the title screen, a loading screen), and off for the moment the swapchain is
 * rebuilt, which NVIDIA's checklist asks for around any window manipulation.
 */
public final class DlssFrameGeneration {

	private static final int MODE_OFF = 0;
	private static final int MODE_ON = 1;
	private static final int REFLEX_LOW_LATENCY = 1;

	/** Frames without tagged inputs before generation is switched off, so one odd frame does not flap it. */
	private static final int UNTAGGED_GRACE = 3;

	private static final Arena ARENA = Arena.global();

	/** Viewport nought, the only one frame generation reads. */
	public static final MemorySegment VIEWPORT = viewport(0);

	private static final MemorySegment OPTIONS =
			Streamline.structure(ARENA, 120, Streamline.DLSSG_OPTIONS, 5);
	private static final MemorySegment STATE =
			Streamline.structure(ARENA, 88, Streamline.DLSSG_STATE, 4);
	private static final MemorySegment REFLEX =
			Streamline.structure(ARENA, 48, Streamline.REFLEX_OPTIONS, 1);

	private static boolean on;
	private static int generated;
	private static boolean suspended;
	private static boolean reflexSet;
	private static boolean failed;
	private static int untagged;
	private static int maxGenerated = -1;

	/**
	 * A switch decided during a frame and sent after that frame's present, or null for none. See
	 * {@link #afterPresent} for why it waits.
	 */
	private static Boolean pendingWant;
	private static int pendingCount;

	/** Set once the game has begun closing, after which generation only ever goes off. */
	private static volatile boolean closing;

	/** Rendered frames between two readings of how many were presented, a few seconds' worth. */
	private static final int COUNT_EVERY = 600;
	private static int rendered;
	private static long countedSince;
	private static String lastState = "not started";

	private DlssFrameGeneration() {
	}

	static MemorySegment viewport(int id) {
		MemorySegment segment = Streamline.structure(ARENA, 40, Streamline.VIEWPORT, 1);
		segment.set(JAVA_INT, 32, id);

		return segment;
	}

	/** Whether the player asked for frame generation and this session can give it. */
	public static boolean wanted() {
		return DlssSettings.frameGeneration() != DlssSettings.FrameGeneration.OFF
				&& Streamline.frameGenerationAvailable() && !failed;
	}

	/**
	 * Whether the frame loop has to carry Reflex and the latency markers, which is from the moment
	 * generation is asked for rather than from the moment it is running: it will not start without
	 * them.
	 */
	public static boolean running() {
		return wanted() && !suspended && !closing;
	}

	/** Whether the options say on, which is what generated frames being presented needs. */
	public static boolean generating() {
		return on;
	}

	/**
	 * Takes the end of one frame's world: whether its inputs were tagged, and so whether generation
	 * can be on for it. Sends the options only when the answer changes.
	 */
	public static void frame(boolean tagged) {
		if (!Streamline.proxied()) {
			return;
		}

		untagged = tagged ? 0 : untagged + 1;
		boolean want = running() && (tagged || (on && untagged < UNTAGGED_GRACE));
		if (want && maxGenerated < 0) {
			// Asked before the first switch on, which the state allows, so that a count the card
			// cannot make is clamped rather than refused and latched off for the session.
			try {
				readState();
			} catch (Throwable e) {
				Vitrail.logger().warn("Could not read the frame generation state before starting it", e);
			}

			maxGenerated = Math.max(maxGenerated, 0);
		}

		int asked = Math.max(1, DlssSettings.frameGeneration().generated());
		int count = maxGenerated > 0 ? Math.min(asked, maxGenerated) : asked;
		if (want == on && (!want || count == generated)) {
			pendingWant = null;
			if (on) {
				count();
			}

			return;
		}

		pendingWant = want;
		pendingCount = count;
	}

	/**
	 * Sends a switch decided during the frame that was just presented.
	 * <p>
	 * <strong>Generation is only ever switched between a present and the next acquire.</strong> While
	 * it is on, Streamline signals the semaphore the game's acquire hands it only once its own
	 * generation work for that image has been submitted, and the game's blit waits on that semaphore.
	 * Switched off between the acquire and the present, the signal never comes, the blit's wait is
	 * never met, and the next wait for the queue to drain never returns: the game hung that way at
	 * shutdown, in {@code vkQueueWaitIdle}, with Streamline's log saying its own wait had timed out.
	 * Here no image is acquired, so nothing is left waiting on a semaphore the switch strands.
	 */
	public static void afterPresent() {
		Boolean want = pendingWant;
		if (want == null || !Streamline.proxied()) {
			return;
		}

		pendingWant = null;
		send(want, pendingCount);
	}

	/**
	 * Says the game has begun closing: generation is switched off at the next present and stays off,
	 * which NVIDIA's checklist asks for before the window and the device are torn down.
	 */
	public static void closing() {
		closing = true;
		if (on) {
			pendingWant = false;
			pendingCount = generated;
		}
	}

	/**
	 * Switches generation off before the swapchain is rebuilt, and remembers that it did. Sent at
	 * once rather than after a present: the game rebuilds the swapchain at the head of a frame,
	 * before it acquires, which is the same safe moment {@link #afterPresent} waits for.
	 */
	public static void suspend() {
		if (suspended) {
			return;
		}

		suspended = true;
		pendingWant = null;
		if (on) {
			send(false, generated);
		}
	}

	/** Lets generation back on, which the next tagged frame does. */
	public static void resume() {
		suspended = false;
	}

	private static void send(boolean want, int count) {
		try {
			if (want && !reflexSet) {
				reflexSet = true;
				REFLEX.set(JAVA_INT, 32, REFLEX_LOW_LATENCY);
				int reflex = Streamline.reflexSetOptions(REFLEX);
				Vitrail.logger().info("Reflex set to low latency for frame generation, sl::Result {}",
						reflex);
			}

			OPTIONS.set(JAVA_INT, 32, want ? MODE_ON : MODE_OFF);
			OPTIONS.set(JAVA_INT, 36, count);
			OPTIONS.set(JAVA_INT, 40, 0);
			OPTIONS.set(JAVA_FLOAT, 116, 0.0F);
			int result = Streamline.dlssgSetOptions(VIEWPORT, OPTIONS);
			if (result != Streamline.OK) {
				failed = true;
				on = false;
				Vitrail.logger().error("slDLSSGSetOptions answered {}, so frame generation is off for "
						+ "this session", result);
				return;
			}

			on = want;
			generated = count;
			Vitrail.logger().info("DLSS Frame Generation {}{}", want ? "on, generating " : "off",
					want ? count + " for every rendered frame" : "");
			if (want) {
				readState();
				rendered = 0;
			}
		} catch (Throwable e) {
			failed = true;
			on = false;
			Vitrail.logger().error("Frame generation could not be switched, so it is off for this "
					+ "session", e);
		}
	}

	private static void readState() throws Throwable {
		int result = Streamline.dlssgGetState(VIEWPORT, STATE, MemorySegment.NULL);
		if (result != Streamline.OK) {
			lastState = "slDLSSGGetState answered " + result;
			return;
		}

		int status = STATE.get(JAVA_INT, 40);
		maxGenerated = STATE.get(JAVA_INT, 52);
		lastState = String.format(Locale.ROOT, "status %s, up to %d generated, minimum size %d, "
				+ "about %.0f MiB", describeStatus(status), maxGenerated, STATE.get(JAVA_INT, 44),
				STATE.get(JAVA_LONG, 32) / (1024.0 * 1024.0));
		Vitrail.logger().info("DLSS Frame Generation state: {}", lastState);
	}

	/**
	 * Every few seconds while generation is on, logs how many frames each rendered one became and
	 * the rates that follow. The game's own counter sees only the rendered frames, so this is the one
	 * line that shows generation working. {@code numFramesActuallyPresented} counts the frames the
	 * last present put on screen, the rendered one and those made after it, which measured as 2 at
	 * 2x. Read without options, which is the cheap form of the call.
	 */
	private static void count() {
		long now = System.nanoTime();
		if (rendered == 0) {
			countedSince = now;
		}

		if (++rendered < COUNT_EVERY) {
			return;
		}

		try {
			int result = Streamline.dlssgGetState(VIEWPORT, STATE, MemorySegment.NULL);
			if (result == Streamline.OK) {
				int perFrame = STATE.get(JAVA_INT, 48);
				double seconds = Math.max(1.0e-3, (now - countedSince) / 1.0e9);
				double renderedRate = (rendered - 1) / seconds;
				Vitrail.logger().info(String.format(Locale.ROOT, "DLSS Frame Generation: %d frames "
						+ "presented for each rendered one, %.0f rendered and about %.0f presented a "
						+ "second, status %s", perFrame, renderedRate, renderedRate * Math.max(1, perFrame),
						describeStatus(STATE.get(JAVA_INT, 40))));
			}
		} catch (Throwable e) {
			Vitrail.logger().warn("Could not read the frame generation state", e);
		}

		rendered = 0;
	}

	/** One line about what Streamline last said, for the log and the debug screen. */
	public static String describe() {
		return lastState;
	}

	private static String describeStatus(int status) {
		if (status == 0) {
			return "ok";
		}

		StringBuilder text = new StringBuilder();
		String[] names = {"resolution too low", "Reflex not detected", "HDR format not supported",
				"common constants invalid", "back buffer index not called"};
		for (int bit = 0; bit < names.length; bit++) {
			if ((status & (1 << bit)) != 0) {
				if (!text.isEmpty()) {
					text.append(", ");
				}

				text.append(names[bit]);
			}
		}

		return text.isEmpty() ? Integer.toHexString(status) : text.toString();
	}
}
