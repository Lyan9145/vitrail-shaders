package dev.vitrail.uniform.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vitrail.uniform.UniformCatalog;
import dev.vitrail.uniform.UniformShape;
import dev.vitrail.uniform.Val;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Verifies custom uniform expression resolution, partial evaluation variable binding, pure
 * constant folding, vector scratch safety, and impure random evaluation.
 */
class CustomUniformsTest {

	@Test
	void bindsVariablesDirectlyAndFoldsPurePrimitivesWithoutAliasingVectors() {
		AtomicReference<Float> dynamicInput = new AtomicReference<>(2.0F);
		UniformCatalog engine = UniformCatalog.builder()
				.add("inputVal", UniformShape.FLOAT, (_, out) -> out.set(dynamicInput.get()))
				.build();

		List<String> problems = new ArrayList<>();
		CustomUniforms uniforms = CustomUniforms.builder()
				.declare("base", "float", "inputVal * 2.0 + (3.0 + 4.0)", false)
				.declare("scaled", "float", "base + log2(8.0)", true)
				.declare("vecA", "vec3", "vec3(1.0, 2.0, 3.0) + vec3(inputVal, 0.0, 0.0)", true)
				.declare("vecB", "vec3", "vec3(10.0, 20.0, 30.0)", true)
				.build(engine, problems);

		assertTrue(problems.isEmpty(), "unexpected problems: " + problems);

		uniforms.update(null, 0.016F);
		Val out = new Val();
		uniforms.source("scaled").read(null, out);
		assertEquals(14.0F, out.f(0), 1.0E-5F);

		uniforms.source("vecA").read(null, out);
		assertEquals(3.0F, out.f(0), 1.0E-5F);
		assertEquals(2.0F, out.f(1), 1.0E-5F);
		assertEquals(3.0F, out.f(2), 1.0E-5F);

		uniforms.source("vecB").read(null, out);
		assertEquals(10.0F, out.f(0), 1.0E-5F);
		assertEquals(20.0F, out.f(1), 1.0E-5F);
		assertEquals(30.0F, out.f(2), 1.0E-5F);

		// Changing the input must update bound expressions and keep vecB unaliased.
		dynamicInput.set(5.0F);
		uniforms.update(null, 0.016F);
		uniforms.source("scaled").read(null, out);
		assertEquals(20.0F, out.f(0), 1.0E-5F);

		uniforms.source("vecA").read(null, out);
		assertEquals(6.0F, out.f(0), 1.0E-5F);

		uniforms.source("vecB").read(null, out);
		assertEquals(10.0F, out.f(0), 1.0E-5F);
	}

	@Test
	void doesNotConstantFoldImpureRandomFunctions() {
		UniformCatalog engine = UniformCatalog.builder().build();
		List<String> problems = new ArrayList<>();
		CustomUniforms uniforms = CustomUniforms.builder()
				.declare("rFloat", "float", "random()", true)
				.declare("rInt", "int", "randomInt(1000000)", true)
				.build(engine, problems);

		assertTrue(problems.isEmpty(), "unexpected problems: " + problems);

		Val out = new Val();
		Set<Float> floats = new HashSet<>();
		Set<Integer> ints = new HashSet<>();
		for (int i = 0; i < 16; i++) {
			uniforms.update(null, 0.016F);
			uniforms.source("rFloat").read(null, out);
			floats.add(out.f(0));
			uniforms.source("rInt").read(null, out);
			ints.add(out.i(0));
		}

		assertTrue(floats.size() > 1, "random() must remain impure across frames");
		assertTrue(ints.size() > 1, "randomInt() must remain impure across frames");
	}
}
