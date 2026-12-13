package dev.vitrail.glsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vitrail.pack.model.AlphaTest;
import dev.vitrail.pack.model.ProgramStage;
import dev.vitrail.pack.source.ExpansionStats;
import dev.vitrail.pack.source.IncludeExpander.ExpandedUnit;

import org.junit.jupiter.api.Test;

import java.util.BitSet;
import java.util.List;
import java.util.Map;

/**
 * Verifies how Minecraft 26.4's merged-glint items and entities are translated:
 * the base pass keeps {@code gl_TextureMatrix[0]} on the identity {@code of_TextureMatrix[0]}
 * instead of applying {@code DynamicTransforms.TextureMat} (which carries the glint animation),
 * while the glint overlay pass declares every attribute of the entity mesh in order and reads
 * {@code of_GameTextureMatrix}.
 */
class MergedGlintTranslationTest {

	private static final String HAND_VERTEX = """
			#version 120
			varying vec2 texCoord;
			varying vec2 lmCoord;
			void main() {
				texCoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
				lmCoord = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
				gl_Position = ftransform();
			}
			""";

	private static final String HAND_FRAGMENT = """
			#version 120
			uniform sampler2D texture;
			varying vec2 texCoord;
			varying vec2 lmCoord;
			void main() {
				gl_FragData[0] = texture2D(texture, texCoord) * vec4(lmCoord, 1.0, 1.0);
			}
			""";

	private static final String GLINT_VERTEX = """
			#version 120
			varying vec2 texCoord;
			varying vec4 color;
			void main() {
				texCoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
				color = gl_Color;
				gl_Position = ftransform();
			}
			""";

	private static final String GLINT_FRAGMENT = """
			#version 120
			uniform sampler2D texture;
			varying vec2 texCoord;
			varying vec4 color;
			void main() {
				gl_FragData[0] = texture2D(texture, texCoord) * color;
			}
			""";

	@Test
	void mergedGlintBasePassLeavesUnitZeroTextureMatrixOnIdentity() {
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				Map.of(ProgramStage.VERTEX, unit("gbuffers_hand.vsh", HAND_VERTEX),
						ProgramStage.FRAGMENT, unit("gbuffers_hand.fsh", HAND_FRAGMENT)),
				VertexInputs.ENTITY, EntityVertex.ATTRIBUTES, AlphaTest.ONE_TENTH, true,
				"gbuffers_hand", Map.of(), false);

		String vertex = translated.stages().get(ProgramStage.VERTEX).text();
		assertFalse(vertex.contains(LegacyGlsl.GAME_TEXTURE_MATRIX + " *"), vertex);
		assertTrue(vertex.contains("of_TextureMatrix[0]"), vertex);
		assertTrue(vertex.contains("of_TextureMatrix[1]"), vertex);
		assertTrue(vertex.contains(LegacyGlsl.GAME_MODEL_VIEW), vertex);
		assertTrue(translated.stages().get(ProgramStage.VERTEX).notes().gameModelView() > 0);
		assertEquals(0, translated.stages().get(ProgramStage.VERTEX).notes().gameTextureMatrix());
	}

	@Test
	void ordinaryHandPassKeepsGameTextureMatrixOnUnitZero() {
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				Map.of(ProgramStage.VERTEX, unit("gbuffers_hand.vsh", HAND_VERTEX),
						ProgramStage.FRAGMENT, unit("gbuffers_hand.fsh", HAND_FRAGMENT)),
				VertexInputs.ENTITY, EntityVertex.ATTRIBUTES, AlphaTest.ONE_TENTH, true,
				"gbuffers_hand", Map.of(), true);

		String vertex = translated.stages().get(ProgramStage.VERTEX).text();
		assertTrue(vertex.contains(LegacyGlsl.GAME_TEXTURE_MATRIX + " *"), vertex);
		assertFalse(vertex.contains("of_TextureMatrix[0]"), vertex);
		assertEquals(1, translated.stages().get(ProgramStage.VERTEX).notes().gameTextureMatrix());
	}

	@Test
	void entityMeshGlintOverlayDeclaresAllEntityAttributesAndReadsGlintMatrix() {
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				Map.of(ProgramStage.VERTEX, unit("gbuffers_armor_glint.vsh", GLINT_VERTEX),
						ProgramStage.FRAGMENT, unit("gbuffers_armor_glint.fsh", GLINT_FRAGMENT)),
				VertexInputs.GLINT, EntityVertex.ATTRIBUTES, AlphaTest.NON_ZERO, true,
				"gbuffers_armor_glint", Map.of(), true);

		String vertex = translated.stages().get(ProgramStage.VERTEX).text();
		int previous = -1;
		for (String attribute : EntityVertex.ATTRIBUTES) {
			String decl = "in " + VertexPrologue.elementType(attribute) + " " + attribute + ";";
			int at = vertex.indexOf(decl);
			assertTrue(at > previous, "expected " + decl + " in order in:\n" + vertex);
			previous = at;
		}

		assertTrue(vertex.contains(LegacyGlsl.GAME_TEXTURE_MATRIX + " *"), vertex);
		assertTrue(vertex.contains(LegacyGlsl.GLINT_ALPHA), vertex);
		assertEquals(1, translated.stages().get(ProgramStage.VERTEX).notes().gameTextureMatrix());
	}

	@Test
	void standaloneGlintPassStillDeclaresOnlyPositionAndUv0() {
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				Map.of(ProgramStage.VERTEX, unit("gbuffers_armor_glint.vsh", GLINT_VERTEX),
						ProgramStage.FRAGMENT, unit("gbuffers_armor_glint.fsh", GLINT_FRAGMENT)),
				VertexInputs.GLINT, GlintVertex.ATTRIBUTES, AlphaTest.NON_ZERO, true,
				"gbuffers_armor_glint", Map.of(), true);

		String vertex = translated.stages().get(ProgramStage.VERTEX).text();
		assertTrue(vertex.contains("in vec3 Position;"), vertex);
		assertTrue(vertex.contains("in vec2 UV0;"), vertex);
		assertFalse(vertex.contains("in vec4 Color;"), vertex);
		assertTrue(vertex.contains(LegacyGlsl.GAME_TEXTURE_MATRIX + " *"), vertex);
	}

	private static ExpandedUnit unit(String entry, String source) {
		List<String> lines = source.lines().toList();
		BitSet live = new BitSet(lines.size());
		live.set(0, lines.size());

		return new ExpandedUnit(entry, lines, "120", ExpansionStats.NONE, live, Map.of());
	}
}
