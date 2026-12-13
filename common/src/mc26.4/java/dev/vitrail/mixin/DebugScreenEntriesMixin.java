package dev.vitrail.mixin;

import dev.vitrail.screen.VitrailDebugEntry;

import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Puts {@link VitrailDebugEntry} into the 26.4 F3 screen's built-in client registry at the tail of
 * {@link DebugScreenEntries#bootstrap}.
 */
@Mixin(DebugScreenEntries.class)
public abstract class DebugScreenEntriesMixin {

	@Inject(method = "bootstrap", at = @At("TAIL"), require = 0)
	private static void vitrail$register(WritableRegistry<DebugScreenEntry> registry, CallbackInfo ci) {
		Registry.register(registry, VitrailDebugEntry.KEY, new VitrailDebugEntry());
	}
}
