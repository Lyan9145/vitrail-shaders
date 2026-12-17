package dev.vitrail.pack.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.OptionalInt;

/**
 * Verifies zero-allocation target and image index parsing against the OptiFine/Iris target table.
 */
class TargetNameTest {

	@Test
	void parsesColortexIndicesAndLegacyAliases() {
		assertEquals(OptionalInt.of(0), TargetName.index("gcolor"));
		assertEquals(OptionalInt.of(1), TargetName.index("gdepth"));
		assertEquals(OptionalInt.of(2), TargetName.index("gnormal"));
		assertEquals(OptionalInt.of(3), TargetName.index("composite"));
		assertEquals(OptionalInt.of(4), TargetName.index("gaux1"));
		assertEquals(OptionalInt.of(5), TargetName.index("gaux2"));
		assertEquals(OptionalInt.of(6), TargetName.index("gaux3"));
		assertEquals(OptionalInt.of(7), TargetName.index("gaux4"));

		for (int i = 0; i < TargetName.MAX_TARGETS; i++) {
			assertEquals(OptionalInt.of(i), TargetName.index("colortex" + i));
		}

		assertEquals(OptionalInt.empty(), TargetName.index("colortex"));
		assertEquals(OptionalInt.empty(), TargetName.index("colortex-1"));
		assertEquals(OptionalInt.empty(), TargetName.index("colortex" + TargetName.MAX_TARGETS));
		assertEquals(OptionalInt.empty(), TargetName.index("colortex999999999999"));
		assertEquals(OptionalInt.empty(), TargetName.index("colortex1a"));
		assertEquals(OptionalInt.empty(), TargetName.index("colorimg0"));
		assertEquals(OptionalInt.empty(), TargetName.index("depthtex0"));
	}

	@Test
	void parsesColorimgIndicesAndImageNamePredicate() {
		for (int i = 0; i < TargetName.MAX_TARGETS; i++) {
			String name = "colorimg" + i;
			assertEquals(OptionalInt.of(i), TargetName.imageIndex(name));
			assertTrue(TargetName.isImageName(name));
		}

		assertFalse(TargetName.isImageName("shadowcolorimg0"));
		assertFalse(TargetName.isImageName("shadowcolorimg1"));
		assertFalse(TargetName.isImageName("shadowcolorimg2"));
		assertFalse(TargetName.isImageName("shadowcolorimg"));
		assertFalse(TargetName.isImageName("colorimg"));
		assertFalse(TargetName.isImageName("colorimg" + TargetName.MAX_TARGETS));
		assertFalse(TargetName.isImageName("colortex0"));
		assertFalse(TargetName.isImageName("depthtex0"));

		assertEquals(OptionalInt.empty(), TargetName.imageIndex("colorimg"));
		assertEquals(OptionalInt.empty(), TargetName.imageIndex("colorimg" + TargetName.MAX_TARGETS));
		assertEquals(OptionalInt.empty(), TargetName.imageIndex("colorimg0x"));
		assertEquals(OptionalInt.empty(), TargetName.imageIndex("colortex0"));
	}
}
