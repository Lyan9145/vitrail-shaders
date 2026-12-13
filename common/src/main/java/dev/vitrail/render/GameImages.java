package dev.vitrail.render;

import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.resources.Identifier;

/**
 * Names the image a draw really binds, by asking the game which of its own textures that view
 * belongs to, and hands out the one the game holds under a name, for a pack that binds it live.
 */
final class GameImages {

	private GameImages() {
	}

	/**
	 * What to call the image behind a view, which is its identifier wherever the game holds one.
	 *
	 * @param view the image bound, or null where the pass has none of its own
	 */
	static String name(GpuTextureView view) {
		if (view == null) {
			return "one white pixel, this pass having no image of its own";
		}

		String size = view.getWidth(0) + "x" + view.getHeight(0);
		Identifier id = GraphicsApi.textureIdOf(view);
		if (id != null) {
			return id + ", " + size;
		}

		return "an image the game does not hold, " + size;
	}

	/**
	 * The view of the texture the game holds under that name, or of its missing texture where it
	 * holds none, for a pack texture bound live.
	 */
	static GpuTextureView held(Identifier location) {
		return GraphicsApi.heldTextureView(location);
	}
}
