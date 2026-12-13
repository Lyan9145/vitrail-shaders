package dev.vitrail.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.GlslCompiler;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import dev.vitrail.cache.ModuleCache;
import dev.vitrail.glsl.LoadClock;
import dev.vitrail.render.PackNames;
import dev.vitrail.render.RawLocals;
import dev.vitrail.render.ShaderDebugInfo;
import net.minecraft.client.renderer.ShaderDefines;
import org.lwjgl.util.shaderc.Shaderc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.ByteBuffer;
import java.util.Map;

/**
 * Gives the compiler's output its zeroes before anything reflects it, decides whether shaderc
 * writes debug information, caches compiled SPIR-V on disk, and clocks what a module costs.
 * <p>
 * The 26.4 half: {@code GlslCompiler.compileToSpv} now returns the raw SPIR-V {@link ByteBuffer}
 * and takes {@link DeviceInfo}; {@code SPIRVModuleMixin} narrows sampler reach when the module is
 * constructed from that buffer.
 */
@Mixin(GlslCompiler.class)
public abstract class GlslCompilerMixin {

	@WrapOperation(method = "createBaseShaderOptions", require = 1,
			at = @At(value = "INVOKE",
					target = "Lorg/lwjgl/util/shaderc/Shaderc;"
							+ "shaderc_compile_options_set_generate_debug_info(J)V"))
	private void vitrail$skipDebugInfo(long options, Operation<Void> original) {
		ShaderDebugInfo.announce();
		if (ShaderDebugInfo.asked()) {
			original.call(options);
		}
	}

	@WrapOperation(method = "compileToSpv", require = 1,
			at = @At(value = "INVOKE",
					target = "Lcom/mojang/blaze3d/pipeline/GlslCompiler;"
							+ "createBaseShaderOptions(Lcom/mojang/renderpearl/api/device/DeviceInfo;)J"))
	private long vitrail$legacyOptions(GlslCompiler compiler, DeviceInfo deviceInfo,
			Operation<Long> original, @Local(argsOnly = true, ordinal = 0) String name) {
		long options = original.call(compiler, deviceInfo);
		if (RawLocals.ours(debugName(name))) {
			Shaderc.shaderc_compile_options_set_auto_map_locations(options, true);
			Shaderc.shaderc_compile_options_add_macro_definition(options, "gl_VertexID",
					"gl_VertexIndex");
			Shaderc.shaderc_compile_options_add_macro_definition(options, "gl_InstanceID",
					"gl_InstanceIndex");
		}

		return options;
	}

	@WrapMethod(method = "compileToSpv", require = 1)
	private ByteBuffer vitrail$module(String name, String source, ShaderType type,
			ShaderDefines defines, ShaderSource shaderSource, DeviceInfo deviceInfo,
			Operation<ByteBuffer> original) {
		long began = System.nanoTime();
		RawLocals.begin();
		try {
			String filename = debugName(name);
			String key = ModuleCache.keyOf(source, type.name(), vitrail$defines(defines));
			ByteBuffer served = ModuleCache.lookup(key);
			if (served != null) {
				return served;
			}

			ModuleCache.building(filename);
			ByteBuffer compiled = original.call(name, source, type, defines, shaderSource,
					deviceInfo);
			ByteBuffer patched = PackNames.patch(filename, RawLocals.patch(filename, compiled));
			ModuleCache.store(key, patched);

			return patched;
		} finally {
			RawLocals.end();
			LoadClock.module(System.nanoTime() - began);
		}
	}

	@Unique
	private static String vitrail$defines(ShaderDefines defines) {
		StringBuilder described = new StringBuilder();
		defines.values().entrySet().stream()
				.sorted(Map.Entry.comparingByKey())
				.forEach(define -> described.append(define.getKey()).append('=')
						.append(define.getValue()).append('\n'));
		defines.flags().stream().sorted().forEach(flag -> described.append(flag).append('\n'));

		return described.toString();
	}

	@Unique
	private static String debugName(String name) {
		return name.replace('/', '_').replace(':', '_');
	}
}
