package dev.vitrail.mixin;

import dev.vitrail.screen.VitrailDebugEntry;

import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.client.gui.components.debug.DebugScreenEntryList;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/**
 * Shows {@link VitrailDebugEntry} on the F3 overlay by default in 26.4, where
 * {@link DebugScreenEntryList} keys statuses by {@link ResourceKey}.
 */
@Mixin(DebugScreenEntryList.class)
public abstract class DebugScreenEntryListMixin {

	@Shadow
	@Final
	private Map<ResourceKey<DebugScreenEntry>, DebugScreenEntryStatus> allStatuses;

	@Inject(method = "rebuildCurrentList", at = @At("HEAD"), require = 0)
	private void vitrail$showByDefault(CallbackInfo ci) {
		this.allStatuses.putIfAbsent(VitrailDebugEntry.KEY, DebugScreenEntryStatus.IN_OVERLAY);
	}
}
