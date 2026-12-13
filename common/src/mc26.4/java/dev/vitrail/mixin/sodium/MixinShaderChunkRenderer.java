package dev.vitrail.mixin.sodium;

import dev.vitrail.pack.program.TerrainPass;
import dev.vitrail.render.TerrainDraw;
import dev.vitrail.sodium.SodiumPasses;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import net.caffeinemc.mods.sodium.client.gpu.device.backend.DrawBackend;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ShaderCompilationParameters;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.world.LevelRendererExtension;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import org.jspecify.annotations.Nullable;

/**
 * Hands Sodium 0.9.4+mc26.4 the pack's own terrain programs in place of {@code SodiumTerrainPipelines}
 * and settles the terrain sampler at the start of {@code begin}.
 */
@Mixin(value = ShaderChunkRenderer.class, remap = false)
public abstract class MixinShaderChunkRenderer {

	@Shadow
	protected VertexFormat vertexFormat;

	@Inject(method = "begin", at = @At("HEAD"), require = 1)
	private void vitrail$sampler(TerrainRenderPass pass, @Nullable OitStage stage,
			boolean cloudsInFog, CallbackInfo callback) {
		GpuSampler sampler = null;
		if (!TerrainDraw.drawingShadow()) {
			Minecraft minecraft = Minecraft.getInstance();
			if (minecraft != null && minecraft.levelRenderer instanceof LevelRendererExtension ext) {
				sampler = ext.sodium$getTerrainSampler();
			}
		}

		if (sampler == null) {
			sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
		}

		TerrainDraw.sampler(sampler);
	}

	@WrapOperation(method = "begin", require = 1,
			at = @At(value = "INVOKE",
					target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/shader/"
							+ "SodiumTerrainPipelines;compileProgram("
							+ "Lnet/caffeinemc/mods/sodium/client/render/chunk/shader/"
							+ "ShaderCompilationParameters;)"
							+ "Lcom/mojang/blaze3d/pipeline/RenderPipeline;"))
	private RenderPipeline vitrail$terrain(ShaderCompilationParameters params,
			Operation<RenderPipeline> original) {
		if (DrawBackend.BACKEND != DrawBackend.OPENGL && params.stage() == null) {
			TerrainRenderPass pass = params.pass();
			TerrainPass ours = SodiumPasses.of(pass);
			if (ours != null) {
				RenderPipeline pipeline = TerrainDraw.pipeline(ours, this.vertexFormat,
						pass.getAtlas());
				if (pipeline != null) {
					return pipeline;
				}
			}
		}

		return original.call(params);
	}
}
