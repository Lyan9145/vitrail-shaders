package dev.vitrail.render.dlss;

import dev.vitrail.Vitrail;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.Locale;

import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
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

	/**
	 * Reflex's state, version 2: its 64 per frame reports from offset 40, 152 bytes apart, and their
	 * second halves from offset 9776, 48 bytes apart. Read off the SDK headers like every layout here.
	 */
	private static final MemorySegment REFLEX_STATE =
			Streamline.structure(ARENA, 12848, Streamline.REFLEX_STATE, 2);
	private static final int REPORTS = 64;
	private static final long REPORT = 40;
	private static final long REPORT_BYTES = 152;
	private static final long REPORT2 = 9776;
	private static final long REPORT2_BYTES = 48;

	/** Rendered frames between two looks at the count {@link DlssSettings.FrameGeneration#AUTO} runs. */
	private static final int AUTO_EVERY = 120;

	/** How much of the display's rate Auto has to reach before it stops adding frames. */
	private static final double AUTO_FILL = 0.95;

	/** The share of the rendered rate a step up has to keep for Auto to stay on it. */
	private static final double AUTO_KEEP = 0.85;

	/** How long Auto waits after stepping back before it tries the step up again. */
	private static final long AUTO_HOLD_NANOS = 30_000_000_000L;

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

	/** Auto's measure of the rendered rate, its last wish, and the frame of its next look. */
	private static long autoSince;
	private static int autoFrames;
	private static int autoCount = 1;
	private static boolean autoTrying;
	private static long autoHeldUntil;

	/** The rendered rate measured at each count, by the count, nought where none was measured. */
	private static final double[] autoRates = new double[6];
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

		int asked = DlssSettings.frameGeneration() == DlssSettings.FrameGeneration.AUTO
				? autoCount(want)
				: Math.max(1, DlssSettings.frameGeneration().generated());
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
				DlssSettings.Reflex mode = DlssSettings.reflex();
				REFLEX.set(JAVA_INT, 32, mode.mode());
				int reflex = Streamline.reflexSetOptions(REFLEX);
				Vitrail.logger().info("Reflex set to {} for frame generation, sl::Result {}",
						mode == DlssSettings.Reflex.BOOST ? "low latency with boost" : "low latency",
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
						+ "second, status %s%s", perFrame, renderedRate, renderedRate * Math.max(1, perFrame),
						describeStatus(STATE.get(JAVA_INT, 40)), latency()));
			}
		} catch (Throwable e) {
			Vitrail.logger().warn("Could not read the frame generation state", e);
		}

		rendered = 0;
	}

	/**
	 * The count {@link DlssSettings.FrameGeneration#AUTO} runs: as few generated frames as fill the
	 * display, but never one that costs more rendered frames than it is worth. It stands in for
	 * Dynamic Multi Frame Generation, which Direct3D 12 has and Vulkan does not.
	 * <p>
	 * <strong>It measures what a step costs rather than assuming it is free.</strong> On a card
	 * where generation runs on the shader cores, as on RTX 30 through MFG Unlocker, every frame made
	 * is paid for in rendered frames: measured at 2560x1600, 63 rendered a second at 2x, 49 at 3x,
	 * 44 at 4x and 35 at 5x, with Reflex's own latency rising from 37 ms to 52 ms. A rule that only
	 * asked whether the display was full climbed that whole ladder, since each step lowered the rate
	 * it was trying to fill. So the rendered rate is kept for each count it has run at; a step up is
	 * tried only while the display is not full, kept only if it lost less than {@link #AUTO_KEEP} of
	 * the rendered rate, and after a step back the step up is not tried again for
	 * {@link #AUTO_HOLD_NANOS}. A step down is taken whenever the count below is known to fill the
	 * display on its own.
	 */
	private static int autoCount(boolean want) {
		long now = System.nanoTime();
		if (!want) {
			autoFrames = 0;
			return autoCount;
		}

		if (autoFrames++ == 0) {
			autoSince = now;
			return autoCount;
		}

		if (autoFrames < AUTO_EVERY) {
			return autoCount;
		}

		double rate = (autoFrames - 1) / Math.max(1.0e-3, (now - autoSince) / 1.0e9);
		autoFrames = 0;
		int current = autoCount;
		// Averaged with what was measured at this count before, so one odd stretch does not decide.
		autoRates[current] = autoRates[current] == 0.0 ? rate : 0.5 * (autoRates[current] + rate);
		int refresh = displayRefresh();
		int ceiling = Math.min(autoRates.length - 1, maxGenerated > 0 ? maxGenerated : 3);
		double fill = AUTO_FILL * refresh;
		int next = current;

		if (autoTrying) {
			autoTrying = false;
			double below = autoRates[current - 1];
			if (below > 0.0 && autoRates[current] < AUTO_KEEP * below) {
				next = current - 1;
				autoHeldUntil = now + AUTO_HOLD_NANOS;
			}
		} else if (current > 1 && autoRates[current - 1] * current >= fill) {
			next = current - 1;
		} else if (autoRates[current] * (current + 1) < fill && current < ceiling
				&& now >= autoHeldUntil) {
			next = current + 1;
			autoTrying = true;
			autoRates[next] = 0.0;
		}

		if (next != current) {
			Vitrail.logger().info(String.format(Locale.ROOT, "Frame generation Auto: %.0f rendered a "
					+ "second at %dx for a %d Hz display, %s %dx", autoRates[current], current + 1,
					refresh, next > current ? "trying" : "back to", next + 1));
			autoCount = next;
		}

		return autoCount;
	}

	/** The refresh rate of the monitor the game is on, or of the primary one in a window. */
	private static int displayRefresh() {
		try {
			long window = Minecraft.getInstance().getWindow().handle();
			long monitor = GLFW.glfwGetWindowMonitor(window);
			if (monitor == 0L) {
				monitor = GLFW.glfwGetPrimaryMonitor();
			}

			GLFWVidMode mode = monitor == 0L ? null : GLFW.glfwGetVideoMode(monitor);
			if (mode != null && mode.refreshRate() > 0) {
				return mode.refreshRate();
			}
		} catch (RuntimeException e) {
			// Answered below.
		}

		return 60;
	}

	/**
	 * Reflex's own measure of the last frames it reported, as one clause for the counting line: from
	 * the start of the simulation to the end of the GPU's work and to the end of the present, and
	 * the copy to the display's adapter where the display hangs off another GPU, which is what a
	 * laptop in hybrid mode pays on every presented frame.
	 */
	private static String latency() {
		try {
			if (Streamline.reflexGetState(REFLEX_STATE) != Streamline.OK
					|| REFLEX_STATE.get(JAVA_BYTE, 33) == 0) {
				return ", no Reflex report";
			}

			double toGpu = 0.0;
			double toPresent = 0.0;
			double copy = 0.0;
			int counted = 0;
			for (int i = 0; i < REPORTS; i++) {
				long base = REPORT + i * REPORT_BYTES;
				long simStart = REFLEX_STATE.get(JAVA_LONG, base + 48);
				long presentEnd = REFLEX_STATE.get(JAVA_LONG, base + 88);
				long gpuEnd = REFLEX_STATE.get(JAVA_LONG, base + 136);
				if (simStart <= 0L || presentEnd <= simStart || gpuEnd <= simStart) {
					continue;
				}

				toGpu += gpuEnd - simStart;
				toPresent += presentEnd - simStart;
				copy += Integer.toUnsignedLong(
						REFLEX_STATE.get(JAVA_INT, REPORT2 + i * REPORT2_BYTES + 40));
				counted++;
			}

			if (counted == 0) {
				return ", Reflex reported no whole frame";
			}

			return String.format(Locale.ROOT, ", Reflex over %d frames: %.1f ms simulation to GPU "
					+ "done, %.1f ms to present, %.2f ms copying to the display's adapter", counted,
					toGpu / counted / 1000.0, toPresent / counted / 1000.0, copy / counted / 1000.0);
		} catch (Throwable e) {
			return ", Reflex unreadable";
		}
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
