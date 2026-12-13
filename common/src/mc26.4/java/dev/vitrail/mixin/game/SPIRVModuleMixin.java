package dev.vitrail.mixin.game;

import dev.vitrail.render.SamplerReach;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.frontend.shaders.SPIRVModule;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.List;
import java.util.Set;

/**
 * Leaves out of a module's reflection the sampled images {@link SamplerReach} found it never
 * reaches, which narrows the layout 26.4 builds from that reflection.
 */
@Mixin(SPIRVModule.class)
public abstract class SPIRVModuleMixin implements SamplerReach.Narrowable {

	@Unique
	private Set<String> vitrail$unreached = Set.of();

	@Override
	public void vitrail$unreached(Set<String> unreached) {
		this.vitrail$unreached = unreached;
	}

	@Inject(method = "<init>(Ljava/lang/String;Ljava/nio/ByteBuffer;"
			+ "Lcom/mojang/renderpearl/api/pipeline/ShaderType;Ljava/lang/String;)V",
			at = @At("TAIL"), require = 1)
	private void vitrail$narrowOnCreate(String name, ByteBuffer spv, ShaderType type,
			String entryPoint, CallbackInfo callback) {
		if (name != null) {
			SamplerReach.narrow(name.replace('/', '_').replace(':', '_'), spv, this);
		}
	}

	@WrapOperation(method = "doReflection", require = 1,
			at = @At(value = "INVOKE",
					target = "Lcom/mojang/renderpearl/frontend/shaders/SPIRVModule;"
							+ "generateDescriptorList(JJLjava/nio/IntBuffer;I)Ljava/util/List;"))
	private List<SpvModule.Reflection.Descriptor> vitrail$reached(long compiler, long resources,
			IntBuffer spirv, int type, Operation<List<SpvModule.Reflection.Descriptor>> original) {
		return SamplerReach.keep(original.call(compiler, resources, spirv, type), type,
				this.vitrail$unreached);
	}
}
