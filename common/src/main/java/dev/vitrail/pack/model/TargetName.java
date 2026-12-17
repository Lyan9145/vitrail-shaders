package dev.vitrail.pack.model;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * The names a colour target answers to, and the index behind them. Also, {@link #bareName}: not
 * a target name at all, kept here because it is never called apart from one.
 * <p>
 * The eight names from before the format was numbered are not folklore. Five of the eight packs
 * sample a target through one of them, and not in a corner: Mellow reads {@code gaux1} in all of
 * its hundred and twenty seven programs, Complementary reads {@code gaux2} and {@code gaux4} in
 * ninety nine. A pack mixes the two spellings freely, on the same target: BSL declares
 * {@code gaux1Format} and samples {@code colortex4} elsewhere. So the alias has to be resolved
 * where a name is first read, not patched up at the end.
 * <p>
 * One pair is worth keeping apart in the head, because the two are one letter and one target
 * away from each other: {@code gdepth} is colortex1, a colour target, while {@code gdepthtex}
 * is depthtex0 and is not a colour target at all.
 */
public final class TargetName {

	/** Iris allows this many, and the corpus reaches colortex19. Sixteen is an OptiFine habit. */
	public static final int MAX_TARGETS = 32;

	private static final String PREFIX = "colortex";

	/** What the same target is called where a compute writes it rather than samples it. */
	private static final String IMAGE_PREFIX = "colorimg";

	/** By position: index 0 is {@code gcolor}, index 7 is {@code gaux4}, and nothing past that. */
	private static final List<String> LEGACY = List.of(
			"gcolor", "gdepth", "gnormal", "composite", "gaux1", "gaux2", "gaux3", "gaux4");

	private TargetName() {
	}

	/** {@code colortex7} and {@code gaux4} both answer with 7. */
	public static OptionalInt index(String name) {
		int legacy = LEGACY.indexOf(name);
		if (legacy >= 0) {
			return OptionalInt.of(legacy);
		}

		int parsed = parseSuffixedIndex(name, PREFIX);
		return parsed >= 0 ? OptionalInt.of(parsed) : OptionalInt.empty();
	}

	/**
	 * The same target under the name a compute STORES into, {@code colorimg7} answering with 7.
	 * <p>
	 * No alias answers here and that is the reference's own shape: Iris builds the set of image
	 * names itself, one per target and none of the eight names from before the format was numbered
	 * ({@code samplers/IrisImages.java:21}), so a pack writing {@code gaux4img} has written a name
	 * nothing binds there either. The two digits and the ceiling are {@link #index}'s, so that one
	 * spelling of a target's number cannot be read where the other is refused.
	 */
	public static OptionalInt imageIndex(String name) {
		int parsed = parseSuffixedIndex(name, IMAGE_PREFIX);
		return parsed >= 0 ? OptionalInt.of(parsed) : OptionalInt.empty();
	}

	/** Allocation-free check for whether {@code name} is a valid {@code colorimgN} target name. */
	public static boolean isImageName(String name) {
		return parseSuffixedIndex(name, IMAGE_PREFIX) >= 0;
	}

	private static int parseSuffixedIndex(String name, String prefix) {
		int prefixLen = prefix.length();
		int len = name.length();
		int digitCount = len - prefixLen;
		if (digitCount < 1 || digitCount > 2 || !name.startsWith(prefix)) {
			return -1;
		}

		int d0 = name.charAt(prefixLen) - '0';
		if (d0 < 0 || d0 > 9) {
			return -1;
		}

		int index;
		if (digitCount == 1) {
			index = d0;
		} else {
			int d1 = name.charAt(prefixLen + 1) - '0';
			if (d1 < 0 || d1 > 9) {
				return -1;
			}

			index = d0 * 10 + d1;
		}

		return index < MAX_TARGETS ? index : -1;
	}

	/** {@code colortex7} for 7. */
	public static String canonical(int index) {
		return PREFIX + index;
	}

	/** {@code gaux4} for 7, empty from 8 up. */
	public static Optional<String> legacyAlias(int index) {
		return index >= 0 && index < LEGACY.size() ? Optional.of(LEGACY.get(index)) : Optional.empty();
	}

	/** {@code gaux2Format} splits into index 5 and suffix {@code Format}. */
	public static Optional<Suffixed> split(String directiveName) {
		if (directiveName.startsWith(PREFIX)) {
			int cursor = PREFIX.length();
			while (cursor < directiveName.length() && Character.isDigit(directiveName.charAt(cursor))) {
				cursor++;
			}

			OptionalInt index = index(directiveName.substring(0, cursor));
			if (index.isEmpty() || cursor == directiveName.length()) {
				return Optional.empty();
			}

			return Optional.of(new Suffixed(index.getAsInt(), directiveName.substring(cursor)));
		}

		for (int index = 0; index < LEGACY.size(); index++) {
			String alias = LEGACY.get(index);
			if (directiveName.startsWith(alias) && directiveName.length() > alias.length()) {
				return Optional.of(new Suffixed(index, directiveName.substring(alias.length())));
			}
		}

		return Optional.empty();
	}

	public record Suffixed(int index, String suffix) {
	}

	/**
	 * A program is named here by itself, {@code composite1}, while the rest of the engine names it
	 * by where it lives, {@code world0/composite1}. Both are accepted, so that neither side has to
	 * remember which form the other one uses.
	 * <p>
	 * Not a target name, unlike the rest of this class: it strips a program's directory, not a
	 * buffer's alias. Kept here anyway because every reader that calls it also reads a target name
	 * in the same breath, matching a program's writes and samples against the targets above.
	 */
	public static String bareName(String program) {
		int slash = program.lastIndexOf('/');

		return slash < 0 ? program : program.substring(slash + 1);
	}
}
