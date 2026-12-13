package dev.vitrail.mixin.game;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.frontend.shaders.PipelineValidator;
import dev.vitrail.Vitrail;
import dev.vitrail.render.BufferBlending;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import org.lwjgl.util.spvc.Spvc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Lets Minecraft 26.4's {@link PipelineValidator} accept the shader constructs a pack declares
 * that the game's own shaders never do: storage resources, one and three dimensional images,
 * per-buffer blending when the device supports {@code independentBlend}, and linking vertex
 * outputs to fragment inputs by name.
 */
@Mixin(PipelineValidator.class)
public abstract class PipelineBuilderMixin {

	@WrapOperation(method = "validatePipelineCreateInfo", require = 1,
			at = @At(value = "INVOKE", target = "Ljava/util/Optional;equals(Ljava/lang/Object;)Z"))
	private static boolean vitrail$blendApart(Optional<BlendFunction> current, Object last,
			Operation<Boolean> original,
			@Local(argsOnly = true) CompiledRenderPipeline.CreateInfo createInfo) {
		return original.call(current, last)
				|| (BufferBlending.served() && createInfo.name().startsWith(Vitrail.MOD_ID));
	}

	@WrapOperation(method = "validatePipelineCreateInfo", require = 1,
			at = @At(value = "INVOKE",
					target = "Lcom/mojang/renderpearl/api/pipeline/SpvModule$Reflection$Descriptor;"
							+ "resourceType()I"))
	private static int vitrail$declaredKind(SpvModule.Reflection.Descriptor descriptor,
			Operation<Integer> original) {
		int kind = original.call(descriptor);
		if (kind == Spvc.SPVC_RESOURCE_TYPE_STORAGE_BUFFER) {
			return Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER;
		}

		if (kind == Spvc.SPVC_RESOURCE_TYPE_STORAGE_IMAGE) {
			return Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE;
		}

		return kind;
	}

	@WrapOperation(method = "validatePipelineCreateInfo", require = 1,
			at = @At(value = "INVOKE",
					target = "Lcom/mojang/renderpearl/api/pipeline/SpvModule$Reflection$Type;"
							+ "dimensions()I"))
	private static int vitrail$allowLineAndVolume(SpvModule.Reflection.Type type,
			Operation<Integer> original) {
		int dimensions = original.call(type);
		return dimensions == 0 || dimensions == 2 ? 1 : dimensions;
	}

	@Unique
	private static final ThreadLocal<Map<String, Integer>> VITRAIL$WRITTEN = new ThreadLocal<>();

	@WrapOperation(method = "validatePipelineCreateInfo", require = 2,
			at = @At(value = "INVOKE",
					target = "Lcom/mojang/renderpearl/frontend/shaders/PipelineValidator;"
							+ "generateSlotMap(Ljava/util/List;Ljava/lang/String;"
							+ "Lcom/mojang/renderpearl/api/pipeline/ShaderType;)"
							+ "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;"))
	private static Int2ObjectMap<?> vitrail$linkByName(
			List<SpvModule.Reflection.InterfaceVariable> variables, String stage, ShaderType type,
			Operation<Int2ObjectMap<?>> original) {
		if (!stage.startsWith(Vitrail.MOD_ID)) {
			return original.call(variables, stage, type);
		}

		if (type == ShaderType.VERTEX) {
			Map<String, Integer> written = new HashMap<>();
			for (SpvModule.Reflection.InterfaceVariable output : variables) {
				written.put(output.name(), output.location());
			}

			VITRAIL$WRITTEN.set(written);
		} else {
			Map<String, Integer> written = VITRAIL$WRITTEN.get();
			VITRAIL$WRITTEN.remove();
			if (written != null) {
				for (SpvModule.Reflection.InterfaceVariable input : variables) {
					Integer location = written.get(input.name());
					if (location != null) {
						input.location(location);
					}
				}
			}
		}

		return original.call(variables, stage, type);
	}
}
