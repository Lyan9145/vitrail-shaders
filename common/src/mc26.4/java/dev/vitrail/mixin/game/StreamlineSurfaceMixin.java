package dev.vitrail.mixin.game;

import dev.vitrail.render.dlss.DlssFrameGeneration;
import dev.vitrail.render.dlss.Streamline;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

/**
 * Hands the window's surface and swapchain to Streamline on Minecraft 26.4, reading the Win32
 * window handle through SDL3 properties instead of GLFW.
 */
@Mixin(VulkanGpuSurface.class)
public abstract class StreamlineSurfaceMixin {

	@WrapOperation(method = "<init>", at = @At(value = "INVOKE",
			target = "Lorg/lwjgl/sdl/SDLVulkan;SDL_Vulkan_CreateSurface(JLorg/lwjgl/vulkan/VkInstance;"
					+ "Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)Z"))
	private boolean vitrail$createSurface(long window, VkInstance instance,
			VkAllocationCallbacks allocator, LongBuffer surface, Operation<Boolean> original) {
		if (Streamline.vulkanProxied()) {
			try {
				int props = SDLVideo.SDL_GetWindowProperties(window);
				long hwnd = props == 0 ? 0L : SDLProperties.SDL_GetPointerProperty(props,
						SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
				if (hwnd != 0L) {
					int result = Streamline.createWin32Surface(instance.address(), hwnd,
							allocator == null ? 0L : allocator.address(),
							MemoryUtil.memAddress(surface));
					if (result == 0) {
						return true;
					}

					Streamline.chainBroken("vkCreateWin32SurfaceKHR answered " + result, null);
				}
			} catch (Throwable e) {
				Streamline.chainBroken("vkCreateWin32SurfaceKHR threw", e);
			}
		}

		return original.call(window, instance, allocator, surface);
	}

	@WrapOperation(method = "close", at = @At(value = "INVOKE",
			target = "Lorg/lwjgl/vulkan/KHRSurface;vkDestroySurfaceKHR(Lorg/lwjgl/vulkan/VkInstance;J"
					+ "Lorg/lwjgl/vulkan/VkAllocationCallbacks;)V"))
	private void vitrail$destroySurface(VkInstance instance, long surface,
			VkAllocationCallbacks allocator, Operation<Void> original) {
		if (Streamline.vulkanProxied()) {
			try {
				Streamline.destroySurface(instance.address(), surface,
						allocator == null ? 0L : allocator.address());
				return;
			} catch (Throwable e) {
				Streamline.chainBroken("vkDestroySurfaceKHR threw", e);
			}
		}

		original.call(instance, surface, allocator);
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
			target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkCreateSwapchainKHR(Lorg/lwjgl/vulkan/VkDevice;"
					+ "Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;Lorg/lwjgl/vulkan/VkAllocationCallbacks;"
					+ "Ljava/nio/LongBuffer;)I"))
	private int vitrail$createSwapchain(VkDevice device, VkSwapchainCreateInfoKHR info,
			VkAllocationCallbacks allocator, LongBuffer swapchain, Operation<Integer> original) {
		if (Streamline.vulkanProxied()) {
			try {
				return Streamline.createSwapchain(device.address(), info.address(),
						allocator == null ? 0L : allocator.address(), MemoryUtil.memAddress(swapchain));
			} catch (Throwable e) {
				Streamline.chainBroken("vkCreateSwapchainKHR threw", e);
			}
		}

		return original.call(device, info, allocator, swapchain);
	}

	@WrapOperation(method = "configure", require = 2, at = @At(value = "INVOKE",
			target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkGetSwapchainImagesKHR(Lorg/lwjgl/vulkan/VkDevice;J"
					+ "Ljava/nio/IntBuffer;Ljava/nio/LongBuffer;)I"))
	private int vitrail$swapchainImages(VkDevice device, long swapchain, IntBuffer count,
			LongBuffer images, Operation<Integer> original) {
		if (Streamline.vulkanProxied()) {
			try {
				return Streamline.getSwapchainImages(device.address(), swapchain,
						MemoryUtil.memAddress(count), MemoryUtil.memAddressSafe(images));
			} catch (Throwable e) {
				Streamline.chainBroken("vkGetSwapchainImagesKHR threw", e);
			}
		}

		return original.call(device, swapchain, count, images);
	}

	@WrapOperation(method = "acquireNextTexture", at = @At(value = "INVOKE",
			target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkAcquireNextImageKHR(Lorg/lwjgl/vulkan/VkDevice;JJJJ"
					+ "Ljava/nio/IntBuffer;)I"))
	private int vitrail$acquire(VkDevice device, long swapchain, long timeout, long semaphore, long fence,
			IntBuffer index, Operation<Integer> original) {
		if (Streamline.vulkanProxied()) {
			try {
				return Streamline.acquireNextImage(device.address(), swapchain, timeout, semaphore, fence,
						MemoryUtil.memAddress(index));
			} catch (Throwable e) {
				Streamline.chainBroken("vkAcquireNextImageKHR threw", e);
			}
		}

		return original.call(device, swapchain, timeout, semaphore, fence, index);
	}

	@WrapOperation(method = "present", at = @At(value = "INVOKE",
			target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkQueuePresentKHR(Lorg/lwjgl/vulkan/VkQueue;"
					+ "Lorg/lwjgl/vulkan/VkPresentInfoKHR;)I"))
	private int vitrail$present(VkQueue queue, VkPresentInfoKHR info, Operation<Integer> original) {
		Streamline.marker(Streamline.PCL_RENDER_SUBMIT_END);
		Streamline.marker(Streamline.PCL_PRESENT_START);
		try {
			if (Streamline.vulkanProxied()) {
				try {
					return Streamline.queuePresent(queue.address(), info.address());
				} catch (Throwable e) {
					Streamline.chainBroken("vkQueuePresentKHR threw", e);
				}
			}

			return original.call(queue, info);
		} finally {
			Streamline.marker(Streamline.PCL_PRESENT_END);
			DlssFrameGeneration.afterPresent();
		}
	}

	@WrapOperation(method = "destroySwapchain", at = @At(value = "INVOKE",
			target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkDestroySwapchainKHR(Lorg/lwjgl/vulkan/VkDevice;J"
					+ "Lorg/lwjgl/vulkan/VkAllocationCallbacks;)V"))
	private void vitrail$destroySwapchain(VkDevice device, long swapchain,
			VkAllocationCallbacks allocator, Operation<Void> original) {
		if (Streamline.vulkanProxied()) {
			try {
				Streamline.destroySwapchain(device.address(), swapchain,
						allocator == null ? 0L : allocator.address());
				return;
			} catch (Throwable e) {
				Streamline.chainBroken("vkDestroySwapchainKHR threw", e);
			}
		}

		original.call(device, swapchain, allocator);
	}
}
