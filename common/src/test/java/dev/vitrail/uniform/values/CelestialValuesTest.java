package dev.vitrail.uniform.values;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.vitrail.uniform.UniformCatalog;
import dev.vitrail.uniform.UniformSource;
import dev.vitrail.uniform.Val;
import dev.vitrail.uniform.WorldState;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

/**
 * Verifies the direct column-1 {@code upPosition} computation matches the full matrix rotation.
 */
class CelestialValuesTest {

	@Test
	void upPositionMatchesRotatedModelViewColumn() {
		Matrix4f modelView = new Matrix4f()
				.rotateX(0.47F)
				.rotateY(-1.23F)
				.rotateZ(0.19F)
				.translate(12.5F, -4.25F, 88.0F);

		WorldState state = stubWorld(modelView);
		UniformCatalog.Builder builder = UniformCatalog.builder();
		CelestialValues.register(builder);
		UniformCatalog catalog = builder.build();
		UniformSource upSource = catalog.source("upPosition");

		Val out = new Val();
		upSource.read(state, out);

		Matrix4f reference = new Matrix4f(modelView).rotateY((float) Math.toRadians(-90.0F));
		Vector4f expected = new Vector4f(0.0F, 100.0F, 0.0F, 0.0F).mul(reference);

		assertEquals(expected.x, out.f(0), 1.0E-4F);
		assertEquals(expected.y, out.f(1), 1.0E-4F);
		assertEquals(expected.z, out.f(2), 1.0E-4F);
	}

	private static WorldState stubWorld(Matrix4fc gbufferModelView) {
		return (WorldState) Proxy.newProxyInstance(
				WorldState.class.getClassLoader(),
				new Class<?>[] {WorldState.class},
				(_, method, _) -> {
					if ("gbufferModelView".equals(method.getName())) {
						return gbufferModelView;
					}
					throw new UnsupportedOperationException(method.getName());
				});
	}
}
