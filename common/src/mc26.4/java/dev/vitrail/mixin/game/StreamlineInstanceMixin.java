package dev.vitrail.mixin.game;

import dev.vitrail.render.dlss.Streamline;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanInstance;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Creates the game's Vulkan instance through Streamline's proxy when DLSS or frame generation is
 * asked for on Minecraft 26.4.
 */
@Mixin(VulkanInstance.class)
public abstract class StreamlineInstanceMixin {

	@WrapOperation(method = "<init>", at = @At(value = "INVOKE",
			target = "Lorg/lwjgl/vulkan/VK12;vkCreateInstance(Lorg/lwjgl/vulkan/VkInstanceCreateInfo;"
					+ "Lorg/lwjgl/vulkan/VkAllocationCallbacks;Lorg/lwjgl/PointerBuffer;)I"))
	private int vitrail$createInstance(VkInstanceCreateInfo info, VkAllocationCallbacks allocator,
			PointerBuffer instance, Operation<Integer> original) {
		if (Streamline.prepareForInstance()) {
			try {
				int result = Streamline.createInstance(info.address(),
						allocator == null ? 0L : allocator.address(), MemoryUtil.memAddress(instance));
				if (result == 0) {
					return result;
				}

				Streamline.chainBroken("vkCreateInstance answered " + result, null);
			} catch (Throwable e) {
				Streamline.chainBroken("vkCreateInstance threw", e);
			}
		}

		return original.call(info, allocator, instance);
	}
}
