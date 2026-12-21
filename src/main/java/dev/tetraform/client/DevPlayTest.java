package dev.tetraform.client;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Vec4;
import dev.tetraform.world.ServerWorld4;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

import java.util.Locale;

/**
 * Dev self-test: plays with the real keys (walk, sprint, jump, place, mine, open, pour) in straight, turned and tilted
 * views, and holds the results against what vanilla does.
 */
final class DevPlayTest {
    private DevPlayTest() {}

    private static final int Y = 150;
    private static int x, z, w, pass, fail;
    private static boolean mining;
    private static BlockPos4 seen;
    private static Vec4 from;
    private static long since;
    private static double top;
    private static final java.util.Map<String, Integer> SPAWNS = new java.util.concurrent.ConcurrentHashMap<>();
    private static int mined;
    private static long ticks;

    private static Minecraft mc() {
        return DevSelfTest.mc();
    }

    private static void step(int delay, Runnable r) {
        DevSelfTest.step(delay, r);
    }

    private static void cmd(String s) {
        DevSelfTest.cmd(s);
    }

    private static void check(String name, boolean ok, Object detail) {
        if (ok) pass++;
        else fail++;
        DevSelfTest.log((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    private static void near(String name, double is, double want, double off) {
        check(name, Math.abs(is - want) <= off, String.format(Locale.ROOT, "%.3f (vanilla %.3f)", is, want));
    }

    private static ServerPlayer sp() {
        var s = mc().getSingleplayerServer();
        return s.getPlayerList().getPlayer(mc().player.getUUID());
    }

    private static ServerWorld4 world() {
        return ServerWorld4.getIfLoaded(sp().level());
    }

    private static BlockState server(BlockPos4 p) {
        return world().getBlock(p);
    }

    private static BlockState client(BlockPos4 p) {
        return ClientState4.LEVEL.getBlock(p);
    }

    private static String name(BlockState s) {
        return s.toString().replace("minecraft:", "").replace("Block{", "").replace("}", "");
    }

    private static void click(KeyMapping k) {
        KeyMapping.click(k.getKey());
    }

    /** Runs at the end of every client tick: holding the attack button (the test window doesn't own the mouse). */
    static void tick() {
        if (mc().player == null) return;
        ticks++;
        low = Math.min(low, mc().player.getHealth());
        top = Math.max(top, mc().player.getY());
        if (!mining) return;
        if (mc().hitResult instanceof BlockHitResult h && h.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK && seen != null && !client(seen).isAir()) {
            mined++;
            mc().gameMode.continueDestroyBlock(h.getBlockPos(), h.getDirection());
        } else {
            mc().gameMode.stopDestroyBlock();
            mining = false;
        }
    }

    private static BlockPos4 aimed() {
        return ClientState4.target == null ? null : ClientState4.target.pos();
    }

    private static BlockPos4 beside() {
        return aimed().relative(ClientState4.target.face());
    }

    private static void hold(String item) {
        cmd("item replace entity @s weapon.mainhand with " + item);
    }

    private static void clear() {
        cmd("fill " + (x - 9) + " " + Y + " " + (z - 9) + " " + (w - 9) + " " + (x + 9) + " " + (Y + 6) + " " + (z + 9) + " " + (w + 9) + " air");
        cmd("fill " + (x - 9) + " " + (Y - 1) + " " + (z - 9) + " " + (w - 9) + " " + (x + 9) + " " + (Y - 1) + " " + (z + 9) + " " + (w + 9) + " stone");
        cmd("kill @e[type=item]");
    }

    private static void stand(double yaw, double pitch, double zw) {
        cmd("tp @s " + (x + 0.5) + " " + Y + " " + (z + 0.5) + " " + (w + 0.5) + " " + yaw + " " + pitch + " " + zw);
    }

    private static double flat(Vec4 a, Vec4 b) {
        double dx = a.x() - b.x(), dz = a.z() - b.z(), dw = a.w() - b.w();
        return Math.sqrt(dx * dx + dz * dz + dw * dw);
    }

    private static void start() {
        step(0, () -> {
            if (!mc().player.isAlive()) mc().player.respawn();
        });
        step(40, () -> {
            cmd("gamemode creative");
            cmd("tp @s " + (10000 + (int) (System.currentTimeMillis() / 100 % 90000)) + ".5 " + Y + " 40.5 1.5");
        });
        step(100, () -> {
            Vec4 p = ClientState4.pos;
            x = (int) Math.floor(p.x()); z = (int) Math.floor(p.z()); w = (int) Math.floor(p.w());
            cmd("time set day");
            cmd("weather clear");
            cmd("difficulty peaceful");
            cmd("clear @s");
            cmd("effect give @s resistance 600 4 true");
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class, e -> {
                if (!(e.getEntity() instanceof net.minecraft.world.entity.animal.Animal b) || e.getLevel().isClientSide()) return;
                var wd = ServerWorld4.getIfLoaded((net.minecraft.server.level.ServerLevel) b.level());
                if (wd == null) return;
                double ew = dev.tetraform.world.W4.get(b);
                var eye = net.minecraft.core.BlockPos.containing(b.getEyePosition());
                var here = wd.getBlock(new BlockPos4(eye.getX(), eye.getY(), eye.getZ(), (int) Math.floor(ew)));
                String who = "";
                for (var f : Thread.currentThread().getStackTrace()) if (f.getClassName().contains("minecraft") || f.getClassName().contains("tetraform")) who += f.getMethodName() + "<";
                SPAWNS.merge((e.loadedFromDisk() ? "disk" : "new") + (here.isAir() ? " free " : " IN " ) + (wd.isActive(b.getBlockX(), b.getBlockZ(), (int) Math.floor(ew)) ? "active " : "idle ") + who.substring(0, Math.min(260, who.length())), 1, Integer::sum);
            });
            var last = new java.util.HashMap<Integer, double[]>();
            int[] shown = {0};
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.tick.EntityTickEvent.Post.class, e -> {
                if (!(e.getEntity() instanceof net.minecraft.world.entity.Mob b) || b.level().isClientSide()) return;
                var wd = ServerWorld4.getIfLoaded((net.minecraft.server.level.ServerLevel) b.level());
                if (wd == null) return;
                double ew = dev.tetraform.world.W4.get(b);
                boolean wall = dev.tetraform.world.Access4.inSlice(wd, ew, b::isInWall);
                double[] was = last.put(b.getId(), new double[]{b.getX(), b.getY(), b.getZ(), ew, wall ? 1 : 0});
                if (wall && (was == null || was[4] == 0) && shown[0]++ < 25) DevSelfTest.log("STUCK " + b.getType() + " " + (was == null ? "spawned" : java.util.Arrays.toString(was)) + " -> " + b.position() + " w " + ew + " v " + b.getDeltaMovement() + " size " + b.getBbWidth() + "x" + b.getBbHeight() + " baby " + b.isBaby() + " age " + b.tickCount + " riding " + b.getVehicle() + " in " + name(dev.tetraform.world.Access4.inSlice(wd, ew, () -> b.level().getBlockState(b.blockPosition()))) + " head " + name(dev.tetraform.world.Access4.inSlice(wd, ew, () -> b.level().getBlockState(net.minecraft.core.BlockPos.containing(b.getEyePosition()))))
                        + " free " + dev.tetraform.world.Access4.inSlice(wd, ew, () -> b.level().noCollision(b)));
            });
            var walls = new java.util.HashSet<Integer>();
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent.class, e -> {
                var b = e.getEntity();
                if (!e.getSource().is(net.minecraft.world.damagesource.DamageTypes.IN_WALL) && !e.getSource().is(net.minecraft.world.damagesource.DamageTypes.FELL_OUT_OF_WORLD) || !walls.add(b.getId()) || walls.size() > 25) return;
                double ew = dev.tetraform.world.W4.get(b);
                var eye = net.minecraft.core.BlockPos.containing(b.getEyePosition());
                var wd = ServerWorld4.getIfLoaded((net.minecraft.server.level.ServerLevel) b.level());
                if (wd == null) return;
                StringBuilder sb = new StringBuilder();
                for (int dw = -1; dw <= 1; dw++) sb.append(name(wd.getBlock(new BlockPos4(eye.getX(), eye.getY(), eye.getZ(), (int) Math.floor(ew) + dw)))).append(' ');
                var ctx = dev.tetraform.world.Access4.serverContext();
                DevSelfTest.log("SUFFER " + e.getSource().getMsgId() + " " + b.getType() + " " + b.position() + " w " + ew + " age " + b.tickCount + " eye blocks w-1..w+1 " + sb + " level says " + name(b.level().getBlockState(eye))
                        + " context w " + (ctx == null ? "none" : ctx.w()) + " active " + wd.isActive(b.getBlockX(), b.getBlockZ(), (int) Math.floor(ew)) + " persistent " + (b instanceof net.minecraft.world.entity.Mob m && m.isPersistenceRequired()));
            });
            clear();
            stand(0, 50, 0);
        });
        step(30, () -> {
            boolean floor = client(new BlockPos4(x, Y - 1, z, w)).is(Blocks.STONE);
            check("floor", floor, ClientState4.pos);
            if (floor) cmd("gamemode survival");
        });
    }

    /** Holds keys for 20 ticks after getting up to speed and compares the speed with vanilla's. */
    private static void speed(String name, double zw, double want, KeyMapping... keys) {
        step(5, () -> stand(0, 0, zw));
        step(10, () -> {
            for (KeyMapping k : keys) k.setDown(true);
        });
        step(12, () -> {
            from = ClientState4.pos;
            since = ticks;
        });
        step(16, () -> {
            double t = (ticks - since) / 20.0;
            near(name + " speed at " + (int) zw, flat(ClientState4.pos, from) / t, want, want * 0.03);
            for (KeyMapping k : keys) k.setDown(false);
        });
        step(5, () -> {
            double d = sp() == null ? 9 : flat(ClientState4.pos, ServerWorld4.state(sp()).pos);
            if (d > 0.05) check(name + " server agrees", false, d + " client " + ClientState4.pos + " server " + ServerWorld4.state(sp()).pos);
        });
    }

    private static void walking() {
        var o = mc().options;
        for (int zw : new int[]{0, 90, 180, 270, 45}) {
            speed("walk", zw, 4.317, o.keyUp);
            speed("ana", zw, 4.317, Keys4.ANA);
        }
        speed("walk+ana", 0, 4.405, o.keyUp, Keys4.ANA);
        speed("sprint", 45, 5.612, o.keyUp, o.keySprint);
        speed("sneak", 45, 1.295, o.keyUp, o.keyShift);
        speed("sneak ana", 45, 1.295, Keys4.ANA, o.keyShift);
        for (int zw : new int[]{0, 45}) {
            step(5, () -> stand(0, 0, zw));
            step(10, () -> {
                top = 0;
                o.keyJump.setDown(true);
            });
            step(2, () -> o.keyJump.setDown(false));
            step(15, () -> near("jump height at " + zw, top - Y, 1.2522, 0.002));
        }
        // a wall along each hidden and visible axis, two blocks off
        for (int zw : new int[]{0, 90, 45}) for (KeyMapping k : new KeyMapping[]{o.keyUp, Keys4.ANA}) {
            String way = k == o.keyUp ? "forward" : "ana";
            step(3, () -> {
                clear();
                stand(0, 0, zw);
                cmd("fill " + (x - 3) + " " + Y + " " + (z - 6) + " " + (w - 6) + " " + (x + 3) + " " + (Y + 2) + " " + (z + 6) + " " + (w + 6) + " stone");
                cmd("fill " + (x - 2) + " " + Y + " " + (z - 2) + " " + (w - 2) + " " + (x + 2) + " " + (Y + 2) + " " + (z + 2) + " " + (w + 2) + " air");
            });
            step(15, () -> k.setDown(true));
            step(25, () -> {
                k.setDown(false);
                Vec4 p = ClientState4.pos;
                double far = Math.max(Math.abs(p.z() - z - 0.5), Math.abs(p.w() - w - 0.5));
                check("wall stops " + way + " at " + zw, far > 1.5 && far < 3.0 && mc().level.noCollision(mc().player), String.format(Locale.ROOT, "stopped %.3f from the middle, at %s", far, p));
            });
        }
        // up a slab, and sneaking at an edge
        for (KeyMapping k : new KeyMapping[]{o.keyUp, Keys4.ANA}) {
            String way = k == o.keyUp ? "forward" : "ana";
            step(3, () -> {
                clear();
                stand(0, 0, 0);
                cmd("fill " + (x - 3) + " " + Y + " " + (z + 2) + " " + (w - 6) + " " + (x + 3) + " " + Y + " " + (z + 6) + " " + (w + 6) + " stone_slab");
                cmd("fill " + (x - 3) + " " + Y + " " + (z - 6) + " " + (w + 2) + " " + (x + 3) + " " + Y + " " + (z + 6) + " " + (w + 6) + " stone_slab");
            });
            step(15, () -> k.setDown(true));
            step(14, () -> k.setDown(false));
            step(5, () -> near("slab step " + way, mc().player.getY() - Y, 0.5, 0.001));
            step(3, () -> {
                clear();
                stand(0, 0, 0);
                cmd("fill " + (x - 9) + " " + (Y - 1) + " " + (z - 9) + " " + (w - 9) + " " + (x + 9) + " " + (Y - 1) + " " + (z + 9) + " " + (w + 9) + " air");
                cmd("fill " + (x - 1) + " " + (Y - 1) + " " + (z - 1) + " " + (w - 1) + " " + (x + 1) + " " + (Y - 1) + " " + (z + 1) + " " + (w + 1) + " stone");
            });
            step(15, () -> {
                o.keyShift.setDown(true);
                k.setDown(true);
            });
            step(50, () -> {
                k.setDown(false);
                o.keyShift.setDown(false);
                Vec4 p = ClientState4.pos;
                check("sneaking holds at the edge, " + way, Math.abs(p.y() - Y) < 0.01 && flat(p, new Vec4(x + 0.5, 0, z + 0.5, w + 0.5)) > 1.2, p);
            });
        }
        step(3, DevPlayTest::clear);
    }

    private static void placing(int zw) {
        String at = " at " + zw;
        step(3, () -> {
            clear();
            cmd("clear @s");
            stand(0, 48, zw);
        });
        step(12, () -> hold("cobblestone 10"));
        step(8, () -> {
            seen = aimed() == null ? null : beside();
            check("aims at the floor" + at, seen != null && seen.y() == Y, ClientState4.target);
            click(mc().options.keyUse);
        });
        step(1, () -> check("block shows at once" + at, seen != null && client(seen).is(Blocks.COBBLESTONE), seen + " " + name(client(seen))));
        step(6, () -> {
            check("block placed" + at, server(seen).is(Blocks.COBBLESTONE) && client(seen).is(Blocks.COBBLESTONE), name(server(seen)));
            check("one used" + at, mc().player.getMainHandItem().getCount() == 9 && sp().getMainHandItem().getCount() == 9, mc().player.getMainHandItem() + " / " + sp().getMainHandItem());
        });
        step(1, () -> hold("iron_pickaxe"));
        step(8, () -> {
            check("aims at the block" + at, seen.equals(aimed()), aimed() + " want " + seen);
            mined = 0;
            mining = true;
        });
        step(8, () -> DevSelfTest.log("MARK play-cracks-" + zw));
        // cobblestone, iron pickaxe: 6 / 2 / 30 = 0.1 a tick
        step(12, () -> {
            check("mined" + at, server(seen).isAir() && client(seen).isAir(), mined + " ticks (vanilla 10-11), " + name(server(seen)));
            mining = false;
        });
        step(2, () -> {
            int n = 0;
            for (var e : sp().level().getAllEntities()) if (e instanceof ItemEntity i && i.getItem().is(net.minecraft.world.item.Items.COBBLESTONE)) n++;
            n += sp().getInventory().countItem(net.minecraft.world.item.Items.COBBLESTONE);
            check("dropped" + at, n == 1, n);
        });
        // the side facing the player (along W in a turned view): place against it, open a chest from it
        step(1, () -> {
            clear();
            hold("cobblestone 10");
            mc().player.setXRot(35);
        });
        step(8, () -> {
            seen = beside();
            click(mc().options.keyUse);
        });
        step(6, () -> {
            var h = ClientState4.target;
            check("aims at the near side" + at, h != null && h.pos().equals(seen) && h.face().axis >= 2, h);
            seen = beside();
            click(mc().options.keyUse);
        });
        step(5, () -> {
            check("place against the near side" + at, server(seen).is(Blocks.COBBLESTONE) && client(seen).is(Blocks.COBBLESTONE), seen + " " + name(server(seen)));
            cmd("setblock " + seen.x() + " " + seen.y() + " " + seen.z() + " " + seen.w() + " air");
            cmd("setblock " + seen.x() + " " + (seen.y() + 1) + " " + seen.z() + " " + seen.w() + " chest");
            mc().player.setXRot(8);
        });
        step(8, () -> {
            check("aims at the chest's side" + at, ClientState4.target != null && ClientState4.target.face().axis >= 2 && client(ClientState4.target.pos()).is(Blocks.CHEST), ClientState4.target);
            click(mc().options.keyUse);
        });
        step(8, () -> {
            check("chest opens from its side" + at, mc().player.containerMenu != mc().player.inventoryMenu, mc().gui.screen());
            mc().player.closeContainer();
            mc().player.setXRot(48);
        });
        for (String b : new String[]{"furnace", "oak_stairs", "torch", "oak_door", "red_bed", "chest", "oak_log", "ladder"}) {
            step(1, () -> {
                clear();
                hold(b);
            });
            step(8, () -> {
                seen = aimed() == null ? null : beside();
                if (b.equals("ladder") && seen != null) for (int dy = 0; dy < 3; dy++) cmd("setblock " + seen.x() + " " + (seen.y() + dy) + " " + seen.z() + " " + seen.w() + " stone");
                if (b.equals("ladder")) mc().player.setXRot(20);
            });
            step(6, () -> {
                seen = beside();
                click(mc().options.keyUse);
            });
            step(6, () -> {
                BlockState s = server(seen), c = client(seen);
                mc().player.setXRot(48);
                check("place " + b + at, !s.isAir() && s == c, name(s) + (s == c ? "" : " client " + name(c)));
            });
            if (b.equals("chest") || b.equals("furnace")) {
                step(1, () -> click(mc().options.keyUse));
                step(6, () -> check("open " + b + at, mc().player.containerMenu != mc().player.inventoryMenu, mc().gui.screen()));
                step(20, () -> {
                    check(b + " stays open" + at, mc().player.containerMenu != mc().player.inventoryMenu, mc().gui.screen());
                    mc().player.closeContainer();
                });
            }
            if (b.equals("oak_door")) {
                step(1, () -> click(mc().options.keyUse));
                step(6, () -> check("door opens" + at, name(server(seen)).contains("open=true"), name(server(seen)) + " upper " + name(server(seen.above()))));
            }
        }
        step(1, () -> {
            clear();
            hold("water_bucket");
        });
        step(8, () -> {
            seen = beside();
            click(mc().options.keyUse);
        });
        step(5, () -> check("water poured" + at, server(seen).is(Blocks.WATER) && mc().player.getMainHandItem().is(net.minecraft.world.item.Items.BUCKET), name(server(seen)) + ", " + mc().player.getMainHandItem()));
        step(3, () -> click(mc().options.keyUse));
        step(5, () -> check("water scooped" + at, !server(seen).getFluidState().isSource() && mc().player.getMainHandItem().is(net.minecraft.world.item.Items.WATER_BUCKET), name(server(seen)) + ", " + mc().player.getMainHandItem()));
        step(40, () -> check("water ran off" + at, server(seen).isAir(), name(server(seen))));
        // building up: jump and place below
        step(1, () -> {
            clear();
            hold("dirt 5");
            stand(0, 90, zw);
        });
        step(12, () -> mc().options.keyJump.setDown(true));
        step(1, () -> mc().options.keyJump.setDown(false));
        step(5, () -> click(mc().options.keyUse));
        step(15, () -> near("pillar up" + at, mc().player.getY() - Y, 1, 0.001));
    }

    // ------------------------------------------------------------------ things that go on in the world

    private static String at(int dx, int dy, int dz, int dw) {
        return (x + dx) + " " + (Y + dy) + " " + (z + dz) + " " + (w + dw);
    }

    private static BlockPos4 pos(int dx, int dy, int dz, int dw) {
        return new BlockPos4(x + dx, Y + dy, z + dz, w + dw);
    }

    private static void set(int dx, int dy, int dz, int dw, String block) {
        cmd("setblock " + at(dx, dy, dz, dw) + " " + block);
    }

    private static int entities(net.minecraft.world.entity.EntityType<?> type) {
        int n = 0;
        for (var e : sp().level().getAllEntities()) if (e.getType() == type && Math.abs(e.getX() - x) < 40 && Math.abs(e.getZ() - z) < 40) n++;
        return n;
    }

    private static net.minecraft.world.entity.Entity one(net.minecraft.world.entity.EntityType<?> type) {
        for (var e : sp().level().getAllEntities()) if (e.getType() == type && Math.abs(e.getX() - x) < 8 && Math.abs(e.getZ() - z) < 8 && Math.abs(dev.tetraform.world.W4.get(e) - w) < 8) return e;
        return null;
    }

    private static float health;
    private static double wasW, wasZ, low;

    private static void world(boolean second) {
        if (!second) {
            // --- TNT sets off TNT through W, and blows blocks away there
            step(1, () -> {
                cmd("gamemode creative");
                clear();
                stand(0, 20, 0);
                for (int dw = -3; dw <= 3; dw++) cmd("fill " + at(-4, -4, -4, dw) + " " + at(4, -1, 4, dw) + " dirt");
                cmd("tp @s " + (x + 0.5) + " " + (Y + 12) + " " + (z - 8.5) + " " + (w + 0.5) + " 0 45 0");
                mc().player.getAbilities().flying = true;
            });
            step(20, () -> {
                for (int dw : new int[]{0, 1, 3}) set(0, 0, 0, dw, "tnt");
                set(1, 0, 0, 0, "redstone_block");
            });
            step(6, () -> check("redstone lights TNT", server(pos(0, 0, 0, 0)).isAir() && entities(net.minecraft.world.entity.EntityTypes.TNT) >= 1, name(server(pos(0, 0, 0, 0))) + ", " + entities(net.minecraft.world.entity.EntityTypes.TNT) + " lit"));
            step(85, () -> check("TNT sets off TNT along W", server(pos(0, 0, 0, 1)).isAir() && server(pos(0, 0, 0, 3)).isAir(), name(server(pos(0, 0, 0, 1))) + " " + name(server(pos(0, 0, 0, 3)))));
            step(45, () -> {
                StringBuilder sb = new StringBuilder();
                for (int dw = -3; dw <= 3; dw++) {
                    int n = 0;
                    for (int a = -4; a <= 4; a++) for (int b = -4; b <= -1; b++) for (int c = -4; c <= 4; c++) if (server(pos(a, b, c, dw)).isAir()) n++;
                    sb.append(n).append(' ');
                }
                check("all TNT gone", entities(net.minecraft.world.entity.EntityTypes.TNT) == 0, "dirt gone in layers -3..3: " + sb);
            });
            // --- falling, pistons, redstone, hoppers, furnaces
            step(1, () -> {
                clear();
                stand(0, 20, 0);
                set(-6, 5, 0, 1, "sand");
                set(-6, 5, 1, 0, "anvil");
                // piston pushes along x, a sticky one pulls back
                set(3, 0, 3, 0, "sticky_piston[facing=east]");
                set(4, 0, 3, 0, "gold_block");
                set(5, 0, 3, 0, "iron_block");
                set(2, 0, 3, 0, "lever[face=floor]");
                // dust along W to a lamp
                for (int dw = 1; dw <= 8; dw++) set(0, 0, 5, dw, "redstone_wire");
                set(0, 0, 5, 0, "lever[face=floor]");
                set(0, 0, 5, 9, "redstone_lamp");
                // comparator reads a chest; hopper drains it
                set(5, 1, -4, 0, "chest{Items:[{Slot:0b,id:\"minecraft:stone\",count:64},{Slot:1b,id:\"minecraft:stone\",count:64}]}");
                set(4, 0, -4, 0, "stone");
                set(4, 1, -4, 0, "comparator[facing=east]");
                set(3, 0, -4, 0, "stone");
                set(3, 1, -4, 0, "redstone_wire");
                set(5, 0, -4, 0, "hopper[facing=down]");
                set(-3, 0, -5, 2, "furnace{Items:[{Slot:0b,id:\"minecraft:raw_iron\",count:1},{Slot:1b,id:\"minecraft:coal\",count:1}]}");
                // water beside lava along W; water runs 7 blocks along W
                set(-5, 0, -5, -8, "lava");
                cmd("fill " + at(6, 0, 6, -9) + " " + at(8, 1, 8, 9) + " stone");
                cmd("fill " + at(7, 0, 7, -8) + " " + at(7, 0, 7, 9) + " air");
                set(7, 0, 7, -8, "water");
                // observer and note block, dropper
                set(-6, 0, 5, 0, "observer[facing=west]");
                set(-5, 0, 5, 0, "redstone_lamp");
            });
            step(6, () -> {
                set(-5, 0, -5, -7, "water");
                set(-7, 0, 5, 0, "stone");
                flip(2, 0, 3, 0);
                flip(0, 0, 5, 0);
            });
            step(3, () -> check("observer pulses", server(pos(-5, 0, 5, 0)).toString().contains("lit=true"), name(server(pos(-5, 0, 5, 0)))));
            step(8, () -> {
                check("piston pushes two", server(pos(5, 0, 3, 0)).is(Blocks.GOLD_BLOCK) && server(pos(6, 0, 3, 0)).is(Blocks.IRON_BLOCK), name(server(pos(3, 0, 3, 0))) + " | " + name(server(pos(4, 0, 3, 0))) + " | " + name(server(pos(5, 0, 3, 0))) + " | " + name(server(pos(6, 0, 3, 0))));
                check("client sees it", client(pos(5, 0, 3, 0)).is(Blocks.GOLD_BLOCK) && client(pos(6, 0, 3, 0)).is(Blocks.IRON_BLOCK), name(client(pos(5, 0, 3, 0))));
                check("dust runs along W", server(pos(0, 0, 5, 9)).toString().contains("lit=true") && server(pos(0, 0, 5, 8)).toString().contains("power=8"), name(server(pos(0, 0, 5, 8))) + ", " + name(server(pos(0, 0, 5, 9))));
                check("comparator reads the chest", server(pos(4, 1, -4, 0)).toString().contains("powered=true"), name(server(pos(4, 1, -4, 0))) + " " + name(server(pos(3, 1, -4, 0))));
                flip(2, 0, 3, 0);
                flip(0, 0, 5, 0);
            });
            step(12, () -> {
                check("sticky piston pulls back", server(pos(4, 0, 3, 0)).is(Blocks.GOLD_BLOCK) && server(pos(5, 0, 3, 0)).isAir(), name(server(pos(3, 0, 3, 0))) + " | " + name(server(pos(4, 0, 3, 0))) + " | " + name(server(pos(5, 0, 3, 0))));
                check("dust off", !server(pos(0, 0, 5, 9)).toString().contains("lit=true"), name(server(pos(0, 0, 5, 8))));
                check("sand and anvil fell", server(pos(-6, 0, 0, 1)).is(Blocks.SAND) && server(pos(-6, 0, 1, 0)).is(net.minecraft.tags.BlockTags.ANVIL), name(server(pos(-6, 0, 0, 1))) + " " + name(server(pos(-6, 0, 1, 0))));
                check("lava meets water along W", server(pos(-5, 0, -5, -8)).is(Blocks.OBSIDIAN), name(server(pos(-5, 0, -5, -8))));
            });
            step(20, () -> check("water runs 7 along W", server(pos(7, 0, 7, -1)).toString().contains("level=7") && server(pos(7, 0, 7, 0)).isAir(), name(server(pos(7, 0, 7, -1))) + " then " + name(server(pos(7, 0, 7, 0)))));
            step(150, () -> {
                var f = world().vanillaBlockEntity(pos(-3, 0, -5, 2));
                check("furnace smelts", f instanceof net.minecraft.world.Container c && c.getItem(2).is(net.minecraft.world.item.Items.IRON_INGOT), f instanceof net.minecraft.world.Container c ? c.getItem(0) + ", " + c.getItem(2) : f);
                var h = world().vanillaBlockEntity(pos(5, 0, -4, 0));
                check("hopper takes from the chest", h instanceof net.minecraft.world.Container c && c.getItem(0).getCount() > 10, h instanceof net.minecraft.world.Container c ? c.getItem(0) : h);
            });
            return;
        }
        // --- being hit from another layer pushes along W
        step(1, () -> {
            clear();
            cmd("gamemode survival");
            cmd("difficulty easy");
            cmd("effect clear @s");
            stand(0, 0, 0);
            cmd("summon zombie " + (x + 0.5) + " " + Y + " " + (z + 0.5) + " " + (w + 1.5) + " {NoAI:1b,IsBaby:0b}");
        });
        step(15, () -> {
            wasW = ClientState4.pos.w();
            low = health = mc().player.getHealth();
            DevSelfTest.server(l -> {
                var zo = one(net.minecraft.world.entity.EntityTypes.ZOMBIE);
                if (zo != null) sp().hurtServer(l, l.damageSources().mobAttack((net.minecraft.world.entity.LivingEntity) zo), 1);
            });
        });
        step(15, () -> {
            check("a hit pushes the player along W", ClientState4.pos.w() < wasW - 0.5, wasW + " -> " + ClientState4.pos);
            check("the hit hurt", low < health, health + " -> " + low);
            cmd("kill @e[type=zombie]");
        });
        step(25, () -> {});
        // --- hitting something in a turned view pushes it that way
        step(1, () -> {
            stand(0, 10, 90);
            cmd("summon cow " + (x + 0.5) + " " + Y + " " + (z + 0.5) + " " + (w + 2.5) + " {NoAI:0b}");
        });
        step(12, () -> {
            var c = one(net.minecraft.world.entity.EntityTypes.COW);
            wasW = c == null ? 0 : dev.tetraform.world.W4.get(c);
            wasZ = c == null ? 0 : c.getZ();
            check("crosshair on the cow", mc().hitResult instanceof net.minecraft.world.phys.EntityHitResult, mc().hitResult);
            click(mc().options.keyAttack);
        });
        for (int i = 0; i < 3; i++) step(1, () -> {
            if (one(net.minecraft.world.entity.EntityTypes.COW) instanceof net.minecraft.world.entity.LivingEntity c)
                DevSelfTest.log("cow health " + c.getHealth() + " hurt " + c.hurtTime + " v " + c.getDeltaMovement() + " w " + dev.tetraform.world.W4.get(c) + " ground " + c.onGround() + " " + c.position());
        });
        step(9, () -> {
            var c = one(net.minecraft.world.entity.EntityTypes.COW);
            check("the blow pushes it away along W", c != null && dev.tetraform.world.W4.get(c) > wasW + 1.4 && dev.tetraform.world.W4.get(c) < wasW + 2.4, c == null ? "gone" : wasW + " -> " + dev.tetraform.world.W4.get(c) + ", z " + wasZ + " -> " + c.getZ());
            cmd("kill @e[type=cow]");
        });
        // --- falling: on stone, then into water
        step(1, () -> {
            cmd("effect give @s instant_health 1 5");
            cmd("tp @s " + (x + 0.5) + " " + (Y + 8) + " " + (z + 0.5) + " " + (w + 0.5) + " 0 60 45");
        });
        step(5, () -> low = 20);
        step(30, () -> near("fall of 8 blocks hurts", 20 - low, 5, 0.01));
        step(1, () -> {
            cmd("effect give @s instant_health 1 5");
            cmd("fill " + at(-3, 0, -3, -3) + " " + at(3, 3, 3, 3) + " water");
            cmd("fill " + at(-3, 0, -3, -3) + " " + at(3, 0, 3, 3) + " water");
            cmd("tp @s " + (x + 0.5) + " " + (Y + 14) + " " + (z + 0.5) + " " + (w + 0.5) + " 0 60 45");
        });
        step(5, () -> low = 20);
        step(35, () -> near("water breaks the fall", 20 - low, 0, 0.01));
        step(30, () -> {
            check("under water", mc().player.isUnderWater() && sp().isUnderWater(), "client " + mc().player.isUnderWater() + " server " + sp().isUnderWater() + " at " + ClientState4.pos);
            check("air runs out on the server", sp().getAirSupply() < 290, sp().getAirSupply() + " / 300, client " + mc().player.getAirSupply());
            wasZ = mc().player.getY();
            mc().options.keyJump.setDown(true);
        });
        step(20, () -> {
            check("swims up", mc().player.getY() > wasZ + 0.7, wasZ + " -> " + mc().player.getY());
            mc().options.keyJump.setDown(false);
        });
        // --- pressure plate and door, bed, boat
        step(1, () -> {
            clear();
            cmd("effect give @s instant_health 1 5");
            stand(0, 48, 90);
            set(0, 0, 0, 0, "stone_pressure_plate");
            set(1, 0, 0, 0, "redstone_lamp");
        });
        step(15, () -> check("plate feels the player", server(pos(1, 0, 0, 0)).toString().contains("lit=true"), name(server(pos(0, 0, 0, 0)))));
        step(1, () -> {
            clear();
            cmd("gamerule advance_time true");
            cmd("time set 13000");
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.entity.player.CanPlayerSleepEvent.class, e ->
                    DevSelfTest.log("bed says " + e.getProblem() + " at " + e.getPos() + " player " + e.getEntity().position() + " bright " + e.getLevel().isBrightOutside()));
            set(0, 0, 0, 1, "red_bed[facing=north,part=head]");
            set(0, 0, 1, 1, "red_bed[facing=north,part=foot]");
        });
        step(12, () -> click(mc().options.keyUse));
        step(20, () -> {
            check("sleeps in a bed", sp().isSleeping() && mc().player.isSleeping(), "server " + sp().isSleeping() + " client " + mc().player.isSleeping() + " aimed at " + ClientState4.target);
            check("in the bed", !sp().isSleeping() || ClientState4.pos.distance(new Vec4(x + 0.5, Y + 0.6, z + 0.5, w + 1.5)) < 1.2, ClientState4.pos);
        });
        step(130, () -> check("morning comes", !sp().isSleeping() && sp().level().isBrightOutside(), "sleeping " + sp().isSleeping() + " time " + sp().level().getOverworldClockTime()));
        step(10, () -> {
            clear();
            cmd("time set day");
            cmd("fill " + at(-8, -1, -8, -8) + " " + at(8, -1, 8, 8) + " water");
            cmd("fill " + at(-8, -2, -8, -8) + " " + at(8, -2, 8, 8) + " stone");
            set(0, -1, 0, 0, "stone");
            stand(0, 40, 0);
            cmd("summon oak_boat " + (x + 0.5) + " " + Y + " " + (z + 2.5) + " " + (w + 0.5) + " {Rotation:[0f,0f]}");
        });
        step(25, () -> click(mc().options.keyUse));
        step(10, () -> {
            check("boards the boat", mc().player.isPassenger() && sp().isPassenger(), mc().player.getVehicle() + " at " + ClientState4.pos);
            wasZ = ClientState4.pos.z();
            mc().options.keyUp.setDown(true);
        });
        for (int i = 0; i < 5; i++) step(4, () -> {
            var b = mc().player.getVehicle();
            var sb = sp().getVehicle();
            DevSelfTest.log("boat " + (b == null ? "none" : b.position() + " yaw " + b.getYRot() + " v " + b.getDeltaMovement()) + " server " + (sb == null ? "none" : sb.position() + " yaw " + sb.getYRot()));
        });
        step(5, () -> {
            check("rows", Math.abs(ClientState4.pos.z() - wasZ) > 0.7 && ClientState4.pos.distance(ServerWorld4.state(sp()).pos) < 1, wasZ + " -> " + ClientState4.pos + " server " + ServerWorld4.state(sp()).pos);
            mc().options.keyUp.setDown(false);
            mc().options.keyShift.setDown(true);
        });
        step(10, () -> {
            check("gets out", !mc().player.isPassenger() && !sp().isPassenger(), ClientState4.pos);
            mc().options.keyShift.setDown(false);
            cmd("kill @e[type=oak_boat]");
        });
        step(5, DevPlayTest::clear);
    }

    private static void flip(int dx, int dy, int dz, int dw) {
        DevSelfTest.server(l -> {
            BlockPos4 p = pos(dx, dy, dz, dw);
            BlockState s = world().getBlock(p);
            if (s.getBlock() instanceof net.minecraft.world.level.block.LeverBlock lv) dev.tetraform.world.Access4.run(dev.tetraform.world.AlongW.slice(world(), p, s), () -> {
                lv.pull(s, l, dev.tetraform.world.AlongW.pos(p, s), null);
                return null;
            });
        });
    }

    private static boolean buttonDown() {
        BlockState b = server(seen);
        return b.is(Blocks.STONE_BUTTON) && b.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED);
    }

    private static boolean has(BlockPos4 p, String... parts) {
        String a = name(server(p)), b = name(client(p));
        for (String q : parts) if (!a.contains(q) || !b.contains(q)) return false;
        return true;
    }

    private static String both(BlockPos4 p) {
        return name(server(p)) + (server(p) == client(p) ? "" : " but client has " + name(client(p)));
    }

    private static float before, vanilla, hit;
    private static int spot;

    /** A creeper lit beside the player, in the player's layer and one layer over: it blows up and hurts. */
    private static void creeper() {
        // vanilla's blast at this distance would kill: give the test player room
        step(1, () -> cmd("attribute @s max_health base set 100"));
        for (int k = 0; k < 3; k++) {
            double dw = k == 1 ? 1 : 0;
            int spotK = k == 2 ? 1 : 0;
            step(1, () -> {
                clear();
                cmd("effect give @s instant_health 1 20");
                cmd("gamemode survival");
                cmd("difficulty normal");
                cmd("effect clear @s");
                cmd("kill @e[type=creeper]");
                stand(0, 0, 0);
            });
            step(5, () -> {
                spot = spotK;
                if (spot == 1) cmd("tp @s " + (x + 0.49) + " " + Y + " " + (z + 0.55) + " " + (w + 0.5) + " 0 20 0");
                cmd("summon creeper " + (x + 2.5) + " " + Y + " " + (z + 0.5 - 3 * spot) + " " + (w + 0.5 + dw) + " {NoAI:1b}");
            });
            step(5, () -> DevSelfTest.server(l -> {
                sp().getFoodData().setFoodLevel(10); // no healing while we look
                before = sp().getHealth();
                if (one(net.minecraft.world.entity.EntityTypes.CREEPER) instanceof net.minecraft.world.entity.monster.Creeper c) {
                    // what vanilla would do to someone in the creeper's own layer
                    float[] seen = new float[1];
                    dev.tetraform.world.Access4.inSlice(world(), dev.tetraform.world.W4.get(c), () -> seen[0] = net.minecraft.world.level.ServerExplosion.getSeenPercent(c.position(), sp()));
                    double d = Math.sqrt(sp().distanceToSqr(c.position())) / 6, pow = (1 - d) * seen[0];
                    // Tetraform's own setting scales creeper damage everywhere, 4D or not
                    vanilla = (float) (((pow * pow + pow) / 2 * 7 * 6 + 1) * dev.tetraform.Config4.CREEPER_DAMAGE.get());
                    float ours = dev.tetraform.world.Blast4.exposure(world(), new dev.tetraform.math.Vec4(c.getX(), c.getY(), c.getZ(), dev.tetraform.world.W4.get(c)), sp(), dev.tetraform.world.W4.get(sp()));
                    check("4D exposure matches vanilla's in the same layer" + (spot == 0 ? "" : " (off-centre)"), dw != 0 || Math.abs(ours - seen[0]) < 1.0E-4, ours + " not " + seen[0]);
                    DevSelfTest.log("vanilla in the creeper's layer: exposure " + seen[0] + ", damage " + vanilla + "; armor " + sp().getArmorValue() + " toughness " + sp().getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS) + " effects " + sp().getActiveEffects() + " items " + java.util.Arrays.stream(net.minecraft.world.entity.EquipmentSlot.values()).map(q -> sp().getItemBySlot(q).toString()).toList());
                    c.ignite();
                }
            }));
            step(1, () -> hit = 0);
            for (int i = 0; i < 50; i++) step(1, () -> DevSelfTest.server(l -> {
                if (hit == 0 && sp().getHealth() < before) {
                    hit = before - sp().getHealth();
                    DevSelfTest.log("damage " + hit);
                }
            }));
            step(1, () -> {
                check("creeper " + dw + " layers over blew up", one(net.minecraft.world.entity.EntityTypes.CREEPER) == null, "still there");
                check("creeper " + dw + " layers over hurt", hit > 0, before + " -> " + mc().player.getHealth());
                if (dw == 0) check("creeper in the player's layer hurts as in vanilla (times creeperDamage)" + (spot == 0 ? "" : " (off-centre)"), Math.abs(hit - vanilla) < 0.01, hit + " not " + vanilla);
                cmd("effect give @s saturation 1 20");
                if (dw == 1) {
                    check("a layer over hurts less than in the own layer", hit < vanilla, hit + " vs " + vanilla);
                }
                cmd("effect give @s instant_health 1 5");
            });
            step(20, () -> {});
        }
        step(1, () -> cmd("attribute @s max_health base set 20"));
    }

    /** Pistons, repeaters and the rest pointing along W, forwards and backwards. */
    private static void alongW() {
        step(1, () -> cmd("gamemode creative"));
        // placed by hand, looking along +W and -W
        for (int zw : new int[]{90, 270}) for (String b : new String[]{"piston", "sticky_piston", "repeater", "comparator", "observer", "dispenser", "dropper"}) {
            step(2, () -> {
                clear();
                hold("minecraft:" + b);
                stand(0, 25, zw);
                set(0, 1, 0, zw == 90 ? 3 : -3, "stone");
                set(0, 0, 0, zw == 90 ? 3 : -3, "stone");
            });
            step(12, () -> {
                seen = aimed() == null ? pos(0, 0, 0, 0) : beside();
                click(mc().options.keyUse);
            });
            // observers watch where you look, repeaters lead there from their input, the rest faces you
            String face = b.equals("observer") == (zw == 90) ? "facing=south" : "facing=north";
            step(6, () -> check(b + " placed looking along " + (zw == 90 ? "+W" : "-W"), has(seen, b, face, "along_w=1"), both(seen) + " at " + seen));
        }
        for (int dir : new int[]{1, -1}) {
            String f = dir > 0 ? "south" : "north", back = dir > 0 ? "north" : "south", way = dir > 0 ? " +W" : " -W";
            step(2, () -> {
                clear();
                stand(0, 40, 90);
                // a sticky piston pushes two blocks and takes one back
                set(-3, 0, 1, 0, "sticky_piston[facing=" + f + ",along_w=1]");
                set(-3, 0, 1, dir, "diamond_block");
                set(-3, 0, 1, 2 * dir, "gold_block");
                set(-3, 1, 1, 0, "redstone_block");
            });
            step(8, () -> {
                check("piston pushes" + way, has(pos(-3, 0, 1, dir), "piston_head", "along_w=1", f) && has(pos(-3, 0, 1, 2 * dir), "diamond") && has(pos(-3, 0, 1, 3 * dir), "gold"),
                        both(pos(-3, 0, 1, dir)) + ", " + both(pos(-3, 0, 1, 2 * dir)) + ", " + both(pos(-3, 0, 1, 3 * dir)));
                set(-3, 1, 1, 0, "air");
            });
            step(8, () -> check("piston pulls" + way, has(pos(-3, 0, 1, dir), "diamond") && has(pos(-3, 0, 1, 2 * dir), "air") && has(pos(-3, 0, 1, 0), "extended=false"),
                    both(pos(-3, 0, 1, 0)) + ", " + both(pos(-3, 0, 1, dir)) + ", " + both(pos(-3, 0, 1, 2 * dir))));
            // slime holds on along all four axes
            step(1, () -> {
                set(3, 0, 1, 0, "piston[facing=" + f + ",along_w=1]");
                set(3, 0, 1, dir, "slime_block");
                set(3, 0, 2, dir, "iron_block");
                set(4, 0, 1, dir, "emerald_block");
                set(3, 1, 1, 0, "redstone_block");
                set(3, 0, -3, 0, "sticky_piston[facing=east]");
                set(4, 0, -3, 0, "slime_block");
                set(4, 0, -3, dir, "lapis_block");
                set(3, 1, -3, 0, "redstone_block");
            });
            step(8, () -> {
                check("slime takes along z and x while going" + way, has(pos(3, 0, 1, 2 * dir), "slime") && has(pos(3, 0, 2, 2 * dir), "iron") && has(pos(4, 0, 1, 2 * dir), "emerald"),
                        both(pos(3, 0, 2, 2 * dir)) + ", " + both(pos(4, 0, 1, 2 * dir)));
                check("slime takes along" + way + " while going x", has(pos(5, 0, -3, dir), "lapis"), both(pos(5, 0, -3, dir)));
            });
            // dust, repeater, dust, lamp; the wrong way round nothing comes through
            step(1, () -> {
                clear();
                stand(0, 40, 90);
                for (int k = 0; k < 2; k++) {
                    int dx = k == 0 ? -2 : 2;
                    set(dx, 0, 1, -3 * dir, "lever[face=floor,facing=east]");
                    set(dx, 0, 1, -2 * dir, "redstone_wire");
                    set(dx, 0, 1, -dir, "redstone_wire");
                    set(dx, 0, 1, 0, "repeater[delay=4,along_w=1,facing=" + (k == 0 ? back : f) + "]");
                    set(dx, 0, 1, dir, "redstone_wire");
                    set(dx, 0, 1, 2 * dir, "redstone_wire");
                    set(dx, 0, 1, 3 * dir, "redstone_lamp");
                }
            });
            step(6, () -> {
                flip(-2, 0, 1, -3 * dir);
                flip(2, 0, 1, -3 * dir);
            });
            step(4, () -> check("repeater waits" + way, has(pos(-2, 0, 1, -dir), "power=14") && has(pos(-2, 0, 1, 0), "powered=false"), both(pos(-2, 0, 1, -dir)) + ", " + both(pos(-2, 0, 1, 0))));
            step(12, () -> {
                check("repeater leads" + way, has(pos(-2, 0, 1, 0), "powered=true") && has(pos(-2, 0, 1, 2 * dir), "power=14") && has(pos(-2, 0, 1, 3 * dir), "lit=true"),
                        both(pos(-2, 0, 1, 0)) + ", " + both(pos(-2, 0, 1, 2 * dir)) + ", " + both(pos(-2, 0, 1, 3 * dir)));
                check("not backwards" + way, has(pos(2, 0, 1, 0), "powered=false") && has(pos(2, 0, 1, 3 * dir), "lit=false"), both(pos(2, 0, 1, 0)));
                flip(-2, 0, 1, -3 * dir);
            });
            step(16, () -> check("and off again" + way, has(pos(-2, 0, 1, 3 * dir), "lit=false"), both(pos(-2, 0, 1, 3 * dir))));
            // a comparator reads a chest through its back, a locked repeater, an observer
            step(1, () -> {
                clear();
                stand(0, 40, 90);
                set(0, 0, 2, -dir, "barrel{Items:[{Slot:0b,id:\"minecraft:stone\",count:64},{Slot:1b,id:\"minecraft:stone\",count:64}]}");
                set(0, 0, 2, 0, "comparator[along_w=1,facing=" + back + "]");
                set(0, 0, 2, dir, "redstone_wire");
                set(3, 0, 2, 0, "observer[along_w=1,facing=" + f + "]");
                set(3, 0, 2, -dir, "copper_bulb"); // turned over by one pulse, however short
                set(-3, 0, 2, 0, "dispenser[along_w=1,facing=" + f + "]{Items:[{Slot:0b,id:\"minecraft:arrow\",count:3}]}");
                set(-3, 0, -2, 0, "hopper[along_w=1,facing=" + f + "]{Items:[{Slot:0b,id:\"minecraft:dirt\",count:3}]}");
                set(-3, 0, -2, dir, "barrel");
                set(3, 0, -2, 0, "stone");
                set(3, 0, -2, dir, "lever[along_w=1,face=wall,facing=" + f + "]");
                set(4, 0, -2, 0, "redstone_lamp");
                set(2, 1, -2, 0, "stone");
                set(2, 1, -2, dir, "redstone_wall_torch[along_w=1,facing=" + f + "]");
                set(1, 1, -2, 0, "stone");
                set(1, 1, -2, dir, "wall_torch[along_w=1,facing=" + f + "]");
            });
            step(10, () -> {
                check("comparator reads" + way, has(pos(0, 0, 2, dir), "power=2"), both(pos(0, 0, 2, 0)) + ", " + both(pos(0, 0, 2, dir)));
                check("observer pulses once when placed by command, as in vanilla" + way, has(pos(3, 0, 2, -dir), "lit=true"), both(pos(3, 0, 2, -dir)));
                set(3, 0, 2, dir, "stone");
            });
            step(10, () -> check("observer sees" + way, has(pos(3, 0, 2, -dir), "lit=false") && has(pos(3, 0, 2, 0), "powered=false"), both(pos(3, 0, 2, 0)) + ", " + both(pos(3, 0, 2, -dir))));
            step(1, () -> {
                set(-3, 1, 2, 0, "redstone_block");
                flip(3, 0, -2, dir);
            });
            step(6, () -> {
                var a = one(net.minecraft.world.entity.EntityTypes.ARROW);
                double aw = a == null ? 0 : (dev.tetraform.world.W4.get(a) - w - 0.5) * dir;
                check("dispenser shoots" + way, a != null && aw > 1 && Math.abs(a.getZ() - z - 2.5) < 0.6, a == null ? "no arrow" : a.position() + " w " + dev.tetraform.world.W4.get(a));
                check("lever on the" + way + " side lights the lamp", has(pos(4, 0, -2, 0), "lit=true"), both(pos(3, 0, -2, dir)) + ", " + both(pos(4, 0, -2, 0)));
                check("torches hold on" + way, has(pos(2, 1, -2, dir), "redstone_wall_torch") && has(pos(1, 1, -2, dir), "wall_torch"), both(pos(2, 1, -2, dir)));
                cmd("kill @e[type=arrow]");
            });
            step(26, () -> {
                var c = world().vanillaBlockEntity(pos(-3, 0, -2, dir));
                check("hopper fills" + way, c instanceof net.minecraft.world.Container k && k.countItem(net.minecraft.world.item.Items.DIRT) == 3, c instanceof net.minecraft.world.Container k ? k.countItem(net.minecraft.world.item.Items.DIRT) : c);
                set(3, 0, -2, 0, "air");
                set(1, 1, -2, 0, "air");
            });
            step(9, () -> check("falls off with its wall" + way, has(pos(3, 0, -2, dir), "air") && has(pos(1, 1, -2, dir), "air") && has(pos(2, 1, -2, dir), "torch"), both(pos(3, 0, -2, dir)) + ", " + both(pos(1, 1, -2, dir))));
            // pushing bodies: a pig, and the player in three views
            for (int zw : new int[]{0, 90, 45}) {
                step(1, () -> {
                    clear();
                    cmd("tp @s " + (x + 0.5) + " " + Y + " " + (z + 0.5) + " " + (w + 0.5) + " 0 40 " + zw);
                    set(0, 0, 0, -dir, "piston[along_w=1,facing=" + f + "]");
                    set(-4, 0, 0, -dir, "piston[along_w=1,facing=" + f + "]");
                    cmd("summon pig " + (x - 3.5) + " " + Y + " " + (z + 0.5) + " " + (w + 0.5) + " {NoAI:1b}");
                });
                step(12, () -> {
                    set(0, 1, 0, -dir, "redstone_block");
                    set(-4, 1, 0, -dir, "redstone_block");
                });
                step(10, () -> {
                    double at = (ClientState4.pos.w() - w - 0.5) * dir, sat = (ServerWorld4.state(sp()).pos.w() - w - 0.5) * dir;
                    check("pushed" + way + " seen at " + zw, Math.abs(at - 0.51 - 0.3 * Math.abs(Math.sin(Math.toRadians(zw)))) < 0.03 && Math.abs(at - sat) < 0.05 && Math.abs(ClientState4.pos.z() - z - 0.5) < 0.05, ClientState4.pos + " server " + ServerWorld4.state(sp()).pos);
                    var pig = one(net.minecraft.world.entity.EntityTypes.PIG);
                    double pw = pig == null ? 0 : (dev.tetraform.world.W4.get(pig) - w - 0.5) * dir;
                    if (zw == 0) check("pig pushed" + way, pw > 0.9 && pw < 1.3, pig == null ? "no pig" : pig.position() + " w " + dev.tetraform.world.W4.get(pig));
                    cmd("kill @e[type=pig]");
                });
            }
            // and by one pushing along z while looking along W
            step(1, () -> {
                clear();
                stand(0, 40, 90);
                set(0, 0, -dir, 0, "piston[facing=" + f + "]");
            });
            step(12, () -> set(0, 1, -dir, 0, "redstone_block"));
            step(10, () -> {
                double at = (ClientState4.pos.z() - z - 0.5) * dir;
                check("pushed along z looking along W", Math.abs(at - 0.51) < 0.03, ClientState4.pos);
            });
        }
        step(2, DevPlayTest::clear);
    }

    /** Turning at the brink of an End island must not push you off; meanwhile a waiting tick goes through unload, save and load. */
    private static void edge() {
        step(1, () -> cmd("gamemode creative"));
        step(5, () -> {
            seen = new BlockPos4(x, Y + 20, z, w);
            cmd("setblock " + x + " " + (Y + 19) + " " + z + " " + w + " stone");
            cmd("setblock " + x + " " + (Y + 20) + " " + z + " " + w + " stone_button[face=floor,powered=true]");
        });
        step(10, () -> DevSelfTest.server(l -> {
            world().schedule(seen, 1000);
            check("button waits, pressed", buttonDown(), name(server(seen)));
            var end = ServerWorld4.get(l.getServer().getLevel(net.minecraft.world.level.Level.END));
            end.teleport(sp(), new Vec4(106560, 55, 100, 0.5), null);
        }));
        step(300, () -> {
            from = ClientState4.pos;
            check("stands on the island", mc().player.onGround() && Math.abs(from.y() - 55) < 0.1, from);
        });
        for (int a : new int[]{90, 0, 270, 180, 45, 50, 55, 0, 45, 135, 225, 315, 0}) {
            step(1, () -> ClientState4.setZW(Math.toRadians(a)));
            step(39, () -> check("still on the island at " + a, ClientState4.pos.y() > 53.4 && mc().player.onGround(), ClientState4.pos + " free " + ClientState4.view().free(mc().player.getBoundingBox())));
        }
        step(80, () -> DevSelfTest.server(l -> {
            var home = ServerWorld4.get(l.getServer().overworld());
            check("the button's column was unloaded", home.level().getColumn(seen.x() >> 4, seen.z() >> 4, seen.w() >> 4) == null, seen);
            home.teleport(sp(), new Vec4(x + 0.5, Y + 21, z + 2.5, w + 0.5), null);
        }));
        step(60, () -> check("back, still pressed", mc().player.isAlive() && buttonDown(), sp().level().dimension().identifier() + " " + sp().position() + " " + name(server(seen))));
        step(500, () -> check("the saved tick released it", server(seen).is(Blocks.STONE_BUTTON) && !buttonDown(), name(server(seen))));
    }

    static void addSteps() {
        String mode = System.getProperty("tetraform.selftest.mode");
        start();
        if (mode.equals("play-move")) walking();
        else if (mode.equals("play-mobs")) {
            step(1, () -> cmd("gamemode creative"));
            step(1, () -> cmd("time set midnight"));
            step(1, () -> cmd("difficulty normal"));
            step(1200, () -> DevSelfTest.log("mobs " + java.util.stream.StreamSupport.stream(sp().level().getAllEntities().spliterator(), false).filter(e -> e instanceof net.minecraft.world.entity.Mob).count()));
        } else if (mode.equals("play-edge")) edge();
        else if (mode.equals("play-creeper")) creeper();
        else if (mode.equals("play-w")) alongW();
        else if (mode.equals("play-world")) world(false);
        else if (mode.equals("play-body")) world(true);
        else {
            if (mode.equals("play-turned")) {
                speed("ana", 90, 4.317, Keys4.ANA);
                speed("walk+ana", 0, 4.405, mc().options.keyUp, Keys4.ANA);
                speed("walk+ana", 45, 4.405, mc().options.keyUp, Keys4.ANA);
            }
            for (int zw : mode.equals("play-turned") ? new int[]{180, 270, 45} : new int[]{0, 90}) placing(zw);
        }
        step(5, () -> {
            cmd("difficulty normal");
            cmd("gamemode creative");
            SPAWNS.forEach((k, v) -> DevSelfTest.log("ANIMALS " + v + " x " + k));
            DevSelfTest.log("TOTAL " + pass + " passed, " + fail + " failed");
        });
        step(20, () -> mc().stop());
    }
}
