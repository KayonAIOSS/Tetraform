package dev.tetraform.client;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Vec4;
import dev.tetraform.net.Net4;
import dev.tetraform.world.Aim4;
import dev.tetraform.world.View4;
import dev.tetraform.world.W4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

/**
 * What the crosshair is on. The answer goes where vanilla keeps it ({@code Minecraft.hitResult}), in view coordinates,
 * so vanilla's own mining, using and picking work on it, and so does every mod that asks what the player is looking at.
 * <p>
 * In a tilted view a block can be drawn narrower than a cell, or across two. So the targeted block, the one beside the
 * side it is looked at from, and the block being mined are remembered by the column they are drawn in, and vanilla
 * finds exactly them when it asks for "the block at this cell".
 */
public final class Pick4 {
    private Pick4() {}

    /** A column of view cells that stands for a column of 4D blocks (y is the same in both). */
    private record Column(int x, int z, int bx, int bz, int bw) {
        static Column of(BlockPos cell, BlockPos4 p) {
            return new Column(cell.getX(), cell.getZ(), p.x(), p.z(), p.w());
        }
    }

    private static Aim4 aim, mining;
    private static Column target, beside, mined;

    /** The block a view cell stands for because the player is pointing at it, or null. */
    public static BlockPos4 pinned(int x, int y, int z) {
        Column c = target;
        if (c != null && c.x == x && c.z == z) return new BlockPos4(c.bx, y, c.bz, c.bw);
        c = beside;
        if (c != null && c.x == x && c.z == z) return new BlockPos4(c.bx, y, c.bz, c.bw);
        c = mined;
        if (c != null && c.x == x && c.z == z) return new BlockPos4(c.bx, y, c.bz, c.bw);
        return null;
    }

    private static void point(Aim4 a, View4.Hit h) {
        aim = a;
        target = a == null ? null : Column.of(a.cell(), a.pos());
        Direction d = h == null ? null : h.viewSide();
        beside = d == null || d.getAxis() == Direction.Axis.Y ? null : Column.of(a.cell().relative(d), a.pos().relative(a.face()));
    }

    // ------------------------------------------------------------------ each frame

    /** Replaces vanilla's pick in a 4D level. */
    public static HitResult pick(LocalPlayer player, Entity camera, float pt) {
        View4 v = ClientState4.view();
        Vec3 eye = camera.getEyePosition(pt), look = camera.getViewVector(pt);
        double blocks = player.blockInteractionRange(), min = 0, reach = player.entityInteractionRange(), margin = 0;
        var range = player.getActiveItem().get(DataComponents.ATTACK_RANGE);
        if (range != null) {
            min = range.effectiveMinRange(player);
            reach = range.effectiveMaxRange(player);
            margin = range.hitboxMargin();
        }
        View4.Hit h = v.clip(eye, eye.add(look.scale(Math.max(blocks, reach))), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, CollisionContext.of(camera));
        double far = h == null ? Double.MAX_VALUE : h.at().distanceTo(eye);
        Entity best = null;
        Vec3 bestAt = null;
        double bd = Math.min(reach, far);
        AABB around = new AABB(eye, eye).inflate(reach + 2);
        for (Entity e : Minecraft.getInstance().level.entitiesForRendering()) {
            if (e == camera || e == player || e.isSpectator() || !e.isPickable() || e.isPassengerOfSameVehicle(camera)) continue;
            // a creature you see faded (off your slice) can still be hit, but the further off along the hidden axis, the smaller the target
            float a = EntityView4.alpha(e);
            if (a <= 0.02f) continue;
            double scale = a >= 0.999f || !(e instanceof LivingEntity) ? 1.0 : Math.max(0.12, a / 0.75 * 0.8);
            AABB box = drawnBox(e, pt, scale).inflate(e.getPickRadius() + margin);
            if (!box.intersects(around)) continue;
            Vec3 at = box.contains(eye) ? eye : box.clip(eye, eye.add(look.scale(bd))).orElse(null);
            if (at == null) continue;
            double d = at.distanceTo(eye);
            if (d <= bd && (d >= min - margin || range == null)) {
                bd = d;
                best = e;
                bestAt = at;
            }
        }
        if (best != null) {
            point(null, null);
            ClientState4.target = null;
            ClientState4.targetEntity = best;
            report(null);
            return new EntityHitResult(best, bestAt);
        }
        ClientState4.targetEntity = null;
        if (h == null || far > blocks) {
            point(null, null);
            ClientState4.target = null;
            report(null);
            Vec3 end = eye.add(look.scale(blocks));
            return BlockHitResult.miss(end, Direction.getApproximateNearest(look), BlockPos.containing(end));
        }
        ClientState4.target = h;
        Aim4 a = Aim4.of(v, h);
        point(a, h);
        report(a);
        return h.toVanilla();
    }

    /** An entity's box where it is drawn. */
    public static AABB drawnBox(Entity e, float pt, double scale) {
        double x = Mth.lerp(pt, e.xOld, e.getX()), y = Mth.lerp(pt, e.yOld, e.getY()), z = Mth.lerp(pt, e.zOld, e.getZ());
        double[] c = SliceManager.toRender(new Vec4(x, y, z, W4.get(e)));
        AABB b = e.getBoundingBox();
        double hx = b.getXsize() / 2 * scale, hy = b.getYsize() / 2 * scale, hz = b.getZsize() / 2 * scale;
        double my = y + (b.minY - e.getY()) + b.getYsize() / 2;
        return new AABB(c[0] - hx, my - hy, c[2] - hz, c[0] + hx, my + hy, c[2] + hz);
    }

    // ------------------------------------------------------------------ telling the server

    private static Aim4 sent;
    /** Self-test: a click on something the crosshair isn't on. */
    static Aim4 override;

    /** Which block the crosshair is on, whenever that changes (mods ask the server about it). */
    private static void report(Aim4 a) {
        if (a == null ? sent == null : sent != null && sent.cell().equals(a.cell()) && sent.pos().equals(a.pos())) return;
        sent = a;
        ClientPacketDistributor.sendToServer(a == null ? new Net4.Look4C2S(false, 0, 0, 0, 0, 0, 0, 0)
                : new Net4.Look4C2S(true, a.cell().getX(), a.cell().getY(), a.cell().getZ(), a.pos().x(), a.pos().y(), a.pos().z(), a.pos().w()));
    }

    /** What a cell and side in a packet mean. */
    private static Aim4 meant(BlockPos cell, Direction side) {
        if (override != null) return override;
        if (aim != null && aim.cell().equals(cell)) return aim;
        if (mining != null && mining.cell().equals(cell)) return mining;
        // some other code's idea of a block: the one drawn there
        View4 v = ClientState4.view();
        BlockPos4 p = v.cell(cell.getX(), cell.getY(), cell.getZ());
        Direction model = v.mirrored && side.getAxis() == Direction.Axis.Z ? side.getOpposite() : side;
        var face = switch (model) {
            case NORTH -> v.alongZ ? dev.tetraform.math.Direction4.NORTH : dev.tetraform.math.Direction4.KATA;
            case SOUTH -> v.alongZ ? dev.tetraform.math.Direction4.SOUTH : dev.tetraform.math.Direction4.ANA;
            case EAST -> dev.tetraform.math.Direction4.EAST;
            case WEST -> dev.tetraform.math.Direction4.WEST;
            case UP -> dev.tetraform.math.Direction4.UP;
            case DOWN -> dev.tetraform.math.Direction4.DOWN;
        };
        return new Aim4(cell, p, face, model, 0.5f, 0.5f, 0.5f, 0.5f, false, v.alongZ, v.mirrored);
    }

    /** Runs just before the client sends {@code packet}: one that names a block is preceded by which 4D block it is. */
    public static void beforeSend(Packet<?> packet) {
        if (!ClientState4.active || !ClientState4.hasPos) return;
        Aim4 a;
        if (packet instanceof ServerboundUseItemOnPacket u) {
            a = meant(u.hitResult().getBlockPos(), u.hitResult().getDirection());
        } else if (packet instanceof ServerboundPickItemFromBlockPacket p) {
            a = meant(p.pos(), Direction.UP);
        } else if (packet instanceof ServerboundPlayerActionPacket p) {
            switch (p.getAction()) {
                case START_DESTROY_BLOCK -> {
                    a = meant(p.getPos(), p.getDirection());
                    mining = a;
                    mined = Column.of(a.cell(), a.pos());
                }
                case STOP_DESTROY_BLOCK, ABORT_DESTROY_BLOCK, CHANGE_DESTROY_DIRECTION -> a = mining != null && mining.cell().equals(p.getPos()) ? mining : meant(p.getPos(), p.getDirection());
                default -> {
                    return;
                }
            }
        } else {
            return;
        }
        ClientPacketDistributor.sendToServer(new Net4.Aim4C2S(a));
    }

    /** Two blocks can be called by one cell in a tilted view: is the crosshair still on the one being mined? */
    public static boolean stillMining() {
        return !ClientState4.active || mining == null || aim == null || aim.pos().equals(mining.pos());
    }

    /** The 4D block being mined, or null. */
    public static BlockPos4 miningPos() {
        return mining == null ? null : mining.pos();
    }

    public static void reset() {
        point(null, null);
        mining = null;
        mined = null;
        sent = null;
        ClientState4.target = null;
        ClientState4.targetEntity = null;
    }

    // ------------------------------------------------------------------ block entities for mods that show them

    private static BlockEntity standIn;
    private static BlockPos4 standInPos;
    private static BlockState standInState;

    /** The block entity to show for a view cell: a stand-in when it is the targeted block, else null. */
    public static BlockEntity blockEntityAt(int x, int y, int z) {
        Aim4 a = aim;
        if (a == null || a.cell().getX() != x || a.cell().getY() != y || a.cell().getZ() != z) return null;
        BlockState s = ClientState4.LEVEL.getBlock(a.pos());
        if (!a.pos().equals(standInPos) || s != standInState) {
            standInPos = a.pos();
            standInState = s;
            standIn = null;
            if (s.getBlock() instanceof EntityBlock eb) {
                try {
                    standIn = eb.newBlockEntity(new BlockPos(x, y, z), s);
                    if (standIn != null) standIn.setLevel(Minecraft.getInstance().level);
                } catch (RuntimeException e) {
                    standIn = null;
                }
            }
        }
        return standIn;
    }
}
