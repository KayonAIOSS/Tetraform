package dev.tetraform.world;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import dev.tetraform.math.Vec4;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * What a player points at, in the terms every part of the game needs: the cell of their view it is drawn in, the 4D
 * block, the side of it, and the point on it.
 *
 * @param cell     the cell vanilla code on the client calls it
 * @param side     that side as the block's model has it (the model's north-south line runs along z or along W)
 * @param fz       how far along the model's north-south line the point is, 0 to 1 ({@code gz}: along world z)
 * @param alongZ   is the model's north-south line drawn along world z (else along W)?
 * @param mirrored is it drawn back to front?
 */
public record Aim4(BlockPos cell, BlockPos4 pos, Direction4 face, Direction side, float fx, float fy, float fz, float gz, boolean inside,
                   boolean alongZ, boolean mirrored) {

    public static Aim4 of(View4 v, View4.Hit h) {
        Vec4 at = v.toWorld(h.at().x, h.at().y, h.at().z);
        return new Aim4(h.cell(), h.pos(), h.face(), h.side(), (float) h.fx(), (float) h.fy(), (float) h.fz(),
                (float) Math.max(0, Math.min(1, at.z() - h.pos().z())), h.inside(), v.alongZ, v.mirrored);
    }

    /** The side as a direction in the block's own x, y, z layer (a side along W has none: its model side stands in). */
    public Direction layerSide() {
        Direction d = Behaviors4.dir3(face);
        return d != null ? d : side;
    }

    /** The hit as vanilla would report it in the block's own W layer. */
    public BlockHitResult inLayer() {
        return new BlockHitResult(new Vec3(pos.x() + fx, pos.y() + fy, pos.z() + gz), layerSide(), new BlockPos(pos.x(), pos.y(), pos.z()), inside);
    }

    /** The hit in the sideways slice, for a block that points along W. */
    public BlockHitResult sideways() {
        Direction d = AlongW.dir(face, true);
        return new BlockHitResult(new Vec3(pos.x() + fx, pos.y() + fy, pos.w() + (alongZ ? 0.5 : fz)), d != null ? d : Direction.UP,
                new BlockPos(pos.x(), pos.y(), pos.w()), inside);
    }

    /** Is this a side that the model doesn't have, because it looks along the horizontal axis the model isn't laid along? */
    public boolean crossways() {
        return face.axis >= 2 && face.axis != (alongZ ? 2 : 3);
    }

    /** A player's yaw as a block's model sees it. */
    public float modelYaw(float yaw) {
        return mirrored ? 180 - yaw : yaw;
    }

    public void write(ByteBuf b) {
        FriendlyByteBuf f = new FriendlyByteBuf(b);
        f.writeBlockPos(cell);
        f.writeVarInt(pos.x());
        f.writeVarInt(pos.y());
        f.writeVarInt(pos.z());
        f.writeVarInt(pos.w());
        f.writeByte(face.ordinal());
        f.writeByte(side.ordinal());
        f.writeFloat(fx);
        f.writeFloat(fy);
        f.writeFloat(fz);
        f.writeFloat(gz);
        f.writeByte((inside ? 1 : 0) | (alongZ ? 2 : 0) | (mirrored ? 4 : 0));
    }

    public static Aim4 read(ByteBuf b) {
        FriendlyByteBuf f = new FriendlyByteBuf(b);
        BlockPos cell = f.readBlockPos();
        BlockPos4 pos = new BlockPos4(f.readVarInt(), f.readVarInt(), f.readVarInt(), f.readVarInt());
        Direction4 face = Direction4.VALUES[Math.floorMod(f.readByte(), 8)];
        Direction side = Direction.values()[Math.floorMod(f.readByte(), 6)];
        float fx = unit(f.readFloat()), fy = unit(f.readFloat()), fz = unit(f.readFloat()), gz = unit(f.readFloat());
        int bits = f.readByte();
        return new Aim4(cell, pos, face, side, fx, fy, fz, gz, (bits & 1) != 0, (bits & 2) != 0, (bits & 4) != 0);
    }

    private static float unit(float v) {
        return v >= 0 && v <= 1 ? v : v > 1 ? 1 : 0;
    }
}
