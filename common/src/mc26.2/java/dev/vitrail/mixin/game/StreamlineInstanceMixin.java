package dev.vitrail.mixin.game;

import dev.vitrail.render.dlss.Streamline;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vulkan.VulkanInstance;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Creates the game's Vulkan instance through Streamline's proxy when DLSS or frame generation is
 * asked for, which is also the moment Streamline is loaded: {@code slInit} has to run before any
 * Vulkan object exists, and this is the first one the game makes.
 * <p>
 * The proxy hands back the same kind of handle the loader would, an instance the loader created
 * with Streamline's extensions added, so the game's own wrapper around it is untouched. A refusal
 * from the proxy is not passed on to the game, whose answer to a failed instance is to give up on
 * Vulkan: the instance is created again the game's own way and Streamline stays out of the session.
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
