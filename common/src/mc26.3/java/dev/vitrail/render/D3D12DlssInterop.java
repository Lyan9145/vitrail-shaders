package dev.vitrail.render;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTextureView;

/** No-op DXGI D3D12 interop stub for Minecraft versions without a DXGI surface. */
public final class D3D12DlssInterop {

	private D3D12DlssInterop() {
	}

	public static boolean active() {
		return false;
	}

	public static void releaseTextures() {
	}

	public static int upscale(CommandEncoder encoder, long token, GpuTextureView color,
			GpuTextureView depth, GpuTextureView vectors, GpuTextureView mask, GpuTextureView output,
			int renderWidth, int renderHeight, int outputWidth, int outputHeight) {
		return -1;
	}

	public static int tagFrameGeneration(CommandEncoder encoder, long token,
			GpuTextureView flippedDepth, GpuTextureView flippedVectors, GpuTextureView hudless,
			int renderWidth, int renderHeight, int outputWidth, int outputHeight) {
		return -1;
	}

	public static int tagInterface(CommandEncoder encoder, long token,
			GpuTextureView interfaceAlpha, int width, int height) {
		return -1;
	}
}
