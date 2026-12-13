package dev.vitrail.mixin.game;

import dev.vitrail.render.D3D12DlssInterop;
import dev.vitrail.render.dlss.DlssFrameGeneration;
import dev.vitrail.render.dlss.Streamline;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.backend.vulkan.D3D12GpuSurface;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.util.dx.d3d12.D3D12CommandQueue;
import com.mojang.renderpearl.util.dx.d3d12.D3D12CommandQueueDesc;
import com.mojang.renderpearl.util.dx.d3d12.D3D12Device;
import com.mojang.renderpearl.util.dx.dxgi.DXGIFactory5;
import com.mojang.renderpearl.util.dx.dxgi.DXGISwapchain3;
import com.mojang.renderpearl.util.dx.dxgi.DXGISwapchainDesc1;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkPhysicalDeviceIDProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.foreign.MemorySegment;

/**
 * Integrates NVIDIA Streamline (DLSS Super Resolution and DLSS Frame Generation) with Minecraft
 * 26.4's DXGI D3D12 present surface using Streamline's manual-hooking COM proxies.
 */
@Mixin(D3D12GpuSurface.class)
public abstract class StreamlineD3D12SurfaceMixin {

	@Shadow
	@Final
	private VulkanDevice vulkanDevice;

	@Shadow
	@Final
	private int nodeMask;

	@Unique
	private D3D12Device vitrail$proxyDevice;

	@Unique
	private DXGIFactory5 vitrail$proxyFactory;

	@WrapOperation(method = "<init>", at = @At(value = "INVOKE",
			target = "Lcom/mojang/renderpearl/util/dx/dxgi/DXGIFactory5;create()"
					+ "Lcom/mojang/renderpearl/util/dx/dxgi/DXGIFactory5;"))
	private DXGIFactory5 vitrail$initStreamlineBeforeFactory(Operation<DXGIFactory5> original) {
		Streamline.prepareForD3D12();
		return original.call();
	}

	@WrapOperation(method = "<init>", at = @At(value = "INVOKE",
			target = "Lcom/mojang/renderpearl/util/dx/d3d12/D3D12Device;createCommandQueue("
					+ "Lcom/mojang/renderpearl/util/dx/d3d12/D3D12CommandQueueDesc;)"
					+ "Lcom/mojang/renderpearl/util/dx/d3d12/D3D12CommandQueue;"))
	private D3D12CommandQueue vitrail$createCommandQueue(D3D12Device nativeDevice,
			D3D12CommandQueueDesc desc, Operation<D3D12CommandQueue> original) {
		if (Streamline.active() && Streamline.setD3D12Device(nativeDevice.address().address(),
				vitrail$adapterLuid())) {
			long upgraded = Streamline.upgradeInterface(nativeDevice.address().address());
			if (upgraded != 0L) {
				this.vitrail$proxyDevice = new D3D12Device(MemorySegment.ofAddress(upgraded));
				D3D12CommandQueue queue = this.vitrail$proxyDevice.createCommandQueue(desc);
				D3D12DlssInterop.attach(this.vulkanDevice, nativeDevice, queue, this.nodeMask);
				return queue;
			}
		}

		return original.call(nativeDevice, desc);
	}

	@Inject(method = "configure", at = @At("HEAD"))
	private void vitrail$suspendGeneration(GpuSurface.Configuration config, CallbackInfo callback) {
		DlssFrameGeneration.suspend();
	}

	@Inject(method = "configure", at = @At("RETURN"))
	private void vitrail$resumeGeneration(GpuSurface.Configuration config, CallbackInfo callback) {
		DlssFrameGeneration.resume();
	}

	@WrapOperation(method = "configure", at = @At(value = "INVOKE",
			target = "Lcom/mojang/renderpearl/util/dx/dxgi/DXGISwapchainDesc1;bufferUsage(I)V"))
	private void vitrail$bufferUsage(DXGISwapchainDesc1 desc, int usage, Operation<Void> original) {
		// DXGI_USAGE_RENDER_TARGET_OUTPUT (0x20) so Streamline's DLSS-G swapchain hook accepts it.
		original.call(desc, Streamline.d3d12() && usage == 0 ? 0x20 : usage);
	}

	@WrapOperation(method = "configure", at = @At(value = "INVOKE",
			target = "Lcom/mojang/renderpearl/util/dx/dxgi/DXGIFactory5;createSwapchain("
					+ "Lcom/mojang/renderpearl/util/dx/d3d12/D3D12CommandQueue;J"
					+ "Lcom/mojang/renderpearl/util/dx/dxgi/DXGISwapchainDesc1;)"
					+ "Lcom/mojang/renderpearl/util/dx/dxgi/DXGISwapchain3;"))
	private DXGISwapchain3 vitrail$createSwapchain(DXGIFactory5 nativeFactory,
			D3D12CommandQueue commandQueue, long hwnd, DXGISwapchainDesc1 desc,
			Operation<DXGISwapchain3> original) {
		if (Streamline.d3d12()) {
			if (this.vitrail$proxyFactory == null) {
				long upgraded = Streamline.upgradeInterface(nativeFactory.address().address());
				if (upgraded != 0L) {
					this.vitrail$proxyFactory = DXGIFactory5Accessor.vitrail$wrap(
							MemorySegment.ofAddress(upgraded));
				}
			}

			if (this.vitrail$proxyFactory != null) {
				return this.vitrail$proxyFactory.createSwapchain(commandQueue, hwnd, desc);
			}
		}

		return original.call(nativeFactory, commandQueue, hwnd, desc);
	}

	@WrapOperation(method = "configure", at = @At(value = "INVOKE",
			target = "Lcom/mojang/renderpearl/util/dx/dxgi/DXGISwapchain3;setMaximumLatency(I)I"))
	private int vitrail$skipMaxLatency(DXGISwapchain3 swapchain, int latency,
			Operation<Integer> original) {
		// Streamline's DLSS-G pacer owns the waitable object when FRAME_LATENCY_WAITABLE_OBJECT is
		// not requested; calling SetMaximumFrameLatency on the proxy swapchain breaks frame pacing.
		if (Streamline.d3d12()) {
			return 0;
		}

		return original.call(swapchain, latency);
	}

	@WrapOperation(method = "present", require = 3, at = @At(value = "INVOKE",
			target = "Lcom/mojang/renderpearl/util/dx/dxgi/DXGISwapchain3;present(II)I"))
	private int vitrail$present(DXGISwapchain3 swapchain, int syncInterval, int flags,
			Operation<Integer> original) {
		Streamline.marker(Streamline.PCL_RENDER_SUBMIT_END);
		Streamline.marker(Streamline.PCL_PRESENT_START);
		try {
			return original.call(swapchain, syncInterval, flags);
		} finally {
			Streamline.marker(Streamline.PCL_PRESENT_END);
			DlssFrameGeneration.afterPresent();
		}
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void vitrail$closeInterop(CallbackInfo callback) {
		D3D12DlssInterop.detach();
		if (this.vitrail$proxyFactory != null) {
			this.vitrail$proxyFactory.close();
			this.vitrail$proxyFactory = null;
		}

		if (this.vitrail$proxyDevice != null) {
			this.vitrail$proxyDevice.close();
			this.vitrail$proxyDevice = null;
		}
	}

	@Unique
	private long vitrail$adapterLuid() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceProperties2 props = VkPhysicalDeviceProperties2.calloc(stack).sType$Default();
			VkPhysicalDeviceIDProperties id = VkPhysicalDeviceIDProperties.calloc(stack).sType$Default();
			props.pNext(id);
			VK12.vkGetPhysicalDeviceProperties2(this.vulkanDevice.vkDevice().getPhysicalDevice(), props);
			return id.deviceLUID().getLong(0);
		}
	}
}
