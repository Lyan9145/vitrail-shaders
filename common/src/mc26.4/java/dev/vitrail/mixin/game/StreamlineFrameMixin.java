package dev.vitrail.mixin.game;

import dev.vitrail.render.D3D12DlssInterop;
import dev.vitrail.render.RenderScale;
import dev.vitrail.render.dlss.DlssFrameGeneration;
import dev.vitrail.render.dlss.Streamline;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.main.GameConfig;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Opens each frame for Streamline, drops Reflex latency markers around simulation and render, and
 * hands frame generation the interface alpha right before the swapchain blit on Minecraft 26.4.
 */
@Mixin(Minecraft.class)
public abstract class StreamlineFrameMixin {

	@Shadow
	@Final
	public Options options;

	@Inject(method = "<init>", at = @At(value = "INVOKE",
			target = "Lcom/mojang/renderpearl/api/device/GpuBackend;createDevice("
					+ "Ljava/lang/String;ILcom/mojang/renderpearl/api/device/GpuDebugOptions;)"
					+ "Lcom/mojang/renderpearl/api/device/GpuDevice;"))
	private void vitrail$detectDxgi(GameConfig gameConfig, CallbackInfo callback) {
		Streamline.preferDxgi(this.options.preferDXGIPresent().get()
				&& D3D12DlssInterop.environmentSupported());
	}

	@Inject(method = "runTick", at = @At("HEAD"))
	private void vitrail$beginFrame(boolean advanceGameTime, CallbackInfo callback) {
		Streamline.beginFrame();
	}

	@Inject(method = "stop", at = @At("HEAD"))
	private void vitrail$closing(CallbackInfo callback) {
		DlssFrameGeneration.closing();
	}

	@Inject(method = "renderFrame", at = @At(value = "INVOKE",
			target = "Lcom/mojang/renderpearl/api/device/GpuSurface;blitFromTexture("
					+ "Lcom/mojang/renderpearl/api/commands/CommandEncoder;"
					+ "Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"))
	private void vitrail$beforePresent(boolean advanceGameTime, CallbackInfo callback) {
		Minecraft minecraft = (Minecraft) (Object) this;
		RenderScale.beforePresent(minecraft.gameRenderer.mainRenderTarget());
	}

	@Inject(method = "renderFrame", at = @At("HEAD"))
	private void vitrail$beginRender(boolean advanceGameTime, CallbackInfo callback) {
		Streamline.marker(Streamline.PCL_SIMULATION_END);
		Streamline.marker(Streamline.PCL_RENDER_SUBMIT_START);
	}
}
