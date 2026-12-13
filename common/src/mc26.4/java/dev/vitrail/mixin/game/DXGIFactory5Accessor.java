package dev.vitrail.mixin.game;

import com.mojang.renderpearl.util.dx.dxgi.DXGIFactory5;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.lang.foreign.MemorySegment;

/** Constructs a {@link DXGIFactory5} wrapper around an upgraded Streamline COM pointer. */
@Mixin(DXGIFactory5.class)
public interface DXGIFactory5Accessor {

	@Invoker("<init>")
	static DXGIFactory5 vitrail$wrap(MemorySegment address) {
		throw new AssertionError();
	}
}
