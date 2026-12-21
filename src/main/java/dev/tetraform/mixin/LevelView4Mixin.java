package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.Tetraform;
import dev.tetraform.world.Access4;
import dev.tetraform.world.AlongW;
import dev.tetraform.world.Pistons4;
import dev.tetraform.world.ViewHooks4;
import dev.tetraform.world.View4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Collision, ray casts and entity searches in a 4D level. Vanilla code that runs in a viewer's space (the local player,
 * the camera, particles) gets the exact shapes that are drawn there from {@link View4}; code that runs in a W slice
 * (a mob, a block, a hopper) only finds entities that are in that slice. Outside a 4D level nothing changes.
 */
@Mixin(Level.class)
public abstract class LevelView4Mixin implements LevelAccessor {
    private Access4.Mapper tetraform$mapper() {
        Level self = (Level) (Object) this;
        return Tetraform.is4D(self) ? Access4.current(self) : null;
    }

    private View4 tetraform$view() {
        Access4.Mapper m = tetraform$mapper();
        return m == null ? null : m.view();
    }

    @Override
    public Iterable<VoxelShape> getBlockCollisionsFromContext(CollisionContext source, AABB box) {
        Access4.Mapper m = tetraform$mapper();
        if (m != null && m.ghost()) return List.of();
        View4 v = m == null ? null : m.view();
        if (v != null) return v.solids(source, box, false).stream().map(View4.Solid::shape).toList();
        return () -> new BlockCollisions<>(this, source, box, false, (p, shape) -> shape);
    }

    @Override
    public boolean collidesWithSuffocatingBlock(Entity source, AABB box) {
        View4 v = tetraform$view();
        if (v != null) return !v.solids(CollisionContext.empty(), box, true).isEmpty();
        return LevelAccessor.super.collidesWithSuffocatingBlock(source, box);
    }

    @Override
    public Optional<BlockPos> findSupportingBlock(Entity source, AABB box) {
        View4 v = tetraform$view();
        if (v == null) return LevelAccessor.super.findSupportingBlock(source, box);
        Vec3 at = source.position();
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (View4.Solid s : v.solids(CollisionContext.of(source), box, false)) {
            // the cell of this block nearest the feet
            AABB b = s.shape().bounds();
            double x = Math.max(b.minX, Math.min(b.maxX - 1.0E-6, at.x)), z = Math.max(b.minZ, Math.min(b.maxZ - 1.0E-6, at.z));
            double d = (x - at.x) * (x - at.x) + (z - at.z) * (z - at.z);
            if (d < bd) {
                bd = d;
                best = BlockPos.containing(x, s.pos().y(), z);
            }
        }
        return Optional.ofNullable(best);
    }

    @Override
    public boolean containsAnyLiquid(AABB box) {
        View4 v = tetraform$view();
        return v != null ? v.anyLiquid(box) : LevelAccessor.super.containsAnyLiquid(box);
    }

    @Override
    public BlockHitResult clip(ClipContext c) {
        View4 v = tetraform$view();
        if (v == null) return LevelAccessor.super.clip(c);
        var a = (ClipContextAccessor) c;
        View4.Hit h = v.clip(c.getFrom(), c.getTo(), a.tetraform$block(), a.tetraform$fluid(), a.tetraform$context());
        if (h == null) {
            Vec3 back = c.getFrom().subtract(c.getTo());
            return BlockHitResult.miss(c.getTo(), Direction.getApproximateNearest(back.x, back.y, back.z), BlockPos.containing(c.getTo()));
        }
        ViewHooks4.clipped(h);
        return h.toVanilla();
    }

    @Override
    public boolean isUnobstructed(Entity source, VoxelShape shape) {
        Access4.Mapper m = tetraform$mapper();
        if (m == null || shape.isEmpty()) return LevelAccessor.super.isUnobstructed(source, shape);
        return ViewHooks4.unobstructed((Level) (Object) this, m, source, shape);
    }

    /** In a sideways slice an area's z is W: look there, in the one layer of z the slice is. */
    @WrapMethod(method = "getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;")
    private List<Entity> tetraform$inSideways(Entity except, AABB box, Predicate<? super Entity> selector, Operation<List<Entity>> original) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        if (m == null || !tetraform$sideways(m)) return original.call(except, box, selector);
        return original.call(except, Pistons4.layer(box, m), (Predicate<Entity>) e -> Pistons4.sideBox(e).intersects(box) && ((Predicate<Entity>) selector).test(e));
    }

    @WrapMethod(method = "getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;Ljava/util/List;I)V")
    private <T extends Entity> void tetraform$inSidewaysTyped(net.minecraft.world.level.entity.EntityTypeTest<Entity, T> type, AABB box, Predicate<? super T> selector,
                                                              List<? super T> out, int max, Operation<Void> original) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        if (m == null || !tetraform$sideways(m)) original.call(type, box, selector, out, max);
        else original.call(type, Pistons4.layer(box, m), (Predicate<T>) e -> Pistons4.sideBox(e).intersects(box) && ((Predicate<T>) selector).test(e), out, max);
    }

    @ModifyVariable(method = "getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;",
            at = @At("HEAD"), argsOnly = true)
    private Predicate<? super Entity> tetraform$sameSlice(Predicate<? super Entity> selector) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        // code that looks around on the player's screen (Jade) only finds what is drawn where it looks
        if (m == null) return tetraform$view() == null || !((Level) (Object) this).isClientSide() ? selector : e -> ViewHooks4.drawnInPlace.test(e) && ((Predicate<Entity>) selector).test(e);
        return e -> Access4.findable(m, e) && ((Predicate<Entity>) selector).test(e);
    }

    @ModifyVariable(method = "getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;Ljava/util/List;I)V",
            at = @At("HEAD"), argsOnly = true)
    private <T extends Entity> Predicate<? super T> tetraform$sameSliceTyped(Predicate<? super T> selector) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        return m == null ? selector : e -> Access4.findable(m, e) && ((Predicate<T>) selector).test(e);
    }

    // ------------------------------------------------------------------ redstone from the two sides vanilla can't see

    private dev.tetraform.math.BlockPos4 tetraform$cell(Access4.Mapper m, BlockPos pos) {
        return m.at(pos.getX(), pos.getY(), pos.getZ());
    }

    private static boolean tetraform$sideways(Access4.Mapper m) {
        return !Double.isNaN(m.sideways());
    }

    @Override
    public int getSignal(BlockPos pos, Direction d) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        return m == null ? LevelAccessor.super.getSignal(pos, d) : m.world().behaviors().signal(tetraform$cell(m, pos), AlongW.dir4(d, tetraform$sideways(m)));
    }

    @Override
    public int getDirectSignal(BlockPos pos, Direction d) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        return m == null ? LevelAccessor.super.getDirectSignal(pos, d) : m.world().behaviors().direct(tetraform$cell(m, pos), AlongW.dir4(d, tetraform$sideways(m)));
    }

    @Override
    public int getDirectSignalTo(BlockPos pos) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        return m == null ? LevelAccessor.super.getDirectSignalTo(pos) : m.world().behaviors().directTo(tetraform$cell(m, pos));
    }

    @Override
    public boolean hasNeighborSignal(BlockPos pos) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        return m == null ? LevelAccessor.super.hasNeighborSignal(pos) : m.world().behaviors().bestAround(tetraform$cell(m, pos)) > 0;
    }

    @Override
    public int getBestNeighborSignal(BlockPos pos) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        return m == null ? LevelAccessor.super.getBestNeighborSignal(pos) : m.world().behaviors().bestAround(tetraform$cell(m, pos));
    }

    @Inject(method = "neighborShapeChanged", at = @At("HEAD"), cancellable = true)
    private void tetraform$shape(Direction direction, BlockPos pos, BlockPos neighborPos, net.minecraft.world.level.block.state.BlockState neighborState, int flags, int limit,
                                 org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        Access4.Mapper m = Access4.serverContext((Level) (Object) this);
        if (m == null) return;
        ci.cancel();
        m.world().behaviors().shapeAt(tetraform$cell(m, pos), tetraform$cell(m, neighborPos), flags);
    }

    /** Boats and shulkers are solid: for the local player at the place they are drawn. */
    @Override
    public List<VoxelShape> getEntityCollisions(Entity source, AABB area) {
        View4 v = tetraform$view();
        if (v == null || !((Level) (Object) this).isClientSide()) return LevelAccessor.super.getEntityCollisions(source, area);
        if (area.getSize() < 1.0E-7) return List.of();
        List<VoxelShape> out = new java.util.ArrayList<>();
        ViewHooks4.clientEntities.in(area.inflate(1.0E-7), (e, box) -> {
            if (source == null ? e.canBeCollidedWith(null) : source.canCollideWith(e)) out.add(net.minecraft.world.phys.shapes.Shapes.create(box));
        });
        return out;
    }
}
