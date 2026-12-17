package dev.vitrail.render;

import dev.vitrail.Vitrail;
import dev.vitrail.mixin.access.CommandEncoderAccessor;
import dev.vitrail.mixin.game.VulkanCommandEncoderSubmissionAccessor;
import dev.vitrail.render.dlss.DlssFrameGeneration;
import dev.vitrail.render.dlss.DlssUpscaling;
import dev.vitrail.render.dlss.Streamline;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.mojang.renderpearl.util.PlatformUtil;
import com.mojang.renderpearl.util.dx.DXUtils;
import com.mojang.renderpearl.util.dx.Win32Handle;
import com.mojang.renderpearl.util.dx.d3d12.D3D12CommandAllocator;
import com.mojang.renderpearl.util.dx.d3d12.D3D12CommandQueue;
import com.mojang.renderpearl.util.dx.d3d12.D3D12Device;
import com.mojang.renderpearl.util.dx.d3d12.D3D12Fence;
import com.mojang.renderpearl.util.dx.d3d12.D3D12GraphicsCommandList;
import com.mojang.renderpearl.util.dx.d3d12.D3D12HeapProperties;
import com.mojang.renderpearl.util.dx.d3d12.D3D12Resource;
import com.mojang.renderpearl.util.dx.d3d12.D3D12ResourceDesc;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRExternalMemoryWin32;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkExternalMemoryImageCreateInfo;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImportMemoryWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkImportSemaphoreWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkMemoryDedicatedAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkMemoryWin32HandlePropertiesKHR;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreTypeCreateInfo;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.LongBuffer;

/**
 * Bridges Minecraft 26.4's Vulkan renderer with its DXGI D3D12 surface so NVIDIA Streamline
 * (DLSS Super Resolution and DLSS Frame Generation) runs natively on the D3D12 device and DXGI
 * swapchain when DXGI presentation is enabled.
 */
@SuppressWarnings("restricted")
public final class D3D12DlssInterop {

	private static final int BUFFER_DEPTH = 0;
	private static final int BUFFER_MOTION_VECTORS = 1;
	private static final int BUFFER_HUDLESS = 2;
	private static final int BUFFER_SCALING_INPUT = 3;
	private static final int BUFFER_SCALING_OUTPUT = 4;
	private static final int BUFFER_BIAS_CURRENT_COLOR = 29;
	private static final int BUFFER_UI_ALPHA = 69;

	private static final int VALID_UNTIL_PRESENT = 1;
	private static final int VALID_UNTIL_EVALUATE = 2;

	private static final int DXGI_FORMAT_R8G8B8A8_UNORM = 28;
	private static final int DXGI_FORMAT_R16G16_FLOAT = 34;
	private static final int DXGI_FORMAT_R32_FLOAT = 41;
	private static final int DXGI_FORMAT_R8_UNORM = 61;

	private static final int VK_FORMAT_R8_UNORM = 9;
	private static final int VK_FORMAT_R8G8B8A8_UNORM = 37;
	private static final int VK_FORMAT_R16G16_SFLOAT = 83;
	private static final int VK_FORMAT_R32_SFLOAT = 100;

	private static final int D3D12_RESOURCE_STATE_COMMON = 0;
	private static final int D3D12_RESOURCE_STATE_UNORDERED_ACCESS = 8;
	private static final int D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE = 64;
	private static final int D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS = 4;

	private static final int VK_EXTERNAL_MEMORY_D3D12_RESOURCE = 64;
	private static final int VK_EXTERNAL_SEMAPHORE_D3D12_FENCE = 8;
	private static final int VK_QUEUE_FAMILY_IGNORED = -1;
	private static final int VK_QUEUE_FAMILY_EXTERNAL = -2;

	private static final long VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT = 128L;
	private static final long VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT = 1024L;
	private static final long VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT = 2048L;
	private static final long VK_PIPELINE_STAGE_2_TRANSFER_BIT = 4096L;
	private static final long VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT = 128L;
	private static final long VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT = 256L;
	private static final long VK_ACCESS_2_TRANSFER_READ_BIT = 2048L;
	private static final long VK_ACCESS_2_TRANSFER_WRITE_BIT = 4096L;
	private static final long VK_ACCESS_2_SHADER_WRITE_BIT = 64L;
	private static final long VK_ACCESS_2_SHADER_SAMPLED_READ_BIT = 1L << 32;

	private static final long[] SCRATCH_SRC = new long[4];
	private static final long[] SCRATCH_DST = new long[4];
	private static final int[] SCRATCH_W = new int[4];
	private static final int[] SCRATCH_H = new int[4];
	private static final long[] SCRATCH_RES = new long[5];
	private static final int[] SCRATCH_BEFORE = new int[5];
	private static final int[] SCRATCH_AFTER = new int[5];

	private static final int BARRIER_BYTES = 32;
	private static final int MAX_BARRIERS = 8;
	private static final int D3D12_BARRIER_ALL_SUBRESOURCES = -1;
	private static final int RESOURCE_BARRIER_VTABLE_INDEX = 26;
	private static final MemorySegment BARRIER_SCRATCH =
			Arena.ofAuto().allocate((long) MAX_BARRIERS * BARRIER_BYTES, 8);

	private static VulkanDevice vulkanDevice;
	private static D3D12Device d3d12Device;
	private static D3D12CommandQueue commandQueue;
	private static int nodeMask;

	private static D3D12Fence fence;
	private static Win32Handle fenceHandle;
	private static long vkSemaphore;
	private static long fenceValue;

	private static final D3D12CommandAllocator[] allocators = new D3D12CommandAllocator[3];
	private static final long[] allocatorFence = new long[3];
	private static D3D12GraphicsCommandList commandList;
	private static MethodHandle resourceBarrier;
	private static long srFrame;

	private static SharedTexture srColor;
	private static SharedTexture srDepth;
	private static SharedTexture srVectors;
	private static SharedTexture srMask;
	private static SharedTexture srOutput;

	private static SharedTexture fgDepth;
	private static SharedTexture fgVectors;
	private static SharedTexture fgHudless;
	private static SharedTexture fgUiAlpha;

	private D3D12DlssInterop() {
	}

	/** Whether this Windows environment can run Minecraft 26.4's DXGI D3D12 present path. */
	public static boolean environmentSupported() {
		if (!PlatformUtil.IS_WINDOWS || PlatformUtil.IS_AARCH64) {
			return false;
		}

		if ("1".equals(System.getenv("ENABLE_VULKAN_RENDERDOC_CAPTURE"))) {
			return false;
		}

		return !"1".equals(System.getenv("RENDERPEARL_DISABLE_DXGI_PRESENT"));
	}

	/** Whether DLSS evaluation and tagging should route through DXGI D3D12 interop. */
	public static boolean active() {
		return Streamline.d3d12() && vulkanDevice != null && d3d12Device != null
				&& commandQueue != null && fence != null && vkSemaphore != 0L && commandList != null;
	}

	/** Attaches to the game's {@code D3D12GpuSurface} once its D3D12 device and queue exist. */
	public static synchronized void attach(VulkanDevice vkDevice, D3D12Device d3dDevice,
			D3D12CommandQueue queue, int mask) {
		detach();
		vulkanDevice = vkDevice;
		d3d12Device = d3dDevice;
		commandQueue = queue;
		nodeMask = mask;
		fenceValue = 0L;
		srFrame = 0L;
		for (int i = 0; i < allocatorFence.length; i++) {
			allocatorFence[i] = 0L;
		}

		try {
			fence = d3dDevice.createFence(0L, 1);
			fenceHandle = d3dDevice.createSharedHandle(fence);
			vkSemaphore = importFenceSemaphore(vkDevice, fenceHandle);

			for (int i = 0; i < allocators.length; i++) {
				allocators[i] = d3dDevice.createCommandAllocator(0);
			}
			commandList = d3dDevice.createCommandList(mask, 0, allocators[0]);
			DXUtils.crashIfFailure(commandList.end());
			resourceBarrier = bindResourceBarrier(commandList.address());
			Vitrail.logger().info("Vitrail DXGI D3D12 Streamline interop attached");
		} catch (Throwable e) {
			Vitrail.logger().error("Could not set up DXGI D3D12 Streamline interop", e);
			detach();
		}
	}

	/** Tears down all D3D12 interop resources before {@code D3D12GpuSurface} closes. */
	public static synchronized void detach() {
		waitIdle();
		closeTexturesUnchecked();

		if (commandList != null) {
			commandList.close();
			commandList = null;
		}

		resourceBarrier = null;
		for (int i = 0; i < allocators.length; i++) {
			if (allocators[i] != null) {
				allocators[i].close();
				allocators[i] = null;
			}

			allocatorFence[i] = 0L;
		}

		if (vkSemaphore != 0L && vulkanDevice != null) {
			VK12.vkDestroySemaphore(vulkanDevice.vkDevice(), vkSemaphore, null);
			vkSemaphore = 0L;
		}

		if (fenceHandle != null) {
			fenceHandle.close();
			fenceHandle = null;
		}

		if (fence != null) {
			fence.close();
			fence = null;
		}

		commandQueue = null;
		d3d12Device = null;
		vulkanDevice = null;
	}

	/** Releases shared interop textures when DLSS stands down or closes. */
	public static synchronized void releaseTextures() {
		if (vulkanDevice == null) {
			return;
		}

		waitIdle();
		closeTexturesUnchecked();
	}

	/**
	 * Copies the Vulkan inputs into shared D3D12 textures, runs DLSS Super Resolution on the D3D12
	 * queue, and copies the upscaled result back into {@code output}.
	 */
	public static synchronized int upscale(CommandEncoder encoder, long token, GpuTextureView color,
			GpuTextureView depth, GpuTextureView vectors, GpuTextureView mask, GpuTextureView output,
			int renderWidth, int renderHeight, int outputWidth, int outputHeight) throws Throwable {
		if (!active()) {
			return -1;
		}

		if (needsResize(srColor, renderWidth, renderHeight, DXGI_FORMAT_R8G8B8A8_UNORM, false)
				|| needsResize(srDepth, renderWidth, renderHeight, DXGI_FORMAT_R32_FLOAT, false)
				|| needsResize(srVectors, renderWidth, renderHeight, DXGI_FORMAT_R16G16_FLOAT, false)
				|| needsResize(srOutput, outputWidth, outputHeight, DXGI_FORMAT_R8G8B8A8_UNORM, true)
				|| (mask != null && needsResize(srMask, renderWidth, renderHeight,
						DXGI_FORMAT_R8_UNORM, false))) {
			waitIdle();
		}

		srColor = ensureDrained(srColor, renderWidth, renderHeight, DXGI_FORMAT_R8G8B8A8_UNORM,
				VK_FORMAT_R8G8B8A8_UNORM, false);
		srDepth = ensureDrained(srDepth, renderWidth, renderHeight, DXGI_FORMAT_R32_FLOAT,
				VK_FORMAT_R32_SFLOAT, false);
		srVectors = ensureDrained(srVectors, renderWidth, renderHeight, DXGI_FORMAT_R16G16_FLOAT,
				VK_FORMAT_R16G16_SFLOAT, false);
		srOutput = ensureDrained(srOutput, outputWidth, outputHeight, DXGI_FORMAT_R8G8B8A8_UNORM,
				VK_FORMAT_R8G8B8A8_UNORM, true);
		if (mask != null) {
			srMask = ensureDrained(srMask, renderWidth, renderHeight, DXGI_FORMAT_R8_UNORM,
					VK_FORMAT_R8_UNORM, false);
		}

		VulkanCommandEncoder vkEncoder = backend(encoder);
		int count = mask != null ? 4 : 3;
		SCRATCH_SRC[0] = vkImage(color);
		SCRATCH_DST[0] = srColor.vkImage;
		SCRATCH_W[0] = renderWidth;
		SCRATCH_H[0] = renderHeight;
		SCRATCH_SRC[1] = vkImage(depth);
		SCRATCH_DST[1] = srDepth.vkImage;
		SCRATCH_W[1] = renderWidth;
		SCRATCH_H[1] = renderHeight;
		SCRATCH_SRC[2] = vkImage(vectors);
		SCRATCH_DST[2] = srVectors.vkImage;
		SCRATCH_W[2] = renderWidth;
		SCRATCH_H[2] = renderHeight;
		if (mask != null) {
			SCRATCH_SRC[3] = vkImage(mask);
			SCRATCH_DST[3] = srMask.vkImage;
			SCRATCH_W[3] = renderWidth;
			SCRATCH_H[3] = renderHeight;
		}

		copyVulkanToShared(vkEncoder, SCRATCH_SRC, SCRATCH_DST, SCRATCH_W, SCRATCH_H, count);
		long toD3d = ++fenceValue;
		vkEncoder.signalSemaphore(vkSemaphore, toD3d, VK_PIPELINE_STAGE_2_TRANSFER_BIT);
		flushSubmission(vkEncoder);

		DXUtils.crashIfFailure(commandQueue.wait(fence, toD3d));
		int slot = (int) (srFrame % allocators.length);
		if (allocatorFence[slot] > 0L) {
			DXUtils.crashIfFailure(fence.waitValue(allocatorFence[slot]));
		}

		DXUtils.crashIfFailure(allocators[slot].reset());
		DXUtils.crashIfFailure(commandList.reset(allocators[slot]));

		int resCount = mask != null ? 5 : 4;
		SCRATCH_RES[0] = srColor.d3dPtr();
		SCRATCH_RES[1] = srDepth.d3dPtr();
		SCRATCH_RES[2] = srVectors.d3dPtr();
		if (mask != null) {
			SCRATCH_RES[3] = srMask.d3dPtr();
			SCRATCH_RES[4] = srOutput.d3dPtr();
		} else {
			SCRATCH_RES[3] = srOutput.d3dPtr();
		}

		for (int i = 0; i < resCount - 1; i++) {
			SCRATCH_BEFORE[i] = D3D12_RESOURCE_STATE_COMMON;
			SCRATCH_AFTER[i] = D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE;
		}

		SCRATCH_BEFORE[resCount - 1] = D3D12_RESOURCE_STATE_COMMON;
		SCRATCH_AFTER[resCount - 1] = D3D12_RESOURCE_STATE_UNORDERED_ACCESS;
		transition(SCRATCH_RES, SCRATCH_BEFORE, SCRATCH_AFTER, resCount);

		DlssUpscaling.describeD3D12(0, BUFFER_SCALING_INPUT, VALID_UNTIL_EVALUATE,
				srColor.d3dPtr(), D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE);
		DlssUpscaling.describeD3D12(1, BUFFER_DEPTH, VALID_UNTIL_EVALUATE,
				srDepth.d3dPtr(), D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE);
		DlssUpscaling.describeD3D12(2, BUFFER_MOTION_VECTORS, VALID_UNTIL_EVALUATE,
				srVectors.d3dPtr(), D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE);
		DlssUpscaling.describeD3D12(3, BUFFER_SCALING_OUTPUT, VALID_UNTIL_EVALUATE,
				srOutput.d3dPtr(), D3D12_RESOURCE_STATE_UNORDERED_ACCESS);
		int tags = 4;
		if (mask != null) {
			DlssUpscaling.describeD3D12(tags++, BUFFER_BIAS_CURRENT_COLOR, VALID_UNTIL_EVALUATE,
					srMask.d3dPtr(), D3D12_RESOURCE_STATE_NON_PIXEL_SHADER_RESOURCE);
		}

		long cmdListPtr = commandList.address().address();
		int result = DlssUpscaling.tag(DlssUpscaling.VIEWPORT, token, tags, cmdListPtr);
		if (result == 0) {
			result = DlssUpscaling.evaluate(token, cmdListPtr);
		}

		transition(SCRATCH_RES, SCRATCH_AFTER, SCRATCH_BEFORE, resCount);
		DXUtils.crashIfFailure(commandList.end());
		commandQueue.executeCommandList(commandList);
		long toVk = ++fenceValue;
		DXUtils.crashIfFailure(commandQueue.signal(fence, toVk));
		allocatorFence[slot] = toVk;
		srFrame++;

		if (result != 0) {
			return result;
		}

		vkEncoder.waitSemaphore(vkSemaphore, toVk, VK_PIPELINE_STAGE_2_TRANSFER_BIT);
		copySharedToVulkan(vkEncoder, srOutput.vkImage, vkImage(output), outputWidth, outputHeight);

		return 0;
	}

	/** Copies the flipped frame-generation inputs into shared D3D12 textures and tags them. */
	public static synchronized int tagFrameGeneration(CommandEncoder encoder, long token,
			GpuTextureView flippedDepth, GpuTextureView flippedVectors, GpuTextureView hudless,
			int renderWidth, int renderHeight, int outputWidth, int outputHeight) throws Throwable {
		if (!active()) {
			return -1;
		}

		if (needsResize(fgDepth, renderWidth, renderHeight, DXGI_FORMAT_R32_FLOAT, false)
				|| needsResize(fgVectors, renderWidth, renderHeight, DXGI_FORMAT_R16G16_FLOAT, false)
				|| needsResize(fgHudless, outputWidth, outputHeight, DXGI_FORMAT_R8G8B8A8_UNORM,
						false)) {
			waitIdle();
		}

		fgDepth = ensureDrained(fgDepth, renderWidth, renderHeight, DXGI_FORMAT_R32_FLOAT,
				VK_FORMAT_R32_SFLOAT, false);
		fgVectors = ensureDrained(fgVectors, renderWidth, renderHeight, DXGI_FORMAT_R16G16_FLOAT,
				VK_FORMAT_R16G16_SFLOAT, false);
		fgHudless = ensureDrained(fgHudless, outputWidth, outputHeight, DXGI_FORMAT_R8G8B8A8_UNORM,
				VK_FORMAT_R8G8B8A8_UNORM, false);

		VulkanCommandEncoder vkEncoder = backend(encoder);
		SCRATCH_SRC[0] = vkImage(flippedDepth);
		SCRATCH_SRC[1] = vkImage(flippedVectors);
		SCRATCH_SRC[2] = vkImage(hudless);
		SCRATCH_DST[0] = fgDepth.vkImage;
		SCRATCH_DST[1] = fgVectors.vkImage;
		SCRATCH_DST[2] = fgHudless.vkImage;
		SCRATCH_W[0] = renderWidth;
		SCRATCH_W[1] = renderWidth;
		SCRATCH_W[2] = outputWidth;
		SCRATCH_H[0] = renderHeight;
		SCRATCH_H[1] = renderHeight;
		SCRATCH_H[2] = outputHeight;
		copyVulkanToShared(vkEncoder, SCRATCH_SRC, SCRATCH_DST, SCRATCH_W, SCRATCH_H, 3);

		DlssUpscaling.describeD3D12(0, BUFFER_DEPTH, VALID_UNTIL_PRESENT,
				fgDepth.d3dPtr(), D3D12_RESOURCE_STATE_COMMON);
		DlssUpscaling.describeD3D12(1, BUFFER_MOTION_VECTORS, VALID_UNTIL_PRESENT,
				fgVectors.d3dPtr(), D3D12_RESOURCE_STATE_COMMON);
		DlssUpscaling.describeD3D12(2, BUFFER_HUDLESS, VALID_UNTIL_PRESENT,
				fgHudless.d3dPtr(), D3D12_RESOURCE_STATE_COMMON);

		return DlssUpscaling.tag(DlssFrameGeneration.VIEWPORT, token, 3, 0L);
	}

	/** Copies the UI/hand alpha mask into a shared D3D12 texture and tags it for frame generation. */
	public static synchronized int tagInterface(CommandEncoder encoder, long token,
			GpuTextureView interfaceAlpha, int width, int height) throws Throwable {
		if (!active()) {
			return -1;
		}

		if (needsResize(fgUiAlpha, width, height, DXGI_FORMAT_R8_UNORM, false)) {
			waitIdle();
		}

		fgUiAlpha = ensureDrained(fgUiAlpha, width, height, DXGI_FORMAT_R8_UNORM,
				VK_FORMAT_R8_UNORM, false);

		VulkanCommandEncoder vkEncoder = backend(encoder);
		SCRATCH_SRC[0] = vkImage(interfaceAlpha);
		SCRATCH_DST[0] = fgUiAlpha.vkImage;
		SCRATCH_W[0] = width;
		SCRATCH_H[0] = height;
		copyVulkanToShared(vkEncoder, SCRATCH_SRC, SCRATCH_DST, SCRATCH_W, SCRATCH_H, 1);

		DlssUpscaling.describeD3D12(0, BUFFER_UI_ALPHA, VALID_UNTIL_PRESENT,
				fgUiAlpha.d3dPtr(), D3D12_RESOURCE_STATE_COMMON);

		return DlssUpscaling.tag(DlssFrameGeneration.VIEWPORT, token, 1, 0L);
	}

	private static void copyVulkanToShared(VulkanCommandEncoder vkEncoder, long[] srcImages,
			long[] dstImages, int[] widths, int[] heights, int count) {
		VkCommandBuffer cmd = vkEncoder.allocateAndBeginTransientCommandBuffer();
		int graphicsFamily = vulkanDevice.graphicsQueue().queueFamilyIndex();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkMemoryBarrier2.Buffer preMem = VkMemoryBarrier2.calloc(1, stack).sType$Default();
			preMem.srcStageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
					| VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT
					| VK_PIPELINE_STAGE_2_TRANSFER_BIT);
			preMem.srcAccessMask(VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
					| VK_ACCESS_2_SHADER_WRITE_BIT
					| VK_ACCESS_2_TRANSFER_WRITE_BIT);
			preMem.dstStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT);
			preMem.dstAccessMask(VK_ACCESS_2_TRANSFER_READ_BIT | VK_ACCESS_2_TRANSFER_WRITE_BIT);

			VkImageMemoryBarrier2.Buffer preImages = VkImageMemoryBarrier2.calloc(count, stack);
			for (int i = 0; i < count; i++) {
				VkImageMemoryBarrier2 b = preImages.get(i).sType$Default();
				b.srcStageMask(0L);
				b.srcAccessMask(0L);
				b.dstStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT);
				b.dstAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT);
				b.oldLayout(0);
				b.newLayout(7);
				b.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED);
				b.dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED);
				b.image(dstImages[i]);
				colorRange(b.subresourceRange());
			}

			VkDependencyInfo preDep = VkDependencyInfo.calloc(stack).sType$Default();
			preDep.pMemoryBarriers(preMem);
			preDep.pImageMemoryBarriers(preImages);
			KHRSynchronization2.vkCmdPipelineBarrier2KHR(cmd, preDep);

			VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
			region.srcSubresource().aspectMask(1).mipLevel(0).baseArrayLayer(0).layerCount(1);
			region.dstSubresource().aspectMask(1).mipLevel(0).baseArrayLayer(0).layerCount(1);
			for (int i = 0; i < count; i++) {
				region.extent().set(widths[i], heights[i], 1);
				VK12.vkCmdCopyImage(cmd, srcImages[i], 1, dstImages[i], 7, region);
			}

			// Execution-only WAR barrier so subsequent frames' writes to srcImages cannot overlap
			// this copy when tagFrameGeneration/tagInterface do not flush; no cache flush needed.
			VkMemoryBarrier2.Buffer postMem = VkMemoryBarrier2.calloc(1, stack).sType$Default();
			postMem.srcStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT);
			postMem.srcAccessMask(0L);
			postMem.dstStageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
					| VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT);
			postMem.dstAccessMask(0L);

			// The shared destination images are released to D3D12 (VK_QUEUE_FAMILY_EXTERNAL).
			VkImageMemoryBarrier2.Buffer postImages = VkImageMemoryBarrier2.calloc(count, stack);
			for (int i = 0; i < count; i++) {
				VkImageMemoryBarrier2 b = postImages.get(i).sType$Default();
				b.srcStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT);
				b.srcAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT);
				b.dstStageMask(0L);
				b.dstAccessMask(0L);
				b.oldLayout(7);
				b.newLayout(1);
				b.srcQueueFamilyIndex(graphicsFamily);
				b.dstQueueFamilyIndex(VK_QUEUE_FAMILY_EXTERNAL);
				b.image(dstImages[i]);
				colorRange(b.subresourceRange());
			}

			VkDependencyInfo postDep = VkDependencyInfo.calloc(stack).sType$Default();
			postDep.pMemoryBarriers(postMem);
			postDep.pImageMemoryBarriers(postImages);
			KHRSynchronization2.vkCmdPipelineBarrier2KHR(cmd, postDep);
		}

		VulkanUtils.crashIfFailure(vulkanDevice, VK12.vkEndCommandBuffer(cmd),
				"Failed to end DXGI DLSS upload command buffer");
		vkEncoder.execute(cmd);
	}

	private static void copySharedToVulkan(VulkanCommandEncoder vkEncoder, long srcSharedImage,
			long dstVulkanImage, int width, int height) {
		VkCommandBuffer cmd = vkEncoder.allocateAndBeginTransientCommandBuffer();
		int graphicsFamily = vulkanDevice.graphicsQueue().queueFamilyIndex();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageMemoryBarrier2.Buffer acquire = VkImageMemoryBarrier2.calloc(1, stack).sType$Default();
			acquire.srcStageMask(0L);
			acquire.srcAccessMask(0L);
			acquire.dstStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT);
			acquire.dstAccessMask(VK_ACCESS_2_TRANSFER_READ_BIT);
			acquire.oldLayout(1);
			acquire.newLayout(6);
			acquire.srcQueueFamilyIndex(VK_QUEUE_FAMILY_EXTERNAL);
			acquire.dstQueueFamilyIndex(graphicsFamily);
			acquire.image(srcSharedImage);
			colorRange(acquire.subresourceRange());

			VkDependencyInfo acqDep = VkDependencyInfo.calloc(stack).sType$Default();
			acqDep.pImageMemoryBarriers(acquire);
			KHRSynchronization2.vkCmdPipelineBarrier2KHR(cmd, acqDep);

			VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
			region.srcSubresource().aspectMask(1).mipLevel(0).baseArrayLayer(0).layerCount(1);
			region.dstSubresource().aspectMask(1).mipLevel(0).baseArrayLayer(0).layerCount(1);
			region.extent().set(width, height, 1);
			VK12.vkCmdCopyImage(cmd, srcSharedImage, 6, dstVulkanImage, 1, region);

			VkMemoryBarrier2.Buffer postMem = VkMemoryBarrier2.calloc(1, stack).sType$Default();
			postMem.srcStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT);
			postMem.srcAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT);
			postMem.dstStageMask(VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
					| VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
					| VK_PIPELINE_STAGE_2_TRANSFER_BIT);
			postMem.dstAccessMask(VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
					| VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT
					| VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
					| VK_ACCESS_2_TRANSFER_READ_BIT);

			VkImageMemoryBarrier2.Buffer release = VkImageMemoryBarrier2.calloc(1, stack).sType$Default();
			release.srcStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT);
			release.srcAccessMask(VK_ACCESS_2_TRANSFER_READ_BIT);
			release.dstStageMask(0L);
			release.dstAccessMask(0L);
			release.oldLayout(6);
			release.newLayout(1);
			release.srcQueueFamilyIndex(graphicsFamily);
			release.dstQueueFamilyIndex(VK_QUEUE_FAMILY_EXTERNAL);
			release.image(srcSharedImage);
			colorRange(release.subresourceRange());

			VkDependencyInfo postDep = VkDependencyInfo.calloc(stack).sType$Default();
			postDep.pMemoryBarriers(postMem);
			postDep.pImageMemoryBarriers(release);
			KHRSynchronization2.vkCmdPipelineBarrier2KHR(cmd, postDep);
		}

		VulkanUtils.crashIfFailure(vulkanDevice, VK12.vkEndCommandBuffer(cmd),
				"Failed to end DXGI DLSS download command buffer");
		vkEncoder.execute(cmd);
	}

	private static void colorRange(VkImageSubresourceRange range) {
		range.aspectMask(1);
		range.baseMipLevel(0);
		range.levelCount(1);
		range.baseArrayLayer(0);
		range.layerCount(1);
	}

	private static void transition(long[] resources, int[] before, int[] after, int count)
			throws Throwable {
		MemorySegment barriers = BARRIER_SCRATCH;
		for (int i = 0; i < count; i++) {
			long base = (long) i * BARRIER_BYTES;
			barriers.set(ValueLayout.JAVA_INT, base, 0);
			barriers.set(ValueLayout.JAVA_INT, base + 4, 0);
			barriers.set(ValueLayout.JAVA_LONG, base + 8, resources[i]);
			barriers.set(ValueLayout.JAVA_INT, base + 16, D3D12_BARRIER_ALL_SUBRESOURCES);
			barriers.set(ValueLayout.JAVA_INT, base + 20, before[i]);
			barriers.set(ValueLayout.JAVA_INT, base + 24, after[i]);
			barriers.set(ValueLayout.JAVA_INT, base + 28, 0);
		}

		resourceBarrier.invokeExact(commandList.address(), count, barriers);
	}

	private static void flushSubmission(VulkanCommandEncoder vkEncoder) {
		VulkanCommandEncoderSubmissionAccessor acc =
				(VulkanCommandEncoderSubmissionAccessor) (Object) vkEncoder;
		acc.vitrail$endCommandBuffer();
		acc.vitrail$submissionBuilder().close();
		acc.vitrail$submissionBuilder(acc.vitrail$device().graphicsQueue().beginSubmit());
	}

	private static VulkanCommandEncoder backend(CommandEncoder encoder) {
		return (VulkanCommandEncoder) ((CommandEncoderAccessor) encoder).vitrail$backend();
	}

	private static long vkImage(GpuTextureView view) {
		return ((VulkanGpuTexture) view.texture()).vkImage();
	}

	private static boolean needsResize(SharedTexture existing, int width, int height,
			int dxgiFormat, boolean allowUav) {
		return existing != null && (existing.width != width || existing.height != height
				|| existing.dxgiFormat != dxgiFormat || existing.allowUav != allowUav);
	}

	private static SharedTexture ensureDrained(SharedTexture existing, int width, int height,
			int dxgiFormat, int vkFormat, boolean allowUav) {
		if (existing != null && existing.width == width && existing.height == height
				&& existing.dxgiFormat == dxgiFormat && existing.allowUav == allowUav) {
			return existing;
		}

		if (existing != null) {
			existing.close(vulkanDevice);
		}

		return SharedTexture.create(vulkanDevice, d3d12Device, nodeMask, width, height, dxgiFormat,
				vkFormat, allowUav);
	}

	private static void waitIdle() {
		if (vulkanDevice != null) {
			VK12.vkDeviceWaitIdle(vulkanDevice.vkDevice());
		}

		if (commandQueue != null && fence != null) {
			DXUtils.crashIfFailure(commandQueue.signal(fence, ++fenceValue));
			DXUtils.crashIfFailure(fence.waitValue(fenceValue));
		}
	}

	private static void closeTexturesUnchecked() {
		if (vulkanDevice == null) {
			return;
		}

		SharedTexture[] all = {srColor, srDepth, srVectors, srMask, srOutput, fgDepth, fgVectors,
				fgHudless, fgUiAlpha};
		for (SharedTexture t : all) {
			if (t != null) {
				t.close(vulkanDevice);
			}
		}

		srColor = null;
		srDepth = null;
		srVectors = null;
		srMask = null;
		srOutput = null;
		fgDepth = null;
		fgVectors = null;
		fgHudless = null;
		fgUiAlpha = null;
	}

	private static long importFenceSemaphore(VulkanDevice vkDevice, Win32Handle sharedFence) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSemaphoreTypeCreateInfo typeInfo = VkSemaphoreTypeCreateInfo.calloc(stack).sType$Default();
			typeInfo.semaphoreType(1);
			typeInfo.initialValue(0L);
			VkSemaphoreCreateInfo createInfo = VkSemaphoreCreateInfo.calloc(stack).sType$Default();
			createInfo.pNext(typeInfo);
			LongBuffer out = stack.callocLong(1);
			VulkanUtils.crashIfFailure(vkDevice,
					VK12.vkCreateSemaphore(vkDevice.vkDevice(), createInfo, null, out),
					"Failed to create DXGI DLSS interop VkSemaphore");
			long semaphore = out.get(0);

			VkImportSemaphoreWin32HandleInfoKHR importInfo =
					VkImportSemaphoreWin32HandleInfoKHR.calloc(stack).sType$Default();
			importInfo.semaphore(semaphore);
			importInfo.handleType(VK_EXTERNAL_SEMAPHORE_D3D12_FENCE);
			importInfo.handle(sharedFence.handle());
			VulkanUtils.crashIfFailure(vkDevice,
					JNI.callPPI(vkDevice.vkDevice().address(), importInfo.address(),
							vkDevice.vkDevice().getCapabilities().vkImportSemaphoreWin32HandleKHR),
					"Failed to import DXGI DLSS interop D3D12 fence");

			return semaphore;
		}
	}

	private static MethodHandle bindResourceBarrier(MemorySegment cmdListAddr) {
		MemorySegment vtable = cmdListAddr.reinterpret(ValueLayout.ADDRESS.byteSize())
				.get(ValueLayout.ADDRESS, 0L)
				.reinterpret(ValueLayout.ADDRESS.byteSize() * 128L);
		MemorySegment fn = vtable.getAtIndex(ValueLayout.ADDRESS, RESOURCE_BARRIER_VTABLE_INDEX);

		return Linker.nativeLinker().downcallHandle(fn, FunctionDescriptor.ofVoid(
				ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
	}

	private record SharedTexture(int width, int height, int dxgiFormat, boolean allowUav,
			D3D12Resource d3dResource, Win32Handle sharedHandle, long vkImage, long vkMemory) {

		long d3dPtr() {
			return this.d3dResource.address().address();
		}

		void close(VulkanDevice vkDevice) {
			VK12.vkDestroyImage(vkDevice.vkDevice(), this.vkImage, null);
			VK12.vkFreeMemory(vkDevice.vkDevice(), this.vkMemory, null);
			this.sharedHandle.close();
			this.d3dResource.close();
		}

		static SharedTexture create(VulkanDevice vkDevice, D3D12Device d3dDevice, int mask,
				int width, int height, int dxgiFormat, int vkFormat, boolean allowUav) {
			D3D12Resource d3dResource;
			try (Arena arena = Arena.ofConfined()) {
				D3D12HeapProperties heap = new D3D12HeapProperties(arena);
				heap.type(1);
				heap.cpuPageProperty(0);
				heap.memoryPoolPreference(0);
				heap.creationNodeMask(mask);
				heap.visibleNodeMask(mask);

				D3D12ResourceDesc desc = new D3D12ResourceDesc(arena);
				desc.dimension(3);
				desc.width(width);
				desc.height(height);
				desc.depthOrArrayStride((short) 1);
				desc.mipLevels((short) 1);
				desc.format(dxgiFormat);
				desc.sampleDesc().count(1);
				desc.sampleDesc().quality(0);
				desc.layout(0);
				desc.flags(allowUav ? D3D12_RESOURCE_FLAG_ALLOW_UNORDERED_ACCESS : 0);

				d3dResource = d3dDevice.createCommittedResource(heap, 1, desc, D3D12_RESOURCE_STATE_COMMON);
			}

			Win32Handle handle = d3dDevice.createSharedHandle(d3dResource);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkExternalMemoryImageCreateInfo extInfo =
						VkExternalMemoryImageCreateInfo.calloc(stack).sType$Default();
				extInfo.handleTypes(VK_EXTERNAL_MEMORY_D3D12_RESOURCE);

				VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack).sType$Default();
				imageInfo.pNext(extInfo);
				imageInfo.imageType(1);
				imageInfo.format(vkFormat);
				imageInfo.extent().set(width, height, 1);
				imageInfo.mipLevels(1);
				imageInfo.arrayLayers(1);
				imageInfo.samples(1);
				imageInfo.tiling(0);
				imageInfo.usage(1 | 2 | 4);
				imageInfo.initialLayout(0);

				LongBuffer out = stack.callocLong(1);
				VulkanUtils.crashIfFailure(vkDevice,
						VK12.vkCreateImage(vkDevice.vkDevice(), imageInfo, null, out),
						"Failed to create DXGI DLSS shared VkImage");
				long vkImage = out.get(0);

				VkMemoryWin32HandlePropertiesKHR handleProps =
						VkMemoryWin32HandlePropertiesKHR.calloc(stack).sType$Default();
				VulkanUtils.crashIfFailure(vkDevice,
						KHRExternalMemoryWin32.vkGetMemoryWin32HandlePropertiesKHR(
								vkDevice.vkDevice(), VK_EXTERNAL_MEMORY_D3D12_RESOURCE,
								handle.handle(), handleProps),
						"Failed to query DXGI DLSS shared memory properties");

				VkMemoryRequirements reqs = VkMemoryRequirements.calloc(stack);
				VK12.vkGetImageMemoryRequirements(vkDevice.vkDevice(), vkImage, reqs);
				int bits = handleProps.memoryTypeBits() & reqs.memoryTypeBits();
				if (bits == 0) {
					throw new IllegalStateException("No compatible Vulkan memory type for D3D12 DLSS texture");
				}

				VkMemoryDedicatedAllocateInfo dedicated =
						VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default();
				dedicated.image(vkImage);
				VkImportMemoryWin32HandleInfoKHR importInfo =
						VkImportMemoryWin32HandleInfoKHR.calloc(stack).sType$Default();
				importInfo.handleType(VK_EXTERNAL_MEMORY_D3D12_RESOURCE);
				importInfo.handle(handle.handle());
				VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack).sType$Default();
				allocInfo.pNext(importInfo).pNext(dedicated);
				allocInfo.allocationSize(reqs.size());
				allocInfo.memoryTypeIndex(Integer.numberOfTrailingZeros(bits));

				out.put(0, 0L);
				VulkanUtils.crashIfFailure(vkDevice,
						VK12.vkAllocateMemory(vkDevice.vkDevice(), allocInfo, null, out),
						"Failed to import DXGI DLSS shared D3D12 memory");
				long vkMemory = out.get(0);

				VulkanUtils.crashIfFailure(vkDevice,
						VK12.vkBindImageMemory(vkDevice.vkDevice(), vkImage, vkMemory, 0L),
						"Failed to bind DXGI DLSS shared VkImage memory");

				return new SharedTexture(width, height, dxgiFormat, allowUav, d3dResource, handle,
						vkImage, vkMemory);
			}
		}
	}
}
