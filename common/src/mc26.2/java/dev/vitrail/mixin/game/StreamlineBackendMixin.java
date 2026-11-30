package dev.vitrail.mixin.game;

import dev.vitrail.render.dlss.Streamline;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vulkan.VulkanBackend;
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
 * Enumerates the physical devices and creates the logical one through Streamline's proxies, on an
 * instance its proxy created.
 * <p>
 * <strong>The enumeration is not optional.</strong> Streamline records the physical devices of the
 * instance as it enumerates them, and its device proxy looks the owning instance up in that record
 * after creating the device; an enumeration that went around it leaves the record empty and the
 * device proxy calls through a null dispatch entry. Both of the game's calls, the count and the
 * fetch, are taken here.
 * <p>
 * The device proxy is what adds the extensions, features and queues DLSS and frame generation
 * need, so the game's own feature list reaches it unchanged and comes back with Streamline's added.
 */
@Mixin(VulkanBackend.class)
public abstract class StreamlineBackendMixin {

	@WrapOperation(method = "findPhysicalDevice(Lcom/mojang/blaze3d/vulkan/VulkanInstance;)"
			+ "Lcom/mojang/blaze3d/vulkan/VulkanPhysicalDevice;", require = 2,
			at = @At(value = "INVOKE",
					target = "Lorg/lwjgl/vulkan/VK12;vkEnumeratePhysicalDevices("
							+ "Lorg/lwjgl/vulkan/VkInstance;Ljava/nio/IntBuffer;Lorg/lwjgl/PointerBuffer;)I"))
	private static int vitrail$enumerate(VkInstance instance, IntBuffer count, PointerBuffer devices,
			Operation<Integer> original) {
		if (Streamline.proxied()) {
			try {
				return Streamline.enumeratePhysicalDevices(instance.address(),
						MemoryUtil.memAddress(count), MemoryUtil.memAddressSafe(devices));
			} catch (Throwable e) {
				Streamline.chainBroken("vkEnumeratePhysicalDevices threw", e);
			}
		}

		return original.call(instance, count, devices);
	}

	@WrapOperation(method = "createDevice(Ljava/util/Collection;"
			+ "Lcom/mojang/blaze3d/vulkan/VulkanPhysicalDevice;Ljava/util/Set;)Lorg/lwjgl/vulkan/VkDevice;",
			at = @At(value = "INVOKE",
					target = "Lorg/lwjgl/vulkan/VK12;vkCreateDevice(Lorg/lwjgl/vulkan/VkPhysicalDevice;"
							+ "Lorg/lwjgl/vulkan/VkDeviceCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;"
							+ "Lorg/lwjgl/PointerBuffer;)I"))
	private static int vitrail$createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo info,
			VkAllocationCallbacks allocator, PointerBuffer device, Operation<Integer> original) {
		if (Streamline.proxied()) {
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
