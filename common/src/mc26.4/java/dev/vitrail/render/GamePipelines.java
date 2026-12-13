package dev.vitrail.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import dev.vitrail.Vitrail;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.BlockRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.EntityRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.ItemRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.LineRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.ParticleRenderPipelineVariant;
import net.minecraft.client.renderer.pipeline.variant.TextRenderPipelineVariant;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The pipelines of the game's own table for Minecraft 26.4, where static constants were replaced
 * by dynamic parameterized pipeline factories on {@link RenderPipelines}.
 */
public final class GamePipelines {

	private static @Nullable RenderPipeline weatherDepthWrite;

	private GamePipelines() {
	}

	private static RenderPipeline entity(EntityRenderPipelineVariant variant) {
		return RenderPipelines.entity(new RenderPipelines.EntityParameters(variant, null));
	}

	private static RenderPipeline item(ItemRenderPipelineVariant variant) {
		return RenderPipelines.item(new RenderPipelines.ItemParameters(variant, null));
	}

	private static RenderPipeline block(BlockRenderPipelineVariant variant) {
		return RenderPipelines.block(new RenderPipelines.BlockParameters(variant, null));
	}

	private static RenderPipeline text(TextRenderPipelineVariant variant) {
		return RenderPipelines.text(new RenderPipelines.TextParameters(variant, null));
	}

	private static RenderPipeline lines(LineRenderPipelineVariant variant) {
		return RenderPipelines.lines(new RenderPipelines.LinesParameters(variant, null));
	}

	private static RenderPipeline particle(ParticleRenderPipelineVariant variant) {
		return RenderPipelines.particle(new RenderPipelines.ParticleParameters(variant, null));
	}

	public static RenderPipeline armorCutoutNoCull() {
		return entity(EntityRenderPipelineVariant.ARMOR_CUTOUT_NO_CULL);
	}

	public static @Nullable RenderPipeline armorCutoutNoCullGlint() {
		return entity(EntityRenderPipelineVariant.ARMOR_CUTOUT_NO_CULL_GLINT);
	}

	public static RenderPipeline armorDecalCutoutNoCull() {
		return entity(EntityRenderPipelineVariant.ARMOR_DECAL_CUTOUT_NO_CULL);
	}

	public static RenderPipeline armorTranslucent() {
		return entity(EntityRenderPipelineVariant.WOLF_ARMOR_CRACKS);
	}

	public static RenderPipeline bannerPattern() {
		return entity(EntityRenderPipelineVariant.BANNER_PATTERN);
	}

	public static RenderPipeline breezeWind() {
		return entity(EntityRenderPipelineVariant.BREEZE_WIND);
	}

	public static RenderPipeline crumbling() {
		return RenderPipelines.crumbling(null);
	}

	public static RenderPipeline cutoutBlock() {
		return block(BlockRenderPipelineVariant.CUTOUT);
	}

	public static RenderPipeline endCrystalBeam() {
		return entity(EntityRenderPipelineVariant.END_CRYSTAL_BEAM);
	}

	public static RenderPipeline energySwirl() {
		return entity(EntityRenderPipelineVariant.ENERGY_SWIRL);
	}

	public static RenderPipeline entityCutout() {
		return entity(EntityRenderPipelineVariant.CUTOUT);
	}

	public static RenderPipeline entityCutoutCull() {
		return entity(EntityRenderPipelineVariant.CUTOUT_CULL);
	}

	public static RenderPipeline entityCutoutDissolve() {
		return entity(EntityRenderPipelineVariant.CUTOUT_DISSOLVE);
	}

	/** Null on 26.4: merged into {@link #entityCutout()}. */
	public static @Nullable RenderPipeline entityCutoutZOffset() {
		return null;
	}

	public static RenderPipeline entityShadow() {
		return RenderPipelines.entityShadow(null);
	}

	public static RenderPipeline entitySolid() {
		return entity(EntityRenderPipelineVariant.SOLID);
	}

	public static @Nullable RenderPipeline entitySolidGlint() {
		return entity(EntityRenderPipelineVariant.SOLID_GLINT);
	}

	/** Null on 26.4: merged into {@link #entitySolid()}. */
	public static @Nullable RenderPipeline entitySolidZOffsetForward() {
		return null;
	}

	public static RenderPipeline entityTranslucent() {
		return entity(EntityRenderPipelineVariant.TRANSLUCENT);
	}

	public static RenderPipeline entityTranslucentCull() {
		return entity(EntityRenderPipelineVariant.TRANSLUCENT_CULL);
	}

	public static RenderPipeline entityTranslucentEmissive() {
		return entity(EntityRenderPipelineVariant.TRANSLUCENT_EMISSIVE);
	}

	public static RenderPipeline eyes() {
		return entity(EntityRenderPipelineVariant.EYES);
	}

	public static RenderPipeline glint() {
		return RenderPipelines.GLINT;
	}

	public static RenderPipeline itemCutout() {
		return item(ItemRenderPipelineVariant.CUTOUT);
	}

	public static @Nullable RenderPipeline itemCutoutGlint() {
		return item(ItemRenderPipelineVariant.CUTOUT_GLINT);
	}

	public static RenderPipeline itemTranslucent() {
		return item(ItemRenderPipelineVariant.TRANSLUCENT);
	}

	public static @Nullable RenderPipeline itemTranslucentGlint() {
		return item(ItemRenderPipelineVariant.TRANSLUCENT_GLINT);
	}

	public static RenderPipeline lines() {
		return lines(LineRenderPipelineVariant.SOLID);
	}

	public static RenderPipeline linesTranslucent() {
		return lines(LineRenderPipelineVariant.TRANSLUCENT);
	}

	public static RenderPipeline secondaryBlockOutline() {
		return lines(LineRenderPipelineVariant.SOLID_WITH_DEPTH_BIAS);
	}

	public static RenderPipeline solidBlock() {
		return block(BlockRenderPipelineVariant.SOLID);
	}

	public static RenderPipeline text() {
		return text(TextRenderPipelineVariant.WORLD);
	}

	public static RenderPipeline textGrayscale() {
		return text(TextRenderPipelineVariant.WORLD_GRAYSCALE);
	}

	public static RenderPipeline textGrayscalePolygonOffset() {
		return text(TextRenderPipelineVariant.WORLD_GRAYSCALE_POLYGON_OFFSET);
	}

	public static RenderPipeline textGrayscaleSeeThrough() {
		return text(TextRenderPipelineVariant.WORLD_GRAYSCALE_SEE_THROUGH);
	}

	public static RenderPipeline textPolygonOffset() {
		return text(TextRenderPipelineVariant.WORLD_POLYGON_OFFSET);
	}

	public static RenderPipeline textSeeThrough() {
		return text(TextRenderPipelineVariant.WORLD_SEE_THROUGH);
	}

	public static RenderPipeline translucentBlock() {
		return block(BlockRenderPipelineVariant.TRANSLUCENT);
	}

	public static RenderPipeline opaqueParticle() {
		return particle(ParticleRenderPipelineVariant.OPAQUE);
	}

	public static RenderPipeline translucentParticle() {
		return particle(ParticleRenderPipelineVariant.TRANSLUCENT);
	}

	@SuppressWarnings("ReferenceEquality")
	public static boolean solidPhase(RenderPipeline pipeline) {
		return pipeline == bannerPattern();
	}

	public static @Nullable RenderPipeline textBackground() {
		return null;
	}

	public static @Nullable RenderPipeline textBackgroundSeeThrough() {
		return null;
	}

	public static RenderPipeline weather() {
		return particle(ParticleRenderPipelineVariant.WEATHER);
	}

	public static RenderPipeline weatherDepthWrite() {
		RenderPipeline built = weatherDepthWrite;
		if (built == null) {
			RenderPipeline base = weather();
			RenderPipeline.Builder builder = RenderPipeline.builder()
					.withLocation(Identifier.fromNamespaceAndPath(Vitrail.MOD_ID,
							"pipeline/weather_depth_write"))
					.withVertexShader(GraphicsApi.vertexShader(base))
					.withFragmentShader(GraphicsApi.fragmentShader(base))
					.withPrimitiveTopology(base.getPrimitiveTopology())
					.withCull(base.isCull())
					.withDepthStencilState(DepthStencilState.DEFAULT);
			for (BindGroupLayout layout : base.getBindGroupLayouts()) {
				builder.withBindGroupLayout(layout);
			}

			List<@Nullable VertexFormat> bindings = base.getVertexFormatBindings();
			for (int i = 0; i < bindings.size(); i++) {
				VertexFormat format = bindings.get(i);
				if (format != null) {
					builder.withVertexBinding(i, format);
				}
			}

			ColorTargetState state = GraphicsApi.colorTarget(base);
			if (state != null) {
				GraphicsApi.withColorTarget(builder, state.blendFunction(), GpuFormat.RGBA8_UNORM,
						state.writeMask());
			}

			built = builder.build();
			weatherDepthWrite = built;
		}

		return built;
	}
}
