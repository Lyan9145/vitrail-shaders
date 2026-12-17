package dev.vitrail.mixin;

import dev.vitrail.glsl.EntityVertex;
import dev.vitrail.glsl.MovingBlockVertex;
import dev.vitrail.mixin.access.ByteBufferBuilderAccessor;
import dev.vitrail.render.EntityFrame;
import dev.vitrail.render.EntityIdentifiers;
import dev.vitrail.render.EntityMesh;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.blaze3d.PrimitiveTopology;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Writes the three elements this engine appends onto every vertex of the entity mesh that does not
 * come from Sodium, since nothing in the game will, and the ones a moving block's mesh adds.
 * <p>
 * <strong>A moving block comes by this road alone.</strong> Its format is not the game's block one,
 * so {@code BufferBuilder}'s own fast path and Sodium's {@code putBakedQuad}, which both ask for the
 * block format by identity, step aside, and every quad reaches the setters through
 * {@code beginVertex}, the Fabric renderer API's own quads included.
 * <p>
 * <strong>The builder knows seven elements and none of ours is one of them.</strong>
 * {@code BufferBuilder} holds its elements in an array indexed by a semantic id, seven names long
 * ({@code BufferBuilder:39}), and {@code beginElement} takes that id rather than an element; an
 * eighth is filled by nobody and, for the same reason, missed by nobody either, its
 * {@code endLastVertex} weighing the same seven. So the bytes are reserved with the vertex and left
 * as whatever the arena last held there, which is why this is not optional: the pack's stage reads
 * them.
 * <p>
 * <strong>On {@code beginVertex} and not on {@code addVertex}, because there are two roads into a
 * vertex and only one of them is the second.</strong> The game writes an entity vertex through a
 * fast path of its own, eleven arguments and literal offsets ({@code BufferBuilder:297-306}), and
 * everything else through the eleven setters. Both begin the vertex here, and this is also where the
 * pointer to write at is handed out.
 * <p>
 * <strong>Two of the three belong to the POLYGON, and a polygon is only finished one vertex
 * late.</strong> The middle of the sprite is the mean of the corners' texture coordinates and the
 * tangent comes off three corners at once, so neither can be written where its own vertex begins:
 * the corners after it do not exist yet, and the corner in hand is nothing but a reserved stretch of
 * arena. So each vertex leaves its offset behind, and the polygon is filled in at the first moment
 * its last corner is known to be whole, which is the next {@code beginVertex} or {@code build}.
 * <p>
 * <strong>Those two callers and not {@code endLastVertex}, which is where Iris does the same
 * work</strong> ({@code mixin/vertices/MixinBufferBuilder.iris$beforeNext}) and which both of them
 * call. Sodium's {@code push} writes a whole run without ever beginning a vertex and leaves
 * {@code vertexPointer} on the last of them, so a hook there counts a corner belonging to no polygon
 * of this builder's; Iris carries a {@code skipEndVertexOnce} flag for exactly that, and taking the
 * callers instead leaves nothing to skip. A run pushed between two polygons is then simply invisible
 * here, which is right: {@link dev.vitrail.sodium.EntityMeshSerializer} has already filled it.
 * <p>
 * <strong>Offsets and not pointers.</strong> {@code ByteBufferBuilder.reserve} grows the arena with
 * a {@code realloc} when the next vertex would not fit, and every pointer handed out before that
 * moves with it. {@link ByteBufferBuilderAccessor} is where the base is asked for again.
 * <p>
 * Four shorts and not one long for the identifiers: {@code MemoryUtil} writes in the machine's own
 * order, so a short at a time lands each lane where the format put it whichever way round the
 * machine is, where a long would swap them on a big endian one. The fourth lane is written too, at
 * nought: it is a lane of the element like the other three and leaving it would hand a stage that
 * reads the whole element whatever the arena held.
 */
@Mixin(BufferBuilder.class)
public abstract class BufferBuilderMixin {

	@Shadow
	@Final
	private VertexFormat format;

	@Shadow
	@Final
	private ByteBufferBuilder buffer;

	/**
	 * Where the middle of the sprite starts inside a vertex of this builder, or minus one when this
	 * builder is building neither the entity mesh nor a moving block's. Taken once in the
	 * constructor, the format of a builder being final, and it is the gate for all of this: the
	 * offsets below are elements of the same format and stand or fall with it.
	 */
	@Unique
	private int vitrail$midTexCoord;

	/** Where the identifiers start, or minus one on a moving block's mesh, which has none. */
	@Unique
	private int vitrail$identifiers;

	/**
	 * Where {@code at_midBlock} starts, or minus one on the entity mesh, which has none. Its being
	 * there is also what says the builder is a moving block's and so owes the face normal back.
	 */
	@Unique
	private int vitrail$midBlock;

	@Unique
	private int vitrail$tangent;

	@Unique
	private int vitrail$position;

	@Unique
	private int vitrail$texCoord;

	@Unique
	private int vitrail$normal;

	/**
	 * How many corners a polygon of this builder has, or nought where its topology draws none that
	 * can be walked: a strip and a fan share corners with their neighbours, so there is no place a
	 * polygon begins. Those keep the stand-in every vertex is written with. Iris reads the same two
	 * topologies and no others.
	 */
	@Unique
	private int vitrail$corners;

	/** Scratch for reading up to 4 corners (20 floats) + face normal (3 floats), zero alloc per builder. */
	@Unique
	private static final ThreadLocal<float[]> VITRAIL$SCRATCH =
			ThreadLocal.withInitial(() -> new float[23]);

	/** Cached element offsets for the two extended formats Vitrail builds. */
	@Unique
	private static volatile int @Nullable [] vitrail$entityOffsets;
	@Unique
	private static volatile int @Nullable [] vitrail$movingOffsets;

	/** Where the corners of the polygon in hand begin, from the arena's own base. */
	@Unique
	private long vitrail$c0;
	@Unique
	private long vitrail$c1;
	@Unique
	private long vitrail$c2;
	@Unique
	private long vitrail$c3;

	/** How many of those are written and whole. */
	@Unique
	private int vitrail$written;

	@Inject(method = "<init>", at = @At("RETURN"), require = 1)
	@SuppressWarnings("ReferenceEquality")
	private void vitrail$findElements(ByteBufferBuilder buffer, PrimitiveTopology topology,
			VertexFormat format, CallbackInfo callback) {
		this.vitrail$midTexCoord = -1;
		// Only Vitrail's two extended formats ever carry MID_TEX_COORD. Comparing by reference
		// rejects every vanilla/GUI/particle/text builder in two pointer comparisons with zero
		// element-map walks and zero heap allocations.
		int[] offsets;
		if (format == EntityMesh.format()) {
			offsets = vitrail$entityOffsets;
			if (offsets == null) {
				offsets = vitrail$resolveOffsets(format);
				vitrail$entityOffsets = offsets;
			}
		} else if (format == EntityMesh.movingBlockFormat()) {
			offsets = vitrail$movingOffsets;
			if (offsets == null) {
				offsets = vitrail$resolveOffsets(format);
				vitrail$movingOffsets = offsets;
			}
		} else {
			return;
		}

		if (offsets[0] < 0) {
			return;
		}

		this.vitrail$midTexCoord = offsets[0];
		this.vitrail$tangent = offsets[1];
		this.vitrail$position = offsets[2];
		this.vitrail$texCoord = offsets[3];
		this.vitrail$normal = offsets[4];
		this.vitrail$identifiers = offsets[5];
		this.vitrail$midBlock = offsets[6];
		this.vitrail$corners = switch (topology) {
			case QUADS -> 4;
			case TRIANGLES -> 3;
			default -> 0;
		};
	}

	@Unique
	private static int[] vitrail$resolveOffsets(VertexFormat format) {
		int midTexCoord = vitrail$offsetOf(format, EntityVertex.MID_TEX_COORD);
		int tangent = vitrail$offsetOf(format, EntityVertex.TANGENT);
		int position = vitrail$offsetOf(format, "Position");
		int texCoord = vitrail$offsetOf(format, "UV0");
		int normal = vitrail$offsetOf(format, "Normal");
		if (midTexCoord < 0 || tangent < 0 || position < 0 || texCoord < 0 || normal < 0) {
			return new int[] {-1, -1, -1, -1, -1, -1, -1};
		}

		return new int[] {
				midTexCoord, tangent, position, texCoord, normal,
				vitrail$offsetOf(format, EntityVertex.IDENTIFIERS),
				vitrail$offsetOf(format, MovingBlockVertex.MID_BLOCK)
		};
	}

	/**
	 * The identifiers, and the stand-in for the two the polygon owes.
	 * <p>
	 * The stand-in is written on every vertex and not only where a polygon will never come: what
	 * fills the two in runs one vertex late, so a buffer whose last polygon is a corner short would
	 * hand the pack whatever the arena held there. Nought for the middle of the sprite and an axis
	 * for the tangent, which are the two values {@code VertexPrologue} hands a mesh carrying neither,
	 * and the axis is not a nicety: a tangent of nought normalises to a NaN that reaches the colour.
	 * A moving block's {@code at_midBlock} takes nought the same way until its polygon is whole.
	 */
	@Inject(method = "beginVertex", at = @At("RETURN"), require = 1)
	private void vitrail$writeVertex(CallbackInfoReturnable<Long> callback) {
		if (this.vitrail$midTexCoord < 0) {
			return;
		}

		// Before anything of this vertex is recorded, and it has to be here: the vertex that just
		// ended is the last corner of the polygon in hand, so this is the first moment all of it is
		// written.
		vitrail$fill();

		long pointer = callback.getReturnValueJ();
		if (this.vitrail$identifiers >= 0) {
			long identifiers = pointer + this.vitrail$identifiers;
			MemoryUtil.memPutShort(identifiers, (short) EntityIdentifiers.entity());
			MemoryUtil.memPutShort(identifiers + 2L, (short) EntityIdentifiers.blockEntity());
			MemoryUtil.memPutShort(identifiers + 4L, (short) EntityIdentifiers.item());
			MemoryUtil.memPutShort(identifiers + 6L, (short) 0);
		}

		if (this.vitrail$midBlock >= 0) {
			MemoryUtil.memPutInt(pointer + this.vitrail$midBlock, 0);
		}

		MemoryUtil.memPutFloat(pointer + this.vitrail$midTexCoord, 0.0F);
		MemoryUtil.memPutFloat(pointer + this.vitrail$midTexCoord + 4L, 0.0F);
		MemoryUtil.memPutInt(pointer + this.vitrail$tangent, EntityFrame.FLAT);

		if (this.vitrail$corners > 0) {
			long offset = pointer - ((ByteBufferBuilderAccessor) this.buffer).vitrail$pointer();
			switch (this.vitrail$written++) {
				case 0 -> this.vitrail$c0 = offset;
				case 1 -> this.vitrail$c1 = offset;
				case 2 -> this.vitrail$c2 = offset;
				default -> this.vitrail$c3 = offset;
			}
		}
	}

	/**
	 * The last polygon of the buffer, which no {@code beginVertex} follows.
	 * <p>
	 * At the head, ahead of {@code endLastVertex} and of the mesh being taken: a caller has written
	 * its last vertex whole by the time it asks for the mesh, and everything past this point only
	 * reads.
	 */
	@Inject(method = "build", at = @At("HEAD"), require = 1)
	private void vitrail$finishPolygon(CallbackInfoReturnable<MeshData> callback) {
		if (this.vitrail$midTexCoord >= 0) {
			vitrail$fill();
		}
	}

	/**
	 * The middle of the sprite and the tangent onto every corner of the polygon in hand, once all of
	 * its corners are written. Silent where there is no whole polygon to fill, which is every vertex
	 * but the one that follows a polygon's last.
	 */
	@Unique
	private void vitrail$fill() {
		int corners = this.vitrail$corners;
		if (corners == 0 || this.vitrail$written < corners) {
			return;
		}

		this.vitrail$written = 0;
		long base = ((ByteBufferBuilderAccessor) this.buffer).vitrail$pointer();
		float[] read = VITRAIL$SCRATCH.get();
		long v0 = base + this.vitrail$c0;
		long v1 = base + this.vitrail$c1;
		long v2 = base + this.vitrail$c2;
		long v3 = corners == 4 ? base + this.vitrail$c3 : 0L;

		int posOff = this.vitrail$position;
		int uvOff = this.vitrail$texCoord;
		read[0] = MemoryUtil.memGetFloat(v0 + posOff);
		read[1] = MemoryUtil.memGetFloat(v0 + posOff + 4L);
		read[2] = MemoryUtil.memGetFloat(v0 + posOff + 8L);
		read[3] = MemoryUtil.memGetFloat(v0 + uvOff);
		read[4] = MemoryUtil.memGetFloat(v0 + uvOff + 4L);

		read[5] = MemoryUtil.memGetFloat(v1 + posOff);
		read[6] = MemoryUtil.memGetFloat(v1 + posOff + 4L);
		read[7] = MemoryUtil.memGetFloat(v1 + posOff + 8L);
		read[8] = MemoryUtil.memGetFloat(v1 + uvOff);
		read[9] = MemoryUtil.memGetFloat(v1 + uvOff + 4L);

		read[10] = MemoryUtil.memGetFloat(v2 + posOff);
		read[11] = MemoryUtil.memGetFloat(v2 + posOff + 4L);
		read[12] = MemoryUtil.memGetFloat(v2 + posOff + 8L);
		read[13] = MemoryUtil.memGetFloat(v2 + uvOff);
		read[14] = MemoryUtil.memGetFloat(v2 + uvOff + 4L);

		float midU = read[3] + read[8] + read[13];
		float midV = read[4] + read[9] + read[14];
		if (corners == 4) {
			read[15] = MemoryUtil.memGetFloat(v3 + posOff);
			read[16] = MemoryUtil.memGetFloat(v3 + posOff + 4L);
			read[17] = MemoryUtil.memGetFloat(v3 + posOff + 8L);
			read[18] = MemoryUtil.memGetFloat(v3 + uvOff);
			read[19] = MemoryUtil.memGetFloat(v3 + uvOff + 4L);
			midU = (midU + read[18]) * 0.25F;
			midV = (midV + read[19]) * 0.25F;
		} else {
			midU /= 3.0F;
			midV /= 3.0F;
		}

		int midBlockOff = this.vitrail$midBlock;
		if (midBlockOff >= 0) {
			MemoryUtil.memPutInt(v0 + midBlockOff, vitrail$midBlock(read[0], read[1], read[2]));
			MemoryUtil.memPutInt(v1 + midBlockOff, vitrail$midBlock(read[5], read[6], read[7]));
			MemoryUtil.memPutInt(v2 + midBlockOff, vitrail$midBlock(read[10], read[11], read[12]));
			if (corners == 4) {
				MemoryUtil.memPutInt(v3 + midBlockOff, vitrail$midBlock(read[15], read[16], read[17]));
			}
		}

		if (corners == 4) {
			vitrail$fillQuad(v0, v1, v2, v3, read, midU, midV);
			return;
		}

		vitrail$writeTriangleCorner(v0, read, midU, midV);
		vitrail$writeTriangleCorner(v1, read, midU, midV);
		vitrail$writeTriangleCorner(v2, read, midU, midV);
	}

	@Unique
	private void vitrail$writeTriangleCorner(long vertex, float[] read, float midU, float midV) {
		int normal = MemoryUtil.memGetInt(vertex + this.vitrail$normal);
		vitrail$write(vertex, midU, midV, EntityFrame.tangent(EntityFrame.unpack(normal, 0),
				EntityFrame.unpack(normal, 1), EntityFrame.unpack(normal, 2), true,
				read[0], read[1], read[2], read[3], read[4],
				read[5], read[6], read[7], read[8], read[9],
				read[10], read[11], read[12], read[13], read[14]));
	}

	/**
	 * The same for a quad, whose tangent is measured against a normal taken from its own corners
	 * rather than read off one of them, exactly as Iris measures it
	 * ({@code MixinBufferBuilder.fillExtendedData}, {@code NormalHelper.computeFaceNormal} then
	 * {@code computeTangent} on what it gives).
	 * <p>
	 * <strong>The normal itself is left as the game wrote it, and Iris writes its own back.</strong>
	 * A divergence, and what it works around is that this engine has no moment to hang the write-back
	 * on. Iris does it only inside the level render ({@code MixinBufferBuilder.java:244},
	 * {@code recalculateNormal = ImmediateState.isRenderingLevel}, under a comment at {@code :243}
	 * naming an item batching mod), and outside it the question never arises because it does not
	 * extend the format there at all ({@code MixinBufferBuilder.java:98} and
	 * {@code MixinRenderPipeline.java:26}, both on the same flag). This engine settles its format
	 * once and binds it wherever the game declares the entity one,
	 * {@link dev.vitrail.render.EntityMesh#settle()} saying why it cannot be read live and
	 * {@link dev.vitrail.mixin.RenderPipelineMixin} doing the binding, so a write-back here would
	 * reach geometry Iris never touches, an item drawn into an inventory screen among it.
	 * <p>
	 * <strong>A moving block's mesh does get the write-back, which is Iris's answer there.</strong>
	 * Its format is bound for the three pipelines only {@code MovingBlockFeatureRenderer} draws with,
	 * inside the level, so the flag Iris tests is true wherever this runs. It matters there where it
	 * would not for a cuboid: the game writes a baked quad the normal of its nominal face
	 * ({@code VertexConsumer.putBakedQuad}, {@code quad.direction()}), which a rotated element of a
	 * block model does not face. The positions read are the ones the builder was handed, after the
	 * submit's pose and before any projection, so this engine's reversed depth never reaches the
	 * cross product, and the diagonals are taken in Iris's order, which turns outward on the game's
	 * counter-clockwise quads in both engines. The fourth byte is nought, as {@code NormI8.pack}
	 * writes it there.
	 * <p>
	 * <strong>What it costs is the handedness and not the direction.</strong> The corners are not
	 * flattened onto this normal's plane here, so it reaches {@code EntityFrame.tangent} for one
	 * thing only, the sign in the fourth component. A quad whose corners were given a normal that is
	 * not the face's therefore keeps a tangent pointing the right way and may get that sign turned
	 * over, which is a bump lighting as a dent. No entity geometry of the game reaches this road in
	 * that state: a {@code ModelPart} cuboid does not come this way at all, Sodium's
	 * {@code CubeMixin} taking it, and a baked quad carries one normal over its four corners.
	 * <p>
	 * A quad of no area falls back on the normal of its first corner: corners lying on a line have no
	 * normal to give, and normalising nought is a NaN that would travel into the colour through the
	 * whole tangent frame. {@code EntityFrame.faceNormal} is what refuses, and Iris has no such
	 * branch: {@code NormalHelper.computeFaceNormalManual:85-91} normalises whatever the cross
	 * product gave. It costs a degenerate quad a tangent measured against a corner normal rather than
	 * a NaN, and the game draws no such quad here.
	 */
	@Unique
	private void vitrail$fillQuad(long v0, long v1, long v2, long v3, float[] read, float midU,
			float midV) {
		float fx;
		float fy;
		float fz;
		if (!EntityFrame.faceNormal(read, 20, read[0], read[1], read[2], read[5], read[6], read[7],
				read[10], read[11], read[12], read[15], read[16], read[17])) {
			int given = MemoryUtil.memGetInt(v0 + this.vitrail$normal);
			fx = EntityFrame.unpack(given, 0);
			fy = EntityFrame.unpack(given, 1);
			fz = EntityFrame.unpack(given, 2);
		} else {
			fx = read[20];
			fy = read[21];
			fz = read[22];
			if (this.vitrail$midBlock >= 0) {
				int normal = EntityFrame.pack(fx, fy, fz, 0.0F);
				int normalOff = this.vitrail$normal;
				MemoryUtil.memPutInt(v0 + normalOff, normal);
				MemoryUtil.memPutInt(v1 + normalOff, normal);
				MemoryUtil.memPutInt(v2 + normalOff, normal);
				MemoryUtil.memPutInt(v3 + normalOff, normal);
			}
		}

		int tangent = EntityFrame.tangent(fx, fy, fz, false,
				read[0], read[1], read[2], read[3], read[4],
				read[5], read[6], read[7], read[8], read[9],
				read[10], read[11], read[12], read[13], read[14]);
		vitrail$write(v0, midU, midV, tangent);
		vitrail$write(v1, midU, midV, tangent);
		vitrail$write(v2, midU, midV, tangent);
		vitrail$write(v3, midU, midV, tangent);
	}

	/** One corner's share of what the polygon worked out. */
	@Unique
	private void vitrail$write(long vertex, float midU, float midV, int tangent) {
		MemoryUtil.memPutFloat(vertex + this.vitrail$midTexCoord, midU);
		MemoryUtil.memPutFloat(vertex + this.vitrail$midTexCoord + 4L, midV);
		MemoryUtil.memPutInt(vertex + this.vitrail$tangent, tangent);
	}

	/**
	 * A moving block's {@code at_midBlock} at one corner, which is Iris's word for it
	 * ({@code vertices/ExtendedDataHelper.computeMidBlock}, written from
	 * {@code MixinBufferBuilder.iris$fillPerVertexData}): the offset from the corner to the middle of
	 * the block at the local position a block was opened at, in sixty-fourths truncated into a byte
	 * each, and the block's light emission in the fourth.
	 * <p>
	 * Nothing opens a block around a moving one there, so the local position is the nought and the
	 * emission the minus one its fields are declared with, and the offset is taken from the origin of
	 * the space the corner was written in rather than from the block's middle. That is what a pack
	 * reads under Iris and what it reads here, the corner being the same float in both engines.
	 */
	@Unique
	private static int vitrail$midBlock(float x, float y, float z) {
		return ((int) ((0.5F - x) * 64.0F) & 0xFF) | (((int) ((0.5F - y) * 64.0F) & 0xFF) << 8)
				| (((int) ((0.5F - z) * 64.0F) & 0xFF) << 16) | (0xFF << 24);
	}

	/** Where one element starts inside a vertex of {@code format}, or minus one where it has none. */
	@Unique
	private static int vitrail$offsetOf(VertexFormat format, String element) {
		VertexFormatElement found = format.getElement(element);

		return found == null ? -1 : found.offset();
	}
}
