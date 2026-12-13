package dev.vitrail.mixin.game;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.vitrail.render.LevelPass;
import dev.vitrail.render.PackChain;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.OptionsRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

/**
 * Hands the level the pass {@link LevelPass} makes out of the one it opens for the whole main pass,
 * and keeps 26.4's improved fog sky separation off while a shader pack draws so the sky draws into
 * the main pass ahead of terrain.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMainPassMixin {

	@WrapOperation(method = {"render", "addMainPass", "getImprovedFogTextures", "lambda$addMainPass$0"},
			require = 6,
			at = @At(value = "FIELD",
					target = "Lnet/minecraft/client/renderer/state/OptionsRenderState;improvedFog:Z"))
	private boolean vitrail$classicFogUnderPack(OptionsRenderState state,
			Operation<Boolean> original) {
		return original.call(state) && !PackChain.drawingPack();
	}

	@WrapOperation(method = "lambda$addMainPass$0", require = 1,
			at = @At(value = "INVOKE",
					target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;createRenderPass("
							+ "Ljava/util/function/Supplier;"
							+ "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;"
							+ "Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;"
							+ "Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)"
							+ "Lcom/mojang/renderpearl/api/commands/RenderPass;"))
	private RenderPass vitrail$levelPass(CommandEncoder encoder, Supplier<String> label,
			RenderPassLayout layout, GpuTextureView colour, Optional<?> clearColour,
			GpuTextureView depth, OptionalDouble clearDepth, Operation<RenderPass> original) {
		RenderPass first = original.call(encoder, label, layout, colour, clearColour, depth,
				clearDepth);
		return LevelPass.open(first, colour, depth, () -> original.call(encoder, label, layout,
				colour, Optional.empty(), depth, OptionalDouble.empty()));
	}
}
