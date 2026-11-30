package dev.vitrail.mixin.game;

import dev.vitrail.render.RenderScale;
import dev.vitrail.render.dlss.DlssFrameGeneration;
import dev.vitrail.render.dlss.Streamline;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Opens each frame for Streamline: one frame token at the head of the game's loop, which the
 * constants, the tags, the evaluation and the latency markers of the frame all share, and while
 * frame generation runs, the Reflex sleep and the markers around the simulation and the render.
 * <p>
 * {@code runTick} is the loop's body and simulates before it renders; {@code renderFrame}, which it
 * calls, is where the frame is built and presented. The present markers are dropped around the
 * present itself, in {@link StreamlineSurfaceMixin}.
 */
@Mixin(Minecraft.class)
public abstract class StreamlineFrameMixin {

	@Inject(method = "runTick", at = @At("HEAD"))
	private void vitrail$beginFrame(boolean advanceGameTime, CallbackInfo callback) {
		Streamline.beginFrame();
	}

	/**
	 * The game's own request to close, from the window or the menu, which is the moment frame
	 * generation is asked to stand down: the frames still drawn while the world saves present it off.
	 */
	@Inject(method = "stop", at = @At("HEAD"))
	private void vitrail$closing(CallbackInfo callback) {
		DlssFrameGeneration.closing();
	}

	/**
	 * Just before the frame is blitted to the swapchain, which is the first moment the interface is
	 * finished and the last one frame generation's tags for it can still be set.
	 */
	@Inject(method = "renderFrame", at = @At(value = "INVOKE",
			target = "Lcom/mojang/blaze3d/systems/GpuSurface;blitFromTexture("
					+ "Lcom/mojang/blaze3d/systems/CommandEncoder;"
					+ "Lcom/mojang/blaze3d/textures/GpuTextureView;)V"))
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
