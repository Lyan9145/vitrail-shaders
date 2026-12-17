package dev.vitrail.render.dlss;

import dev.vitrail.Vitrail;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_CHAR;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

/**
 * NVIDIA Streamline, reached through the Java foreign function interface: {@code sl.interposer.dll}
 * is loaded from a folder the player names and called directly, with no native code of this mod's
 * own in between.
 * <p>
 * <strong>The integration is Streamline's "manual hooking" mode with its creation proxies.</strong>
 * The game owns the Vulkan instance, the device and the swapchain. The calls Streamline needs to
 * see are handed to the interposer's exports instead of LWJGL's at the call sites the game makes
 * them from, which is what the mixins under {@code dev.vitrail.mixin.game} do, and every other
 * Vulkan call stays on LWJGL's dispatch. The two creation proxies are what make this tractable:
 * Streamline adds every instance and device extension, feature and queue DLSS and DLSS Frame
 * Generation need itself, and registers the handles it created, so {@code slSetVulkanInfo} is never
 * called (ProgrammingGuideManualHooking.md, sections 4.2 and 5.2).
 * <p>
 * <strong>The routing is all or nothing.</strong> Streamline keys its state off the instance its
 * proxy created, and builds the device's dispatch from what its own enumeration recorded, so a call
 * that bypasses it after the instance went through it reaches null entries in its tables. Every
 * routed call site therefore asks {@link #proxied()}, and one that fails reports
 * {@link #chainBroken}, after which every site goes back to the game's own call for the rest of the
 * session and DLSS is reported unavailable.
 * <p>
 * <strong>The layouts are read off the SDK 2.14.16 headers, not worked out.</strong> Every offset
 * below was printed by a program compiled against {@code sl.h}, {@code sl_consts.h},
 * {@code sl_dlss.h}, {@code sl_dlss_g.h}, {@code sl_reflex.h} and {@code sl_pcl.h} with the x64
 * Windows ABI, and the structure versions are the headers' own: {@code Constants} 2,
 * {@code DLSSOptions} 3, {@code DLSSGOptions} 5, {@code DLSSGState} 4, the rest 1. Every Streamline
 * structure opens on the same 32 byte header: the next pointer at 0, the type GUID at 8 and the
 * version at 24. A newer interposer accepts these versions; an older one refuses the SDK version
 * {@code slInit} is handed, and says so in the log.
 * <p>
 * Nothing here is loaded unless {@code vitrail/dlss.properties} asks for DLSS or for frame
 * generation, so a player who never touches either runs the game's Vulkan exactly as it was.
 */
@SuppressWarnings("restricted")
public final class Streamline {

	static final int FEATURE_DLSS = 0;
	static final int FEATURE_REFLEX = 3;
	static final int FEATURE_PCL = 4;
	static final int FEATURE_DLSS_G = 1000;

	static final int OK = 0;

	public static final int PCL_SIMULATION_START = 0;
	public static final int PCL_SIMULATION_END = 1;
	public static final int PCL_RENDER_SUBMIT_START = 2;
	public static final int PCL_RENDER_SUBMIT_END = 3;
	public static final int PCL_PRESENT_START = 4;
	public static final int PCL_PRESENT_END = 5;

	/** {@code sl::kSDKVersion} of 2.14.16: major 48, minor 32, patch 16, then the magic. */
	private static final long SDK_VERSION = (2L << 48) | (14L << 32) | (16L << 16) | 0xfedcL;

	private static final long FLAG_DISABLE_CL_STATE_TRACKING = 1L;
	private static final long FLAG_DISABLE_DEBUG_TEXT = 1L << 1;
	private static final long FLAG_USE_MANUAL_HOOKING = 1L << 2;
	private static final long FLAG_FRAME_BASED_TAGGING = 1L << 7;

	private static final int RENDER_API_D3D12 = 1;
	private static final int RENDER_API_VULKAN = 2;
	private static final int LOG_LEVEL_DEFAULT = 1;

	/** {@code VK_STRUCTURE_TYPE_WIN32_SURFACE_CREATE_INFO_KHR}. */
	private static final int WIN32_SURFACE_CREATE_INFO = 1000009000;

	/** A project id of this mod's own, which Streamline asks for in place of an NVIDIA application id. */
	private static final String PROJECT_ID = "6b1f3c52-9a0e-4d7b-8f21-3c5d7e9a0b14";

	// The structure types, each the GUID its header declares.
	static final Guid PREFERENCES = new Guid(0x1ca10965, 0xbf8e, 0x432b, 0x8d, 0xa1, 0x67, 0x16, 0xd8, 0x79, 0xfb, 0x14);
	static final Guid ADAPTER_INFO = new Guid(0x0677315f, 0xa746, 0x4492, 0x9f, 0x42, 0xcb, 0x61, 0x42, 0xc9, 0xc3, 0xd4);
	static final Guid VIEWPORT = new Guid(0x171b6435, 0x9b3c, 0x4fc8, 0x99, 0x94, 0xfb, 0xe5, 0x25, 0x69, 0xaa, 0xa4);
	static final Guid CONSTANTS = new Guid(0xdcd35ad7, 0x4e4a, 0x4bad, 0xa9, 0x0c, 0xe0, 0xc4, 0x9e, 0xb2, 0x3a, 0xfe);
	static final Guid RESOURCE = new Guid(0x3a9d70cf, 0x2418, 0x4b72, 0x83, 0x91, 0x13, 0xf8, 0x72, 0x1c, 0x72, 0x61);
	static final Guid RESOURCE_TAG = new Guid(0x4c6a5aad, 0xb445, 0x496c, 0x87, 0xff, 0x1a, 0xf3, 0x84, 0x5b, 0xe6, 0x53);
	static final Guid DLSS_OPTIONS = new Guid(0x6ac826e4, 0x4c61, 0x4101, 0xa9, 0x2d, 0x63, 0x8d, 0x42, 0x10, 0x57, 0xb8);
	static final Guid DLSS_OPTIMAL = new Guid(0xef1d0957, 0xfd58, 0x4df7, 0xb5, 0x04, 0x8b, 0x69, 0xd8, 0xaa, 0x6b, 0x76);
	static final Guid DLSSG_OPTIONS = new Guid(0xfac5f1cb, 0x2dfd, 0x4f36, 0xa1, 0xe6, 0x3a, 0x9e, 0x86, 0x52, 0x56, 0xc5);
	static final Guid DLSSG_STATE = new Guid(0xcc8ac8e1, 0xa179, 0x44f5, 0x97, 0xfa, 0xe7, 0x41, 0x12, 0xf9, 0xbc, 0x61);
	static final Guid REFLEX_OPTIONS = new Guid(0xf03af81a, 0x6d0b, 0x4902, 0xa6, 0x51, 0xc4, 0x96, 0x5e, 0x21, 0x54, 0x34);
	static final Guid REFLEX_STATE = new Guid(0xf0bb5985, 0xdaf9, 0x4728, 0xb2, 0xfd, 0xae, 0x80, 0xa2, 0xbd, 0x79, 0x89);

	/** A structure type: the three leading fields and the eight trailing bytes of a GUID. */
	record Guid(int data1, int data2, int data3, int b0, int b1, int b2, int b3, int b4, int b5,
			int b6, int b7) {

		void write(MemorySegment segment) {
			segment.set(JAVA_INT, 8, this.data1);
			segment.set(JAVA_SHORT, 12, (short) this.data2);
			segment.set(JAVA_SHORT, 14, (short) this.data3);
			int[] tail = {this.b0, this.b1, this.b2, this.b3, this.b4, this.b5, this.b6, this.b7};
			for (int i = 0; i < tail.length; i++) {
				segment.set(JAVA_BYTE, 16 + i, (byte) tail[i]);
			}
		}
	}

	private enum State {
		UNTRIED,
		ACTIVE,
		FAILED
	}

	private static volatile State state = State.UNTRIED;
	private static volatile boolean proxied;
	private static volatile boolean dxgiPreferred;
	private static volatile boolean d3d12Mode;
	private static volatile String status = "Streamline was not loaded";

	private static volatile boolean dlssSupported;
	private static volatile boolean dlssgSupported;
	private static volatile boolean reflexSupported;
	private static volatile boolean pclSupported;

	private static MethodHandle slInit;
	private static MethodHandle slIsFeatureSupported;
	private static MethodHandle slGetFeatureFunction;
	private static MethodHandle slGetNewFrameToken;
	private static MethodHandle slSetConstants;
	private static MethodHandle slSetTagForFrame;
	private static MethodHandle slEvaluateFeature;
	private static MethodHandle slSetD3DDevice;
	private static MethodHandle slUpgradeInterface;

	private static MethodHandle vkCreateInstance;
	private static MethodHandle vkEnumeratePhysicalDevices;
	private static MethodHandle vkCreateDevice;
	private static MethodHandle vkCreateWin32SurfaceKHR;
	private static MethodHandle vkDestroySurfaceKHR;
	private static MethodHandle vkCreateSwapchainKHR;
	private static MethodHandle vkGetSwapchainImagesKHR;
	private static MethodHandle vkAcquireNextImageKHR;
	private static MethodHandle vkQueuePresentKHR;
	private static MethodHandle vkDestroySwapchainKHR;

	private static MethodHandle getModuleHandle;

	// Feature functions, resolved the first time each is asked for, which has to be after the device
	// exists: slGetFeatureFunction refuses before that.
	private static MethodHandle dlssSetOptions;
	private static MethodHandle dlssGetOptimalSettings;
	private static MethodHandle dlssgSetOptions;
	private static MethodHandle dlssgGetState;
	private static MethodHandle reflexSetOptions;
	private static MethodHandle reflexSleep;
	private static MethodHandle reflexGetState;
	private static MethodHandle pclSetMarker;

	/** The one frame token of the frame being built, minted at its head, or nought. */
	private static volatile long frameToken;
	private static final MemorySegment FRAME_TOKEN_OUT = Arena.global().allocate(ADDRESS);
	private static final MemorySegment REFLEX_OPTIONS_BUF =
			structure(Arena.global(), 48, REFLEX_OPTIONS, 1);
	private static boolean reflexConfigured;
	private static boolean markerFailed;

	private Streamline() {
	}

	/** Whether {@code slInit} succeeded, whatever happened to the Vulkan chain after it. */
	public static boolean active() {
		return state == State.ACTIVE;
	}

	/**
	 * Whether the game's Vulkan instance or D3D12 DXGI surface is routed through Streamline and
	 * every routed call since went through it. The question every routed call site asks before it
	 * routes.
	 */
	public static boolean proxied() {
		return state == State.ACTIVE && proxied;
	}

	/**
	 * Whether the game's Vulkan calls (not D3D12 DXGI) are routed through Streamline.
	 */
	public static boolean vulkanProxied() {
		return proxied() && !d3d12Mode;
	}

	/**
	 * Whether Streamline is running on the DXGI D3D12 surface rather than on a Vulkan swapchain.
	 */
	public static boolean d3d12() {
		return state == State.ACTIVE && d3d12Mode && proxied;
	}

	/**
	 * Records whether the game is configured to present through Minecraft 26.4's DXGI D3D12 surface.
	 * Called before the Vulkan instance is created so Streamline waits for the D3D12 surface instead
	 * of initialising in Vulkan mode.
	 */
	public static void preferDxgi(boolean prefer) {
		dxgiPreferred = prefer;
	}

	/** Whether Streamline has been told to wait for the DXGI D3D12 surface instead of Vulkan. */
	public static boolean dxgiPreferred() {
		return dxgiPreferred;
	}

	/** Whether DLSS Super Resolution can run this session. */
	public static boolean dlssAvailable() {
		return proxied() && dlssSupported;
	}

	/**
	 * Whether DLSS Frame Generation can run this session, as Streamline answered for this adapter.
	 * An unlocker that makes an older card answer yes does it through this same question.
	 */
	public static boolean frameGenerationAvailable() {
		return proxied() && dlssgSupported && reflexSupported;
	}

	/** One line for the log and the debug screen. */
	public static String status() {
		return status;
	}

	/**
	 * Reports that a routed call could not go through Streamline, which sends every routed call back
	 * to the game's own for the rest of the session.
	 */
	public static void chainBroken(String why, Throwable cause) {
		if (proxied) {
			proxied = false;
			status = status + "; routing stopped: " + why;
			Vitrail.logger().error("Streamline stopped routing Vulkan after {}, so DLSS is off for "
					+ "the rest of this session", why, cause);
		}
	}

	/**
	 * Loads Streamline if the settings ask for it, once, and answers whether it is up. Called where
	 * the game is about to create its Vulkan instance, which is the last moment {@code slInit} may
	 * run: Streamline has to be initialised before any Vulkan object exists.
	 */
	public static synchronized boolean prepareForInstance() {
		if (dxgiPreferred) {
			return false;
		}

		return init(RENDER_API_VULKAN);
	}

	/**
	 * Loads Streamline in Direct3D 12 mode for Minecraft 26.4's DXGI present surface, before the
	 * surface creates its DXGI factory and D3D12 device.
	 */
	public static synchronized boolean prepareForD3D12() {
		return init(RENDER_API_D3D12);
	}

	private static boolean init(int renderApi) {
		if (state != State.UNTRIED) {
			return state == State.ACTIVE && (renderApi == RENDER_API_D3D12) == d3d12Mode;
		}

		if (!DlssSettings.asksForStreamline()) {
			state = State.FAILED;
			status = "Streamline not loaded: neither DLSS nor frame generation is selected";
			return false;
		}

		if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
			return fail("Streamline is Windows only", null);
		}

		Path directory = locate();
		if (directory == null) {
			return fail("sl.interposer.dll was not found: set streamline.dir in "
					+ DlssSettings.file() + " to the bin/x64 folder of NVIDIA's Streamline SDK", null);
		}

		try {
			preload();
			Arena arena = Arena.global();
			Linker linker = Linker.nativeLinker();
			SymbolLookup interposer = SymbolLookup.libraryLookup(directory.resolve("sl.interposer.dll"),
					arena);
			SymbolLookup kernel = SymbolLookup.libraryLookup("kernel32", arena);

			slInit = handle(linker, interposer, "slInit", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG));
			slIsFeatureSupported = handle(linker, interposer, "slIsFeatureSupported",
					FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS));
			slGetFeatureFunction = handle(linker, interposer, "slGetFeatureFunction",
					FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS));
			slGetNewFrameToken = handle(linker, interposer, "slGetNewFrameToken",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
			slSetConstants = handle(linker, interposer, "slSetConstants",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
			slSetTagForFrame = handle(linker, interposer, "slSetTagForFrame",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS));
			slEvaluateFeature = handle(linker, interposer, "slEvaluateFeature",
					FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS));
			slSetD3DDevice = handle(linker, interposer, "slSetD3DDevice",
					FunctionDescriptor.of(JAVA_INT, ADDRESS));
			slUpgradeInterface = handle(linker, interposer, "slUpgradeInterface",
					FunctionDescriptor.of(JAVA_INT, ADDRESS));

			vkCreateInstance = handle(linker, interposer, "vkCreateInstance",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
			vkEnumeratePhysicalDevices = handle(linker, interposer, "vkEnumeratePhysicalDevices",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
			vkCreateDevice = handle(linker, interposer, "vkCreateDevice",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
			vkCreateWin32SurfaceKHR = handle(linker, interposer, "vkCreateWin32SurfaceKHR",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
			vkDestroySurfaceKHR = handle(linker, interposer, "vkDestroySurfaceKHR",
					FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, ADDRESS));
			vkCreateSwapchainKHR = handle(linker, interposer, "vkCreateSwapchainKHR",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
			vkGetSwapchainImagesKHR = handle(linker, interposer, "vkGetSwapchainImagesKHR",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS));
			vkAcquireNextImageKHR = handle(linker, interposer, "vkAcquireNextImageKHR",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG,
							ADDRESS));
			vkQueuePresentKHR = handle(linker, interposer, "vkQueuePresentKHR",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
			vkDestroySwapchainKHR = handle(linker, interposer, "vkDestroySwapchainKHR",
					FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, ADDRESS));

			getModuleHandle = handle(linker, kernel, "GetModuleHandleW",
					FunctionDescriptor.of(ADDRESS, ADDRESS));

			MemorySegment preferences = preferences(arena, directory, renderApi);
			int result = (int) slInit.invokeExact(preferences, SDK_VERSION);
			if (result != OK) {
				return fail("slInit answered " + result + " (sl_result.h)", null);
			}

			d3d12Mode = renderApi == RENDER_API_D3D12;
			state = State.ACTIVE;
			status = "Streamline 2.14 (" + (d3d12Mode ? "DXGI D3D12" : "Vulkan") + ") loaded from "
					+ directory;
			Vitrail.logger().info("{}", status);

			return true;
		} catch (Throwable e) {
			return fail("Streamline could not be loaded from " + directory, e);
		}
	}

	private static boolean fail(String why, Throwable cause) {
		state = State.FAILED;
		status = why;
		if (cause == null) {
			Vitrail.logger().warn("{}; the game's Vulkan runs as it always does and DLSS is off", why);
		} else {
			Vitrail.logger().error("{}; the game's Vulkan runs as it always does and DLSS is off", why,
					cause);
		}

		return false;
	}

	/**
	 * Loads the library {@code preload} names, before Streamline, so that whatever it hooks is in
	 * place when Streamline starts. A failure here is said and does not stop Streamline loading.
	 */
	private static void preload() {
		String asked = DlssSettings.preload();
		if (asked == null) {
			return;
		}

		Path library = Path.of(asked);
		if (!library.isAbsolute()) {
			library = DlssSettings.gameDirectory().resolve(library);
		}

		try {
			SymbolLookup.libraryLookup(library, Arena.global());
			Vitrail.logger().info("Loaded {} ahead of Streamline, as dlss.properties asks", library);
		} catch (RuntimeException e) {
			Vitrail.logger().error("Could not load {} ahead of Streamline", library, e);
		}
	}

	private static Path locate() {
		String asked = DlssSettings.streamlineDir();
		if (asked != null) {
			Path folder = Path.of(asked);
			if (!folder.isAbsolute()) {
				folder = DlssSettings.gameDirectory().resolve(folder);
			}

			return Files.isRegularFile(folder.resolve("sl.interposer.dll")) ? folder : null;
		}

		Path beside = DlssSettings.gameDirectory().resolve("vitrail").resolve("streamline");
		if (Files.isRegularFile(beside.resolve("sl.interposer.dll"))) {
			return beside;
		}

		String property = System.getProperty("vitrail.streamline.dir");
		if (property != null && Files.isRegularFile(Path.of(property).resolve("sl.interposer.dll"))) {
			return Path.of(property);
		}

		return null;
	}

	private static MethodHandle handle(Linker linker, SymbolLookup library, String name,
			FunctionDescriptor descriptor) {
		MemorySegment symbol = library.find(name).orElseThrow(
				() -> new IllegalStateException("The library exports no " + name));

		return linker.downcallHandle(symbol, descriptor);
	}

	private static MemorySegment preferences(Arena arena, Path directory, int renderApi)
			throws ReflectiveOperationException {
		MethodHandle log = MethodHandles.lookup().findStatic(Streamline.class, "log",
				MethodType.methodType(void.class, int.class, MemorySegment.class));
		MemorySegment logStub = Linker.nativeLinker().upcallStub(log,
				FunctionDescriptor.ofVoid(JAVA_INT, ADDRESS), arena);

		MemorySegment paths = arena.allocate(ADDRESS);
		paths.set(ADDRESS, 0, wide(arena, directory.toAbsolutePath().toString()));

		boolean wantFg = DlssSettings.frameGeneration() != DlssSettings.FrameGeneration.OFF;
		int[] wanted = wantFg
				? new int[] {FEATURE_DLSS, FEATURE_REFLEX, FEATURE_PCL, FEATURE_DLSS_G}
				: new int[] {FEATURE_DLSS, FEATURE_REFLEX, FEATURE_PCL};
		MemorySegment features = arena.allocate(JAVA_INT, wanted.length);
		for (int i = 0; i < wanted.length; i++) {
			features.setAtIndex(JAVA_INT, i, wanted[i]);
		}

		MemorySegment preferences = structure(arena, 144, PREFERENCES, 1);
		preferences.set(JAVA_BYTE, 32, (byte) 0);
		preferences.set(JAVA_INT, 36, LOG_LEVEL_DEFAULT);
		preferences.set(ADDRESS, 40, paths);
		preferences.set(JAVA_INT, 48, 1);
		preferences.set(ADDRESS, 56, MemorySegment.NULL);
		preferences.set(ADDRESS, 80, logStub);
		preferences.set(JAVA_LONG, 88, FLAG_DISABLE_CL_STATE_TRACKING | FLAG_DISABLE_DEBUG_TEXT
				| FLAG_USE_MANUAL_HOOKING | FLAG_FRAME_BASED_TAGGING);
		preferences.set(ADDRESS, 96, features);
		preferences.set(JAVA_INT, 104, wanted.length);
		preferences.set(JAVA_INT, 108, 0);
		preferences.set(JAVA_INT, 112, 0);
		preferences.set(ADDRESS, 120, arena.allocateFrom("Minecraft Java Edition with Vitrail"));
		preferences.set(ADDRESS, 128, arena.allocateFrom(PROJECT_ID));
		preferences.set(JAVA_INT, 136, renderApi);

		return preferences;
	}

	/** Streamline's log callback. An exception escaping an upcall ends the process, so none does. */
	@SuppressWarnings("unused")
	private static void log(int type, MemorySegment message) {
		try {
			String text = message.reinterpret(Long.MAX_VALUE).getString(0).strip();
			switch (type) {
				case 1 -> Vitrail.logger().warn("[Streamline] {}", text);
				case 2 -> Vitrail.logger().error("[Streamline] {}", text);
				default -> Vitrail.logger().info("[Streamline] {}", text);
			}
		} catch (Throwable ignored) {
			// Nothing may leave an upcall.
		}
	}

	private static MemorySegment wide(Arena arena, String text) {
		MemorySegment segment = arena.allocate(JAVA_CHAR, text.length() + 1L);
		for (int i = 0; i < text.length(); i++) {
			segment.setAtIndex(JAVA_CHAR, i, text.charAt(i));
		}

		segment.setAtIndex(JAVA_CHAR, text.length(), '\0');

		return segment;
	}

	/** A zeroed structure with its header written. */
	static MemorySegment structure(Arena arena, long size, Guid type, long version) {
		MemorySegment segment = arena.allocate(size, 8);
		header(segment, type, version);

		return segment;
	}

	static void header(MemorySegment segment, Guid type, long version) {
		segment.set(ADDRESS, 0, MemorySegment.NULL);
		type.write(segment);
		segment.set(JAVA_LONG, 24, version);
	}

	private static MemorySegment address(long value) {
		return value == 0L ? MemorySegment.NULL : MemorySegment.ofAddress(value);
	}

	// The creation proxies, each called with the raw addresses LWJGL holds.

	public static int createInstance(long createInfo, long allocator, long instance) throws Throwable {
		int result = (int) vkCreateInstance.invokeExact(address(createInfo), address(allocator),
				address(instance));
		if (result == 0) {
			proxied = true;
		}

		return result;
	}

	public static int enumeratePhysicalDevices(long instance, long count, long devices)
			throws Throwable {
		return (int) vkEnumeratePhysicalDevices.invokeExact(address(instance), address(count),
				address(devices));
	}

	public static int createDevice(long physicalDevice, long createInfo, long allocator, long device)
			throws Throwable {
		int result = (int) vkCreateDevice.invokeExact(address(physicalDevice), address(createInfo),
				address(allocator), address(device));
		if (result == 0) {
			querySupport(physicalDevice);
		}

		return result;
	}

	/**
	 * Creates the window's surface through Streamline from its HWND, where the game would have asked
	 * GLFW. Streamline's own wrapper records which window the surface belongs to, which frame
	 * generation reads, and GLFW's call would have gone around it.
	 */
	public static int createWin32Surface(long instance, long hwnd, long allocator, long surface)
			throws Throwable {
		try (Arena arena = Arena.ofConfined()) {
			MemorySegment module = (MemorySegment) getModuleHandle.invokeExact(MemorySegment.NULL);
			MemorySegment info = arena.allocate(40, 8);
			info.set(JAVA_INT, 0, WIN32_SURFACE_CREATE_INFO);
			info.set(ADDRESS, 8, MemorySegment.NULL);
			info.set(JAVA_INT, 16, 0);
			info.set(ADDRESS, 24, module);
			info.set(ADDRESS, 32, address(hwnd));

			return (int) vkCreateWin32SurfaceKHR.invokeExact(address(instance), info,
					address(allocator), address(surface));
		}
	}

	public static void destroySurface(long instance, long surface, long allocator) throws Throwable {
		vkDestroySurfaceKHR.invokeExact(address(instance), surface, address(allocator));
	}

	public static int createSwapchain(long device, long createInfo, long allocator, long swapchain)
			throws Throwable {
		return (int) vkCreateSwapchainKHR.invokeExact(address(device), address(createInfo),
				address(allocator), address(swapchain));
	}

	public static int getSwapchainImages(long device, long swapchain, long count, long images)
			throws Throwable {
		return (int) vkGetSwapchainImagesKHR.invokeExact(address(device), swapchain, address(count),
				address(images));
	}

	public static int acquireNextImage(long device, long swapchain, long timeout, long semaphore,
			long fence, long index) throws Throwable {
		return (int) vkAcquireNextImageKHR.invokeExact(address(device), swapchain, timeout, semaphore,
				fence, address(index));
	}

	public static int queuePresent(long queue, long presentInfo) throws Throwable {
		return (int) vkQueuePresentKHR.invokeExact(address(queue), address(presentInfo));
	}

	public static void destroySwapchain(long device, long swapchain, long allocator) throws Throwable {
		vkDestroySwapchainKHR.invokeExact(address(device), swapchain, address(allocator));
	}

	/**
	 * Hands the D3D12 device created by Minecraft 26.4's DXGI surface to Streamline and queries
	 * adapter feature support by LUID.
	 */
	public static synchronized boolean setD3D12Device(long devicePtr, long adapterLuid) {
		if (state != State.ACTIVE || !d3d12Mode || devicePtr == 0L) {
			return false;
		}

		try {
			int result = (int) slSetD3DDevice.invokeExact(address(devicePtr));
			if (result != OK) {
				chainBroken("slSetD3DDevice answered " + result, null);
				return false;
			}

			proxied = true;
			querySupportLuid(adapterLuid);
			return true;
		} catch (Throwable e) {
			chainBroken("slSetD3DDevice threw", e);
			return false;
		}
	}

	/**
	 * Upgrades a native D3D12 or DXGI COM interface to a Streamline proxy through
	 * {@code slUpgradeInterface}, returning the new proxy address or {@code 0L} on failure.
	 */
	public static long upgradeInterface(long nativePtr) {
		if (!d3d12() || nativePtr == 0L) {
			return 0L;
		}

		try (Arena arena = Arena.ofConfined()) {
			MemorySegment slot = arena.allocate(ADDRESS);
			slot.set(JAVA_LONG, 0, nativePtr);
			int result = (int) slUpgradeInterface.invokeExact(slot);
			if (result != OK) {
				chainBroken("slUpgradeInterface answered " + result, null);
				return 0L;
			}

			return slot.get(JAVA_LONG, 0);
		} catch (Throwable e) {
			chainBroken("slUpgradeInterface threw", e);
			return 0L;
		}
	}

	/** Asks Streamline what runs on the adapter the device was just created on, and says it. */
	private static void querySupport(long physicalDevice) {
		try (Arena arena = Arena.ofConfined()) {
			MemorySegment adapter = structure(arena, 56, ADAPTER_INFO, 1);
			adapter.set(ADDRESS, 48, address(physicalDevice));
			querySupportAdapter(adapter);
		} catch (Throwable e) {
			Vitrail.logger().error("Could not ask Streamline what this adapter supports", e);
		}
	}

	private static void querySupportLuid(long adapterLuid) {
		try (Arena arena = Arena.ofConfined()) {
			MemorySegment luidBytes = arena.allocate(JAVA_LONG);
			luidBytes.set(JAVA_LONG, 0, adapterLuid);
			MemorySegment adapter = structure(arena, 56, ADAPTER_INFO, 1);
			adapter.set(ADDRESS, 32, luidBytes);
			adapter.set(JAVA_INT, 40, Long.BYTES);
			adapter.set(ADDRESS, 48, MemorySegment.NULL);
			querySupportAdapter(adapter);
		} catch (Throwable e) {
			Vitrail.logger().error("Could not ask Streamline what this DXGI adapter supports", e);
		}
	}

	private static void querySupportAdapter(MemorySegment adapter) throws Throwable {
		boolean wantFg = DlssSettings.frameGeneration() != DlssSettings.FrameGeneration.OFF;
		dlssSupported = supported(FEATURE_DLSS, adapter);
		dlssgSupported = wantFg && supported(FEATURE_DLSS_G, adapter);
		reflexSupported = supported(FEATURE_REFLEX, adapter);
		pclSupported = supported(FEATURE_PCL, adapter);
		status = status + String.format(Locale.ROOT,
				"; DLSS %s, DLSS Frame Generation %s, Reflex %s, PCL %s",
				dlssSupported ? "supported" : "unsupported",
				dlssgSupported ? "supported" : "unsupported",
				reflexSupported ? "supported" : "unsupported",
				pclSupported ? "supported" : "unsupported");
		Vitrail.logger().info("{}", status);
	}

	private static boolean supported(int feature, MemorySegment adapter) throws Throwable {
		int result = (int) slIsFeatureSupported.invokeExact(feature, adapter);
		if (result != OK) {
			Vitrail.logger().info("Streamline: feature {} is not supported here, sl::Result {}",
					feature, result);
		}

		return result == OK;
	}

	// The frame.

	/**
	 * Whether Reflex low-latency sleep and PCL markers should run on this frame. Active whenever
	 * Streamline is proxying and the adapter supports Reflex (both with frame generation and with
	 * DLSS Super Resolution alone), until shutdown begins.
	 */
	public static boolean reflexActive() {
		return proxied() && reflexSupported && !DlssFrameGeneration.isClosing();
	}

	/** Configures Reflex once per session when supported, before the first sleep or FG switch. */
	static void ensureReflexOptions() {
		if (reflexConfigured || !reflexSupported || !proxied()) {
			return;
		}

		reflexConfigured = true;
		try {
			DlssSettings.Reflex mode = DlssSettings.reflex();
			REFLEX_OPTIONS_BUF.set(JAVA_INT, 32, mode.mode());
			int reflex = reflexSetOptions(REFLEX_OPTIONS_BUF);
			Vitrail.logger().info("Reflex set to {}, sl::Result {}",
					mode == DlssSettings.Reflex.BOOST ? "low latency with boost" : "low latency",
					reflex);
		} catch (Throwable e) {
			Vitrail.logger().warn("Could not configure Reflex options", e);
		}
	}

	/**
	 * Opens a frame: one token, minted here and shared by everything the frame hands Streamline, and
	 * while Reflex is active, the Reflex sleep and the simulation marker. Frame generation refuses a
	 * frame whose present markers carry another index than its constants.
	 */
	public static void beginFrame() {
		if (!proxied()) {
			frameToken = 0L;
			return;
		}

		try {
			int result = (int) slGetNewFrameToken.invokeExact(FRAME_TOKEN_OUT, MemorySegment.NULL);
			frameToken = result == OK ? FRAME_TOKEN_OUT.get(JAVA_LONG, 0) : 0L;
		} catch (Throwable e) {
			frameToken = 0L;
			chainBroken("slGetNewFrameToken threw", e);
			return;
		}

		if (frameToken != 0L && reflexActive()) {
			ensureReflexOptions();
			reflexSleep(frameToken);
			marker(PCL_SIMULATION_START);
		}
	}

	/** The frame's token, minting one if the frame opened without one. Nought if none can be had. */
	static long frameToken() {
		if (frameToken == 0L) {
			beginFrame();
		}

		return frameToken;
	}

	/** Drops a latency marker on the frame's token while Reflex and PCL are active. */
	public static void marker(int marker) {
		long token = frameToken;
		if (token == 0L || !pclSupported || !reflexActive()) {
			return;
		}

		try {
			if (pclSetMarker == null) {
				pclSetMarker = feature(FEATURE_PCL, "slPCLSetMarker",
						FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS));
			}

			int result = (int) pclSetMarker.invokeExact(marker, MemorySegment.ofAddress(token));
			if (result != OK && !markerFailed) {
				markerFailed = true;
				Vitrail.logger().warn("slPCLSetMarker({}) answered {}, said once", marker, result);
			}
		} catch (Throwable e) {
			if (!markerFailed) {
				markerFailed = true;
				Vitrail.logger().error("slPCLSetMarker threw, said once", e);
			}
		}
	}

	static int setConstants(MemorySegment constants, long token, MemorySegment viewport)
			throws Throwable {
		return (int) slSetConstants.invokeExact(constants, MemorySegment.ofAddress(token), viewport);
	}

	static int setTags(long token, MemorySegment viewport, MemorySegment tags, int count,
			long commandBuffer) throws Throwable {
		return (int) slSetTagForFrame.invokeExact(MemorySegment.ofAddress(token), viewport, tags, count,
				address(commandBuffer));
	}

	static int evaluate(int feature, long token, MemorySegment inputs, int count, long commandBuffer)
			throws Throwable {
		return (int) slEvaluateFeature.invokeExact(feature, MemorySegment.ofAddress(token), inputs,
				count, address(commandBuffer));
	}

	static int dlssSetOptions(MemorySegment viewport, MemorySegment options) throws Throwable {
		if (dlssSetOptions == null) {
			dlssSetOptions = feature(FEATURE_DLSS, "slDLSSSetOptions",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
		}

		return (int) dlssSetOptions.invokeExact(viewport, options);
	}

	static int dlssGetOptimalSettings(MemorySegment options, MemorySegment settings)
			throws Throwable {
		if (dlssGetOptimalSettings == null) {
			dlssGetOptimalSettings = feature(FEATURE_DLSS, "slDLSSGetOptimalSettings",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
		}

		return (int) dlssGetOptimalSettings.invokeExact(options, settings);
	}

	static int dlssgSetOptions(MemorySegment viewport, MemorySegment options) throws Throwable {
		if (dlssgSetOptions == null) {
			dlssgSetOptions = feature(FEATURE_DLSS_G, "slDLSSGSetOptions",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
		}

		return (int) dlssgSetOptions.invokeExact(viewport, options);
	}

	static int dlssgGetState(MemorySegment viewport, MemorySegment state, MemorySegment options)
			throws Throwable {
		if (dlssgGetState == null) {
			dlssgGetState = feature(FEATURE_DLSS_G, "slDLSSGGetState",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
		}

		return (int) dlssgGetState.invokeExact(viewport, state, options);
	}

	static int reflexSetOptions(MemorySegment options) throws Throwable {
		if (reflexSetOptions == null) {
			reflexSetOptions = feature(FEATURE_REFLEX, "slReflexSetOptions",
					FunctionDescriptor.of(JAVA_INT, ADDRESS));
		}

		return (int) reflexSetOptions.invokeExact(options);
	}

	static int reflexGetState(MemorySegment state) throws Throwable {
		if (reflexGetState == null) {
			reflexGetState = feature(FEATURE_REFLEX, "slReflexGetState",
					FunctionDescriptor.of(JAVA_INT, ADDRESS));
		}

		return (int) reflexGetState.invokeExact(state);
	}

	private static void reflexSleep(long token) {
		try {
			if (reflexSleep == null) {
				reflexSleep = feature(FEATURE_REFLEX, "slReflexSleep",
						FunctionDescriptor.of(JAVA_INT, ADDRESS));
			}

			int result = (int) reflexSleep.invokeExact(MemorySegment.ofAddress(token));
			if (result != OK && !markerFailed) {
				markerFailed = true;
				Vitrail.logger().warn("slReflexSleep answered {}, said once", result);
			}
		} catch (Throwable e) {
			if (!markerFailed) {
				markerFailed = true;
				Vitrail.logger().error("slReflexSleep threw, said once", e);
			}
		}
	}

	private static MethodHandle feature(int feature, String name, FunctionDescriptor descriptor)
			throws Throwable {
		try (Arena arena = Arena.ofConfined()) {
			MemorySegment out = arena.allocate(ADDRESS);
			int result = (int) slGetFeatureFunction.invokeExact(feature, arena.allocateFrom(name), out);
			if (result != OK) {
				throw new IllegalStateException("slGetFeatureFunction(" + name + ") answered " + result);
			}

			return Linker.nativeLinker().downcallHandle(
					MemorySegment.ofAddress(out.get(JAVA_LONG, 0)), descriptor);
		}
	}
}
