package dev.vitrail.mixin.game;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanQueue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Flushes the open Vulkan queue submission mid-frame for DXGI D3D12 DLSS interop. */
@Mixin(VulkanCommandEncoder.class)
public interface VulkanCommandEncoderSubmissionAccessor {

	@Accessor("device")
	VulkanDevice vitrail$device();

	@Accessor("submissionBuilder")
	VulkanQueue.Submission vitrail$submissionBuilder();

	@Accessor("submissionBuilder")
	void vitrail$submissionBuilder(VulkanQueue.Submission submission);

	@Invoker("endCommandBuffer")
	void vitrail$endCommandBuffer();
}
