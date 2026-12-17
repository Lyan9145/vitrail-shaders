package dev.vitrail.render.dlss;

import dev.vitrail.Vitrail;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;

/**
 * What the player asked of NVIDIA DLSS, kept in {@code vitrail/dlss.properties} beside the other
 * engine settings, and the two paths that only the file can say.
 * <p>
 * <strong>Two of these are read before the game has a window.</strong> Streamline has to be
 * initialised before the Vulkan instance exists, so whether it is loaded at all is decided from
 * this file at the moment the instance is created, and nothing chosen on the settings screen
 * afterwards can load it for the session that is already running. The upscaler and frame
 * generation can still be switched off live; switching them on in a session that started without
 * Streamline only takes effect at the next launch, and the tooltip says so.
 * <p>
 * The keys a player sets by hand:
 * <ul>
 * <li>{@code streamline.dir}, the folder holding {@code sl.interposer.dll} and the plugins and NGX
 * libraries beside it, which is {@code bin/x64} of NVIDIA's Streamline SDK. Without it,
 * {@code vitrail/streamline} under the game directory is tried, then the
 * {@code vitrail.streamline.dir} system property.</li>
 * <li>{@code preload}, an optional library loaded into the process before Streamline is, which is
 * how a frame generation unlocker that hooks Streamline's own start is put in place without being
 * renamed into the JDK's folder.</li>
 * <li>{@code hand.bias}, nought to one, how far DLSS is told to trust the current frame over its
 * history on the player's hand, one when it is not said. The hand's own animation, its sway behind
 * the camera and its swing, is in no matrix its motion can be rebuilt from, so its history is wrong
 * whenever it moves and shows as a ghost at a render scale under a hundred.</li>
 * <li>{@code framegeneration.holdhand}, {@code true} to have frame generation take the hand from the
 * rendered frame instead of interpolating it, off when it is not said.</li>
 * <li>{@code reflex}, {@code boost} or {@code on}, the Reflex mode frame generation runs under, Boost
 * when it is not said.</li>
 * <li>{@code jitter.sign.x} and {@code jitter.sign.y}, plus or minus one, for the convention the
 * sub-pixel offset is reported to DLSS in. Both default to plus: the offset reported is the
 * distance the image moved, in render pixels, along the stored image's own axes.</li>
 * </ul>
 */
public final class DlssSettings {

	private static final String FILE = "dlss.properties";

	private static final String UPSCALER = "upscaler";
	private static final String PRESET = "preset";
	private static final String FRAME_GENERATION = "framegeneration";
	private static final String STREAMLINE_DIR = "streamline.dir";
	private static final String PRELOAD = "preload";
	private static final String JITTER_SIGN_X = "jitter.sign.x";
	private static final String JITTER_SIGN_Y = "jitter.sign.y";
	private static final String REFLEX = "reflex";
	private static final String HAND_BIAS = "hand.bias";
	private static final String HOLD_HAND = "framegeneration.holdhand";

	/** Which pass brings a world drawn small back to the window's size. */
	public enum Upscaler {
		FSR,
		DLSS
	}

	/**
	 * The DLSS model, as {@code sl::DLSSPreset} numbers it. The first is the driver's own choice per
	 * mode, and the four after it are the transformer presets the SDK still recommends.
	 */
	public enum Preset {
		DEFAULT(0),
		J(10),
		K(11),
		L(12),
		M(13);

		private final int value;

		Preset(int value) {
			this.value = value;
		}

		/** What {@code sl::DLSSOptions} is handed for every mode. */
		int nativeValue() {
			return this.value;
		}
	}

	/**
	 * How many frames are presented for each one rendered, none generated at all, or as many as it
	 * takes to fill the display and no more.
	 */
	public enum FrameGeneration {
		OFF(0),
		AUTO(-1),
		X2(1),
		X3(2),
		X4(3);

		private final int generated;

		FrameGeneration(int generated) {
			this.generated = generated;
		}

		/**
		 * What {@code sl::DLSSGOptions::numFramesToGenerate} is set to, nought when off and minus one
		 * for {@link #AUTO}, whose count is decided while it runs.
		 */
		public int generated() {
			return this.generated;
		}
	}

	/**
	 * The Reflex mode frame generation runs under. Boost keeps the GPU's clocks up while Reflex keeps
	 * its queue short, which matters on a laptop, whose clocks otherwise fall as soon as the queue
	 * empties.
	 */
	public enum Reflex {
		ON(1),
		BOOST(2);

		private final int mode;

		Reflex(int mode) {
			this.mode = mode;
		}

		/** {@code sl::ReflexMode}. */
		int mode() {
			return this.mode;
		}
	}

	public static final Upscaler DEFAULT_UPSCALER = Upscaler.FSR;
	public static final Preset DEFAULT_PRESET = Preset.DEFAULT;
	public static final FrameGeneration DEFAULT_FRAME_GENERATION = FrameGeneration.OFF;

	private static volatile Upscaler upscaler;
	private static volatile Preset preset;
	private static volatile FrameGeneration frameGeneration;
	private static volatile String streamlineDir;
	private static volatile String preload;
	private static volatile float jitterSignX = 1.0F;
	private static volatile float jitterSignY = 1.0F;
	private static volatile Reflex reflex = Reflex.BOOST;
	private static volatile float handBias = 1.0F;
	private static volatile boolean holdHand;
	private static volatile boolean read;

	private DlssSettings() {
	}

	public static Upscaler upscaler() {
		ensureRead();
		return upscaler;
	}

	public static Preset preset() {
		ensureRead();
		return preset;
	}

	public static FrameGeneration frameGeneration() {
		ensureRead();
		return frameGeneration;
	}

	static String streamlineDir() {
		ensureRead();
		return streamlineDir;
	}

	static String preload() {
		ensureRead();
		return preload;
	}

	static float jitterSignX() {
		ensureRead();
		return jitterSignX;
	}

	static float jitterSignY() {
		ensureRead();
		return jitterSignY;
	}

	static Reflex reflex() {
		ensureRead();
		return reflex;
	}

	/** How far DLSS is told to trust the current frame over its history on the hand, 0 to 1. */
	public static float handBias() {
		ensureRead();
		return handBias;
	}

	/** Whether frame generation takes the hand from the rendered frame rather than interpolating it. */
	public static boolean holdHand() {
		ensureRead();
		return holdHand;
	}

	public static void setUpscaler(Upscaler asked) {
		ensureRead();
		upscaler = asked;
		write();
	}

	public static void setPreset(Preset asked) {
		ensureRead();
		preset = asked;
		write();
	}

	public static void setFrameGeneration(FrameGeneration asked) {
		ensureRead();
		frameGeneration = asked;
		write();
	}

	/**
	 * Whether this file asks for anything Streamline provides, which is the question asked once, at
	 * the creation of the Vulkan instance, to decide whether Streamline is loaded at all.
	 */
	static boolean asksForStreamline() {
		ensureRead();
		return upscaler == Upscaler.DLSS || frameGeneration != FrameGeneration.OFF;
	}

	private static void ensureRead() {
		if (read) {
			return;
		}

		readLocked();
	}

	private static synchronized void readLocked() {
		if (read) {
			return;
		}

		Properties properties = new Properties();
		Path file = file();
		if (file != null && Files.isRegularFile(file)) {
			try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				properties.load(reader);
			} catch (IOException | RuntimeException e) {
				Vitrail.logger().warn("Could not read {}, DLSS settings stand at their defaults", file, e);
			}
		}

		upscaler = parse(Upscaler.class, properties.getProperty(UPSCALER), DEFAULT_UPSCALER);
		preset = parse(Preset.class, properties.getProperty(PRESET), DEFAULT_PRESET);
		frameGeneration = parse(FrameGeneration.class, properties.getProperty(FRAME_GENERATION),
				DEFAULT_FRAME_GENERATION);
		streamlineDir = blankToNull(properties.getProperty(STREAMLINE_DIR));
		preload = blankToNull(properties.getProperty(PRELOAD));
		jitterSignX = sign(properties.getProperty(JITTER_SIGN_X));
		jitterSignY = sign(properties.getProperty(JITTER_SIGN_Y));
		reflex = parse(Reflex.class, properties.getProperty(REFLEX), Reflex.BOOST);
		handBias = fraction(properties.getProperty(HAND_BIAS), 1.0F);
		holdHand = Boolean.parseBoolean(properties.getProperty(HOLD_HAND, "false").trim());
		read = true;
	}

	private static synchronized void write() {
		Path file = file();
		if (file == null) {
			return;
		}

		Properties properties = new Properties();
		properties.setProperty(UPSCALER, upscaler.name().toLowerCase(Locale.ROOT));
		properties.setProperty(PRESET, preset.name().toLowerCase(Locale.ROOT));
		properties.setProperty(FRAME_GENERATION, frameGeneration.name().toLowerCase(Locale.ROOT));
		if (streamlineDir != null) {
			properties.setProperty(STREAMLINE_DIR, streamlineDir);
		}

		if (preload != null) {
			properties.setProperty(PRELOAD, preload);
		}

		if (jitterSignX < 0.0F) {
			properties.setProperty(JITTER_SIGN_X, "-1");
		}

		if (jitterSignY < 0.0F) {
			properties.setProperty(JITTER_SIGN_Y, "-1");
		}

		if (reflex != Reflex.BOOST) {
			properties.setProperty(REFLEX, reflex.name().toLowerCase(Locale.ROOT));
		}

		if (handBias != 1.0F) {
			properties.setProperty(HAND_BIAS, Float.toString(handBias));
		}

		if (holdHand) {
			properties.setProperty(HOLD_HAND, "true");
		}

		try {
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				properties.store(writer, "Vitrail NVIDIA DLSS settings");
			}
		} catch (IOException | RuntimeException e) {
			// Kept live anyway: a value that cannot be stored is still the one asked for.
			Vitrail.logger().warn("Could not store {}, the DLSS settings hold for this session only",
					file, e);
		}
	}

	/**
	 * The file, or null where there is no game directory to put it in. Asked of the platform, which
	 * the loaders install before the game is constructed, so it is there at instance creation; the
	 * working directory stands in for it if it is not, which is the game directory for both the
	 * launcher and a development client.
	 */
	static Path file() {
		return gameDirectory().resolve("vitrail").resolve(FILE);
	}

	static Path gameDirectory() {
		try {
			return Vitrail.platform().gameDirectory();
		} catch (RuntimeException notYet) {
			return Path.of("").toAbsolutePath();
		}
	}

	private static <E extends Enum<E>> E parse(Class<E> type, String value, E fallback) {
		if (value == null) {
			return fallback;
		}

		try {
			return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			return fallback;
		}
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.trim();
	}

	private static float fraction(String value, float fallback) {
		if (value == null) {
			return fallback;
		}

		try {
			return Math.clamp(Float.parseFloat(value.trim()), 0.0F, 1.0F);
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static float sign(String value) {
		return value != null && value.trim().startsWith("-") ? -1.0F : 1.0F;
	}
}
