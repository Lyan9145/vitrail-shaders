package dev.vitrail.mixin.game;

import dev.vitrail.render.dlss.Streamline;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanBackend;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.IntBuffer;

/**
 * Enumerates physical devices and creates the logical device through Streamline's proxies on
 * Minecraft 26.4.
 */
@Mixin(VulkanBackend.class)
public abstract class StreamlineBackendMixin {

	@WrapOperation(method = "findPhysicalDevice("
			+ "Lcom/mojang/renderpearl/backend/vulkan/VulkanInstance;"
			+ "Ljava/util/Set;Ljava/util/Set;)"
			+ "Lcom/mojang/renderpearl/backend/vulkan/VulkanPhysicalDevice;", require = 2,
			at = @At(value = "INVOKE",
					target = "Lorg/lwjgl/vulkan/VK12;vkEnumeratePhysicalDevices("
							+ "Lorg/lwjgl/vulkan/VkInstance;Ljava/nio/IntBuffer;Lorg/lwjgl/PointerBuffer;)I"))
	private static int vitrail$enumerate(VkInstance instance, IntBuffer count, PointerBuffer devices,
			Operation<Integer> original) {
		if (Streamline.vulkanProxied()) {
			try {
				return Streamline.enumeratePhysicalDevices(instance.address(),
						MemoryUtil.memAddress(count), MemoryUtil.memAddressSafe(devices));
			} catch (Throwable e) {
				Streamline.chainBroken("vkEnumeratePhysicalDevices threw", e);
			}
		}

		return original.call(instance, count, devices);
	}

	@WrapOperation(method = "createDevice("
			+ "Lcom/mojang/renderpearl/backend/vulkan/init/FeatureSet;"
			+ "Lcom/mojang/renderpearl/backend/vulkan/VulkanPhysicalDevice;)"
			+ "Lorg/lwjgl/vulkan/VkDevice;",
			at = @At(value = "INVOKE",
					target = "Lorg/lwjgl/vulkan/VK12;vkCreateDevice(Lorg/lwjgl/vulkan/VkPhysicalDevice;"
							+ "Lorg/lwjgl/vulkan/VkDeviceCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;"
							+ "Lorg/lwjgl/PointerBuffer;)I"))
	private static int vitrail$createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo info,
			VkAllocationCallbacks allocator, PointerBuffer device, Operation<Integer> original) {
		if (Streamline.vulkanProxied()) {
			try {
				int result = Streamline.createDevice(physical.address(), info.address(),
						allocator == null ? 0L : allocator.address(), MemoryUtil.memAddress(device));
				if (result == 0) {
					return result;
				}

				Streamline.chainBroken("vkCreateDevice answered " + result, null);
			} catch (Throwable e) {
				Streamline.chainBroken("vkCreateDevice threw", e);
			}
		}

		return original.call(physical, info, allocator, device);
	}
}
