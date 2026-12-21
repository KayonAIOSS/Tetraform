package dev.tetraform.client;

import dev.tetraform.client.render.ColumnMesh;
import dev.tetraform.client.render.PanelWarmer;
import dev.tetraform.math.Vec4;
import dev.tetraform.net.Net4;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * Development aid only: with {@code -Dtetraform.selftest=true} the client runs a scripted survival check after
 * joining a 4D world (portals, placement, spawners, eyes of ender, elytra, creepers, mob spawning) and logs
 * "SELFTEST" lines; "SELFTEST MARK" lines are where an outside script takes screenshots. Does nothing in normal play.
 */
public final class DevSelfTest {
    private DevSelfTest() {}

    public static final boolean ENABLED = Boolean.getBoolean("tetraform.selftest");

    private record Step(int delay, Runnable action) {}

    private static final List<Step> STEPS = new ArrayList<>();
    private static int t = -1, index, wait;
    private static int x, y, z, w;

    static Minecraft mc() {
        return Minecraft.getInstance();
    }

    static void log(String s) {
        if (s.startsWith("MARK ")) {
            String name = s.substring(5).split(" ")[0];
            net.minecraft.client.Screenshot.grab(mc().gameDirectory, "selftest-" + name + ".png", mc().gameRenderer.mainRenderTarget(), 1, c -> {});
        }
        dev.tetraform.Tetraform.LOGGER.info("SELFTEST {} | gen {} | panels {} MB, queued {}, columns {}, zw {}", s, gen(), ColumnMesh.BYTES.get() >> 20, PanelWarmer.queued(), ClientState4.LEVEL.columns().size(),
                Math.round(Math.toDegrees(ClientState4.zw)));
    }

    static void cmd(String c) {
        dev.tetraform.Tetraform.LOGGER.info("SELFTEST command /{}", c);
        mc().player.connection.sendCommand(c);
    }

    /** A right click on block (bx, by, bz, bw) from above, as the 4D crosshair would send it. */
    private static void useOnTop(int bx, int by, int bz, int bw) {
        useOn(bx, by, bz, bw, dev.tetraform.math.Direction4.UP, net.minecraft.core.Direction.UP, 0.5f, 1f, 0.5f);
    }

    /** A right click on any side of any block, with the packets a real one sends. */
    private static void useOn(int bx, int by, int bz, int bw, dev.tetraform.math.Direction4 face, net.minecraft.core.Direction side, float fx, float fy, float fz) {
        var cell = new net.minecraft.core.BlockPos(bx, by, bz);
        var v = ClientState4.view();
        Pick4.override = new dev.tetraform.world.Aim4(cell, new dev.tetraform.math.BlockPos4(bx, by, bz, bw), face, side, fx, fy, fz, fz, false, v.alongZ, v.mirrored);
        mc().player.connection.send(new net.minecraft.network.protocol.game.ServerboundUseItemOnPacket(net.minecraft.world.InteractionHand.MAIN_HAND,
                new net.minecraft.world.phys.BlockHitResult(new net.minecraft.world.phys.Vec3(bx + fx, by + fy, bz + fz), side, cell, false), 0));
        Pick4.override = null;
    }

    private static String at(int dx, int yy, int dz) {
        return (x + dx) + " " + yy + " " + (z + dz) + " " + w;
    }

    /** Runs on the integrated server thread (dev only). */
    static void server(java.util.function.Consumer<net.minecraft.server.level.ServerLevel> r) {
        var s = mc().getSingleplayerServer();
        if (s != null) s.execute(() -> r.accept(s.overworld()));
    }

    static void step(int delay, Runnable r) {
        STEPS.add(new Step(delay, r));
    }

    /** Shader check: the same views (lake, village-ish terrain, zw 0 / 45 / 90, day and sunset) for screenshots. */
    private static void buildShaders() {
        step(0, () -> {
            Vec4 p = ClientState4.pos;
            x = (int) Math.floor(p.x()); z = (int) Math.floor(p.z()); w = (int) Math.floor(p.w());
            cmd("gamemode creative");
            cmd("time set 1000");
            cmd("weather clear");
            mc().options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            cmd("tp @s 1357.5 86 1335.5 -54.5 20 25 0");
        });
        step(300, () -> log("MARK shader-day-zw0"));
        step(10, () -> ClientState4.setZW(Math.toRadians(45)));
        step(100, () -> log("MARK shader-day-zw45"));
        step(10, () -> ClientState4.setZW(Math.toRadians(90)));
        step(100, () -> log("MARK shader-day-zw90"));
        step(10, () -> {
            ClientState4.setZW(0);
            cmd("time set 12500");
        });
        step(100, () -> log("MARK shader-sunset"));
        step(10, () -> cmd("time set 18000"));
        step(100, () -> log("MARK shader-night"));
        step(20, () -> log("MARK done"));
        step(40, () -> mc().stop());
    }

    /** How the server is doing and what lives there. */
    private static String about(net.minecraft.server.level.ServerLevel l) {
        java.util.Map<String, Integer> n = new java.util.TreeMap<>();
        for (var e : l.getAllEntities()) n.merge(e.getType().toShortString(), 1, Integer::sum);
        return "difficulty " + l.getDifficulty() + ", tick " + l.getGameTime() + " taking " + l.getServer().getAverageTickTimeNanos() / 1_000_000 + " ms, entities " + n;
    }

    /** A small room for looking at light and at blocks pointing along W: a torch behind a wall, stairs, slabs, a lamp. */
    private static void buildLook() {
        int[] o = {30000 + (int) (System.currentTimeMillis() / 1000 % 5000) * 8, 150, 40, 0};
        java.util.function.BiConsumer<String, String> put = (at, b) -> {
            String[] c = at.split(" ");
            StringBuilder sb = new StringBuilder("setblock");
            for (int i = 0; i < 4; i++) sb.append(' ').append(o[i] + Integer.parseInt(c[i]));
            cmd(sb + " " + b);
        };
        java.util.function.BiConsumer<String, String> fill = (at, b) -> {
            String[] c = at.split(" ");
            StringBuilder sb = new StringBuilder("fill");
            for (int i = 0; i < 8; i++) sb.append(' ').append(o[i & 3] + Integer.parseInt(c[i]));
            cmd(sb + " " + b);
        };
        step(0, () -> {
            cmd("gamemode creative");
            cmd("time set 6000");
            cmd("weather clear");
            cmd("gamerule send_command_feedback false");
            cmd("clear @s");
            cmd("tp @s " + o[0] + ".5 " + o[1] + " " + o[2] + ".5 0.5 0 15 0");
            mc().player.getAbilities().flying = true;
        });
        step(120, () -> {
            // a closed dark room, 13 x 6 x 13 x 13, with a dividing wall and a torch behind it
            fill.accept("-7 -1 -7 -7 7 6 7 7", "smooth_stone");
            fill.accept("-6 0 -6 -6 6 5 6 6", "air");
            fill.accept("0 0 1 -6 0 5 6 6", "bricks");
            put.accept("-3 0 4 0", "torch");
            put.accept("3 0 5 0", "oak_stairs[facing=south]");
            put.accept("4 0 5 0", "stone_slab");
            put.accept("5 0 5 0", "oak_planks");
            put.accept("5 1 5 0", "oak_planks");
            put.accept("-5 0 5 0", "oak_leaves");
        });
        step(60, () -> cmd("tp @s " + o[0] + ".5 " + (o[1] + 1) + " " + (o[2] - 4) + ".5 0.5 0 12 0"));
        step(60, () -> log("MARK look-room-0"));
        step(5, () -> ClientState4.setZW(Math.toRadians(45)));
        step(30, () -> log("MARK look-room-45"));
        step(5, () -> ClientState4.setZW(Math.toRadians(90)));
        step(30, () -> log("MARK look-room-90"));
        step(5, () -> {
            ClientState4.setZW(0);
            cmd("gamerule advance_time false");
            fill.accept("-7 6 -7 -7 7 6 7 7", "air");
            fill.accept("-6 0 -6 -6 6 5 6 6", "air");
            String[] row = {"piston[facing=%s,along_w=1]", "sticky_piston[facing=%s]", "observer[facing=%s,along_w=1]", "repeater[facing=%s,along_w=1]", "comparator[facing=%s]", "dispenser[facing=%s,along_w=1]", "hopper[facing=%s,along_w=1]"};
            for (int i = 0; i < row.length; i++) put.accept((i * 2 - 6) + " 0 1 0", row[i].formatted("north"));
            put.accept("-6 1 1 0", "redstone_block");
            for (int k = -3; k <= 3; k++) {
                put.accept("-2 0 -1 " + k, "redstone_wire");
                put.accept("3 0 " + (k + 1) + " -1", "redstone_wire");
            }
            put.accept("-2 0 -1 4", "redstone_block");
        });
        double[][] from = {{0, -3.5, 0.5}, {90, 1.5, -3.5}, {270, 1.5, 4.5}, {35, -1.5, -1.5}};
        for (double[] f : from) {
            step(5, () -> cmd("tp @s " + (o[0] + 0.5) + " " + (o[1] + 2) + " " + (o[2] + f[1]) + " " + f[2] + " 0 32 " + f[0]));
            step(30, () -> log("MARK look-parts-" + (int) f[0]));
        }
        step(5, () -> cmd("gamerule send_command_feedback true"));
        step(20, () -> mc().stop());
    }

    private static net.minecraft.server.level.ServerPlayer serverPlayer() {
        var s = mc().getSingleplayerServer();
        return s == null ? null : s.getPlayerList().getPlayer(mc().player.getUUID());
    }

    /** Runs on the integrated server thread with the player's current level. */
    private static void serverHere(java.util.function.BiConsumer<net.minecraft.server.level.ServerLevel, net.minecraft.server.level.ServerPlayer> r) {
        var s = mc().getSingleplayerServer();
        if (s != null) s.execute(() -> {
            var sp = s.getPlayerList().getPlayer(mc().player.getUUID());
            if (sp != null) r.accept(sp.level(), sp);
        });
    }

    /** 0.3.5 checks: hidden-layer collision, snap cycling, Jade server data, w-y portals, the 4D Nether and End. */
    private static void buildDims() {
        int py = 150;
        // an earlier run may have left the player dead or in another dimension
        step(0, () -> {
            if (!mc().player.isAlive()) mc().player.respawn();
        });
        step(60, () -> serverHere((l, sp) -> {
            if (l.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
                sp.teleport(sp.findRespawnPositionAndUseSpawnBlock(false, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
            }
        }));
        step(140, () -> {
            cmd("gamemode creative");
            cmd("tp @s ~" + (300 + (int) (System.currentTimeMillis() % 400)) + " " + py + " ~ ~");
        });
        step(80, () -> {
            Vec4 p = ClientState4.pos;
            x = (int) Math.floor(p.x()); z = (int) Math.floor(p.z()); w = (int) Math.floor(p.w()); y = py;
            log("start at " + x + " " + z + " " + w);
            cmd("time set day");
            cmd("fill " + at(-8, py - 1, -8) + " " + at(8, py - 1, 8) + " stone");
            cmd("fill " + at(-8, py, -8) + " " + at(8, py + 6, 8) + " air");
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " 0 20 0");
        });
        // --- collision only with blocks drawn in the slice: a wall one W layer over must not stop you
        step(40, () -> {
            cmd("fill " + (x + 2) + " " + py + " " + (z - 2) + " " + (w + 1) + " " + (x + 2) + " " + (py + 2) + " " + (z + 2) + " " + (w + 1) + " stone");
            cmd("fill " + (x - 2) + " " + py + " " + (z - 2) + " " + w + " " + (x - 2) + " " + (py + 2) + " " + (z + 2) + " " + w + " stone");
        });
        step(20, () -> {
            ClientState4.setZW(0);
            // vanilla's own collision, through the view: a wall one layer over isn't there, the one you see is
            var me = mc().player;
            var box = net.minecraft.world.phys.AABB.ofSize(new net.minecraft.world.phys.Vec3(x + 0.5, py + 0.9, z + 0.5), 0.6, 1.8, 0.6);
            var hidden = net.minecraft.world.entity.Entity.collideBoundingBox(me, new net.minecraft.world.phys.Vec3(3, 0, 0), box, me.level(), java.util.List.of());
            var seen = net.minecraft.world.entity.Entity.collideBoundingBox(me, new net.minecraft.world.phys.Vec3(-3, 0, 0), box, me.level(), java.util.List.of());
            log("collision: through hidden-layer wall dx=" + hidden.x + " (want 3), visible wall dx=" + seen.x + " (want about -1.2)");
        });
        // --- side-button snap cycle: X(0) -> Z(270) -> B(180) -> C(90) -> X; from between Z and X: forward Z, back X
        step(5, () -> {
            StringBuilder sb = new StringBuilder();
            double a = 0;
            for (int i = 0; i < 4; i++) {
                a = Rotation4.nextQuarter(a, -1);
                sb.append(Math.round(Math.toDegrees(((a % (2 * Math.PI)) + 2 * Math.PI) % (2 * Math.PI)))).append(' ');
            }
            double mid = Math.toRadians(315);
            log("snap forward from 0: " + sb + "| from 315: forward " + Math.round(Math.toDegrees(Rotation4.nextQuarter(mid, -1)))
                    + " back " + Math.round(Math.toDegrees(Rotation4.nextQuarter(mid, 1)) % 360));
        });
        // --- Jade: a chest with items, read on the server through the 4D bridge
        step(5, () -> {
            cmd("fill " + (x - 2) + " " + py + " " + (z - 2) + " " + w + " " + (x - 2) + " " + (py + 2) + " " + (z + 2) + " " + w + " air");
            cmd("fill " + (x + 2) + " " + py + " " + (z - 2) + " " + (w + 1) + " " + (x + 2) + " " + (py + 2) + " " + (z + 2) + " " + (w + 1) + " air");
            cmd("setblock " + at(0, py, 2) + " chest{Items:[{Slot:0b,id:\"minecraft:diamond\",count:5},{Slot:1b,id:\"minecraft:blaze_rod\",count:3}]}");
            cmd("setblock " + at(2, py, 2) + " furnace{Items:[{Slot:0b,id:\"minecraft:raw_iron\",count:8},{Slot:1b,id:\"minecraft:coal\",count:4}]}");
        });
        step(20, () -> cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " 0 45 0"));
        step(60, () -> log("MARK jade-chest target=" + mc().hitResult + " cell " + (mc().hitResult instanceof net.minecraft.world.phys.BlockHitResult b ? mc().level.getBlockEntity(b.getBlockPos()) : null)));
        step(5, () -> cmd("tp @s " + (x + 2.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " 0 45 0"));
        step(60, () -> log("MARK jade-furnace"));
        // --- a nether portal frame in the w-y plane (x and z fixed), lit with fire
        int fx = 6, fz = 2;
        step(5, () -> {
            cmd("fill " + (x + fx) + " " + py + " " + (z + fz) + " " + w + " " + (x + fx) + " " + (py + 4) + " " + (z + fz) + " " + (w + 3) + " obsidian");
            cmd("fill " + (x + fx) + " " + (py + 1) + " " + (z + fz) + " " + (w + 1) + " " + (x + fx) + " " + (py + 3) + " " + (z + fz) + " " + (w + 2) + " air");
        });
        step(10, () -> cmd("setblock " + (x + fx) + " " + (py + 1) + " " + (z + fz) + " " + (w + 1) + " fire"));
        step(10, () -> server(l -> {
            var w4 = dev.tetraform.world.ServerWorld4.get(l);
            StringBuilder sb = new StringBuilder();
            for (int yy = 1; yy <= 3; yy++) for (int ww = 1; ww <= 2; ww++) {
                var s = w4.getBlock(new dev.tetraform.math.BlockPos4(x + fx, py + yy, z + fz, w + ww));
                sb.append(s.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL) ? "P" + s.getValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS) : s.getBlock().getName().getString()).append(' ');
            }
            log("w-y portal blocks: " + sb);
        }));
        // walk into it from the view where it faces you (zw 90: the slice holds x, y and w)
        step(10, () -> cmd("tp @s " + (x + fx - 2.5) + " " + (py + 1) + " " + (z + fz + 0.5) + " " + (w + 1.5) + " -90 0 90"));
        step(120, () -> log("MARK wy-portal"));
        step(10, () -> cmd("tp @s " + (x + fx + 0.5) + " " + (py + 1) + " " + (z + fz + 0.5) + " " + (w + 1.5) + " -90 0 90"));
        step(200, () -> log("dimension after w-y portal: " + mc().level.dimension().identifier() + " 4D=" + ClientState4.active + " pos4 " + ClientState4.pos));
        step(60, () -> {
            ClientState4.setZW(0);
            log("MARK nether-arrival");
        });
        // --- the 4D Nether: terrain and a fortress with a blaze spawner
        step(10, () -> serverHere((l, sp) -> {
            var w4 = dev.tetraform.world.ServerWorld4.get(l);
            if (w4 == null) {
                log("nether is not 4D");
                return;
            }
            var sp4 = dev.tetraform.world.Fortress4.nearestBlazeSpawner(w4.generator().seed(), ServerWorld4Pos.of(sp));
            log("nearest fortress blaze spawner: " + sp4);
            if (sp4 != null) {
                room4[0] = sp4.x(); room4[1] = sp4.y(); room4[2] = sp4.z(); room4[3] = sp4.w();
            }
        }));
        step(10, () -> cmd("tp @s " + (room4[0] + 3.5) + " " + (room4[1] - 1) + " " + (room4[2] + 0.5) + " " + (room4[3] + 0.5) + " 90 10 0"));
        step(200, () -> server2(l -> {
            var w4 = dev.tetraform.world.ServerWorld4.get(l);
            var b = w4.getBlock(new dev.tetraform.math.BlockPos4(room4[0], room4[1], room4[2], room4[3]));
            var be = w4.vanillaBlockEntity(new dev.tetraform.math.BlockPos4(room4[0], room4[1], room4[2], room4[3]));
            log("fortress spawner block " + b + " entity " + (be == null ? null : be.saveWithoutMetadata(l.registryAccess())));
        }));
        step(10, () -> log("MARK fortress"));
        step(10, () -> cmd("tp @s " + (room4[0] + 0.5) + " " + (room4[1] + 30) + " " + (room4[2] + 0.5) + " " + (room4[3] + 0.5) + " 0 40 0"));
        step(100, () -> log("MARK nether-view"));
        // --- the 4D End: through an end portal (from here, as vanilla allows from any dimension but the End)
        step(10, () -> serverHere((l, sp) -> {
            var t = ((net.minecraft.world.level.block.EndPortalBlock) net.minecraft.world.level.block.Blocks.END_PORTAL).getPortalDestination(l, sp, sp.blockPosition());
            if (t != null) sp.teleport(t);
        }));
        step(200, () -> log("dimension after end portal: " + mc().level.dimension().identifier() + " 4D=" + ClientState4.active + " pos4 " + ClientState4.pos));
        step(20, () -> log("MARK end-arrival"));
        step(200, () -> server2(l -> {
            int dragons = 0, crystals = 0;
            for (var e : l.getAllEntities()) {
                if (e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon) dragons++;
                if (e instanceof net.minecraft.world.entity.boss.enderdragon.EndCrystal) crystals++;
            }
            var w4 = dev.tetraform.world.ServerWorld4.get(l);
            int top = w4.level().heightAt(0, 0, 0);
            log("end: dragons " + dragons + " crystals " + crystals + " centre top y " + top + " block " + w4.getBlock(new dev.tetraform.math.BlockPos4(0, top, 0, 0)));
        }));
        step(10, () -> {
            cmd("gamemode spectator");
            cmd("tp @s 60.5 110 0.5 0.5 90 35 0");
        });
        step(150, () -> log("MARK end-island"));
        step(10, () -> {
            mc().player.getAbilities().flying = true;
            cmd("tp @s 1400.5 120 0.5 0.5 90 35 0");
        });
        step(100, () -> server2(l -> {
            var w4 = dev.tetraform.world.ServerWorld4.get(l);
            String c = w4.generator().structures.locate(new Vec4(1400, 100, 0, 0), "end_city");
            log("nearest end city: " + c);
            if (c != null) {
                String[] f = c.substring(c.indexOf(" at ") + 4, c.indexOf(" (", c.indexOf(" at "))).split(" ");
                room4[0] = Integer.parseInt(f[0]); room4[1] = Integer.parseInt(f[1]); room4[2] = Integer.parseInt(f[2]); room4[3] = Integer.parseInt(f[3]);
            }
        }));
        step(10, () -> {
            mc().player.getAbilities().flying = true;
            cmd("tp @s " + (room4[0] - 30.5) + " " + (room4[1] + 40) + " " + (room4[2] + 0.5) + " " + (room4[3] + 0.5) + " -90 30 0");
        });
        step(300, () -> log("MARK end-city"));
        step(10, () -> server2(l -> {
            int frames = 0, shulkers = 0;
            for (var e : l.getAllEntities()) {
                if (e instanceof net.minecraft.world.entity.decoration.ItemFrame f && f.getItem().is(net.minecraft.world.item.Items.ELYTRA)) frames++;
                if (e instanceof net.minecraft.world.entity.monster.Shulker) shulkers++;
            }
            log("end city entities: elytra frames " + frames + " shulkers " + shulkers + "; " + about(l));
        }));
        step(20, () -> log("MARK done"));
        step(40, () -> mc().stop());
    }

    private static final int[] room4 = new int[4];

    /** Server side: finds the nearest structure of a kind and puts the player in view of it (one layer over if asked). */
    private static void visitStructure(net.minecraft.server.level.ServerLevel l, net.minecraft.server.level.ServerPlayer sp, String kind, int layer) {
        var w4 = dev.tetraform.world.ServerWorld4.get(l);
        if (w4 == null) {
            log("not in a 4D level: " + l.dimension().identifier());
            return;
        }
        // bastions: search in terrain no earlier run has generated
        Vec4 from = dev.tetraform.world.ServerWorld4.state(sp).pos;
        if (kind.startsWith("bastion")) from = from.add(0, 0, 0, 1500 + (System.currentTimeMillis() / 1000 % 50) * 300);
        String r = w4.generator().structures.locate(from, kind);
        log("nearest " + kind + ": " + r);
        if (r == null) return;
        String plane = r.substring(r.indexOf("(") + 1, r.indexOf(" plane"));
        String[] f = r.substring(r.indexOf(" at ") + 4, r.indexOf(" (", r.indexOf(" at "))).split(" ");
        double px = Integer.parseInt(f[0]) + 0.5, py = Integer.parseInt(f[1]), pz = Integer.parseInt(f[2]) + 0.5, pw = Integer.parseInt(f[3]) + 0.5;
        boolean xz = plane.equals("XZ") || plane.equals("ZX");
        // look at the plane the structure lies in: x-z planes from zw 0, x-w planes from zw 90 (the slice is x, y, w)
        var frame = dev.tetraform.math.SliceFrame.zw(xz ? 0 : Math.PI / 2);
        if (xz) pw += layer; else pz += layer;
        double back = kind.startsWith("bastion") ? 0 : 28;
        Vec4 at = xz ? new Vec4(px, py + 22, pz - back, pw) : new Vec4(px, py + 22, pz, pw - back);
        if (kind.startsWith("bastion")) at = new Vec4(px, py + 8, pz, pw);
        w4.teleport(sp, at, frame, 0, kind.startsWith("bastion") ? 20 : 35);
        log("viewing " + kind + " layer +" + layer + " from " + at);
        if (kind.startsWith("bastion")) {
            StringBuilder sb = new StringBuilder();
            for (int d = -3; d <= 4; d++) {
                int n = 0;
                for (int a = -45; a <= 45; a++) for (int b = -45; b <= 45; b++) for (int yy = 30; yy < 100; yy++) {
                    int bx = (int) Math.floor(px) + a, bz = (int) Math.floor(pz) + b, bw = (int) Math.floor(pw), cz = bz;
                    if (xz) bw += d; else cz = bz + d;
                    var st = w4.getBlock(new dev.tetraform.math.BlockPos4(bx, yy, xz ? bz : cz, bw));
                    if (st.getBlock().getDescriptionId().contains("blackstone")) n++;
                }
                sb.append(d).append(':').append(n).append(' ');
            }
            log("bastion blackstone blocks per layer offset: " + sb);
        }
    }

    private static void countProjectiles(String when) {
        serverHere((l, sp) -> {
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (var e : l.getAllEntities()) {
                if (e instanceof net.minecraft.world.entity.projectile.Projectile) {
                    n++;
                    if (n <= 4) sb.append(e.getType().toShortString()).append(" at ").append(e.blockPosition()).append(" w ")
                            .append(String.format("%.2f", dev.tetraform.world.W4.get(e))).append(" v ").append(e.getDeltaMovement()).append("; ");
                }
                if (e instanceof net.minecraft.world.entity.monster.zombie.Zombie zb && zb.entityTags().contains("wtarget")) sb.append("W-TARGET zombie hp ").append(zb.getHealth()).append("; ");
            }
            log(when + ": server using=" + sp.isUsingItem() + " ticks=" + sp.getTicksUsingItem() + " item=" + sp.getUseItem() + " projectiles " + n + " | " + sb.toString().replaceAll("(zombie hp 20.0; )+", ""));
        });
        log(when + " client: projectiles " + java.util.stream.StreamSupport.stream(mc().level.entitiesForRendering().spliterator(), false)
                .filter(e -> e instanceof net.minecraft.world.entity.projectile.Projectile).count() + " using=" + mc().player.isUsingItem()
                + " particles " + mc().particleEngine.countParticles());
    }

    private static void logPickup(String when) {
        serverHere((l, sp) -> {
            StringBuilder sb = new StringBuilder();
            for (var e : l.getAllEntities()) {
                if (e instanceof net.minecraft.world.entity.item.ItemEntity it && it.distanceToSqr(sp) < 400) {
                    sb.append(it.getItem()).append(" at ").append(String.format("%.2f %.2f %.2f w %.2f", it.getX(), it.getY(), it.getZ(), dev.tetraform.world.W4.get(it)))
                            .append(" delay?; ");
                }
            }
            int dirt = sp.getInventory().countItem(net.minecraft.world.item.Items.DIRT), stone = sp.getInventory().countItem(net.minecraft.world.item.Items.STONE),
                    sand = sp.getInventory().countItem(net.minecraft.world.item.Items.SAND);
            log(when + ": inventory dirt " + dirt + " stone " + stone + " sand " + sand + " | player vanilla "
                    + String.format("%.2f %.2f %.2f", sp.getX(), sp.getY(), sp.getZ()) + " W attachment " + dev.tetraform.world.W4.get(sp)
                    + " pos4 " + dev.tetraform.world.ServerWorld4.state(sp).pos + " | items: " + sb);
        });
    }

    private static void logMenu(String when) {
        serverHere((l, sp) -> log(when + ": server menu " + sp.containerMenu.getClass().getSimpleName() + " | client screen "
                + (mc().gui.screen() == null ? "none" : mc().gui.screen().getClass().getSimpleName())));
    }

    /** 0.3.10: drawing a bow while looking at a block, and swimming out of water onto a one-block bank. */
    private static void buildBowWater() {
        int py = 150;
        step(0, () -> {
            if (!mc().player.isAlive()) mc().player.respawn();
        });
        step(60, () -> serverHere((l, sp) -> {
            if (l.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
                sp.teleport(sp.findRespawnPositionAndUseSpawnBlock(false, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
            }
        }));
        step(140, () -> {
            cmd("gamemode creative");
            cmd("tp @s ~" + (300 + (int) (System.currentTimeMillis() % 400)) + " " + py + " ~ ~");
        });
        step(80, () -> {
            Vec4 p = ClientState4.pos;
            x = (int) Math.floor(p.x()); z = (int) Math.floor(p.z()); w = (int) Math.floor(p.w()); y = py;
            cmd("time set day");
            cmd("fill " + (x - 8) + " " + (py - 1) + " " + (z - 8) + " " + (w - 8) + " " + (x + 8) + " " + (py - 1) + " " + (z + 8) + " " + (w + 8) + " grass_block");
            cmd("fill " + (x - 8) + " " + py + " " + (z - 8) + " " + (w - 8) + " " + (x + 8) + " " + (py + 5) + " " + (z + 8) + " " + (w + 8) + " air");
            cmd("fill " + (x + 3) + " " + (py - 3) + " " + (z - 2) + " " + (w - 2) + " " + (x + 7) + " " + (py - 3) + " " + (z + 2) + " " + (w + 2) + " stone");
            cmd("fill " + (x + 3) + " " + (py - 2) + " " + (z - 2) + " " + (w - 2) + " " + (x + 7) + " " + (py - 1) + " " + (z + 2) + " " + (w + 2) + " water");
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " -90 60 0");
            cmd("clear @s");
            // never fall to death if the platform isn't there yet
            cmd("effect give @s slow_falling 600 0 true");
            cmd("effect give @s resistance 600 4 true");
        });
        // the teleport may arrive a tick before the floor does: see whether that is how one falls through
        for (int i = 0; i < 12; i++) step(1, () -> log("landing: y " + mc().player.getY() + " floor "
                + !ClientState4.LEVEL.getBlock(new dev.tetraform.math.BlockPos4(x, py - 1, z, w)).isAir() + " ground " + mc().player.onGround()));
        step(5, () -> cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " -90 60 0"));
        step(20, () -> {
            boolean floor = !ClientState4.LEVEL.getBlock(new dev.tetraform.math.BlockPos4(x, py - 1, z, w)).isAir();
            log("floor under the player: " + floor + ", y " + mc().player.getY());
            if (floor) cmd("gamemode survival");
        });
        step(20, () -> {
            cmd("give @s bow");
            cmd("give @s arrow 5");
        });
        step(20, () -> {
            mc().player.getInventory().setSelectedSlot(0);
            log("bow test: holding " + mc().player.getMainHandItem() + " target " + ClientState4.target);
            mc().options.keyUse.setDown(true);
            net.minecraft.client.KeyMapping.click(mc().options.keyUse.getKey());
        });
        step(10, () -> serverHere((l, sp) -> log("bow drawing: client using=" + mc().player.isUsingItem() + " server using=" + sp.isUsingItem())));
        step(15, () -> countProjectiles("bow before release"));
        step(5, () -> mc().options.keyUse.setDown(false));
        step(1, () -> countProjectiles("bow 1 tick after release"));
        step(4, () -> countProjectiles("bow 5 ticks after release"));
        step(5, () -> serverHere((l, sp) -> log("after release: client using=" + mc().player.isUsingItem() + " arrows left " + sp.getInventory().countItem(net.minecraft.world.item.Items.ARROW)
                + " arrows flying " + l.getEntitiesOfClass(net.minecraft.world.entity.projectile.arrow.AbstractArrow.class, sp.getBoundingBox().inflate(40)).size())));
        // swim to the -x bank (straight view) and to the +w bank (view turned 90), holding forward and jump
        swimOut("straight", () -> cmd("tp @s " + (x + 5.5) + " " + (py - 1.6) + " " + (z + 0.5) + " " + (w + 0.5) + " 90 0 0"), py, 0);
        swimOut("turned", () -> cmd("tp @s " + (x + 5.5) + " " + (py - 1.6) + " " + (z + 0.5) + " " + (w + 0.5) + " 0 0 90"), py, 1);
        step(20, () -> log("MARK done"));
        step(20, () -> mc().stop());
    }

    private static void swimOut(String name, Runnable start, int py, int axis) {
        step(10, start);
        step(20, () -> {
            log("swim " + name + " start " + ClientState4.pos);
            mc().options.keyUp.setDown(true);
            mc().options.keyJump.setDown(true);
        });
        for (int i = 0; i < 12; i++) step(5, () -> {
            Vec4 p = ClientState4.pos;
            log("swim " + name + " " + p);
            // stop walking as soon as we're up on the bank, so we never wander off the platform
            if (p.y() >= py - 0.01 && (axis == 0 ? p.x() < x + 3 : Math.abs(p.w() - (w + 0.5)) >= 2.8)) {
                mc().options.keyUp.setDown(false);
                mc().options.keyJump.setDown(false);
            }
        });
        step(1, () -> {
            mc().options.keyUp.setDown(false);
            mc().options.keyJump.setDown(false);
            Vec4 p = ClientState4.pos;
            boolean out = p.y() >= py - 0.01 && (axis == 0 ? p.x() < x + 3 : Math.abs(p.w() - (w + 0.5)) >= 2.8);
            log("swim " + name + " result: " + (out ? "OUT on the bank" : "still in the water") + " at " + p);
        });
    }

    /** Crafting table and chest menus stay open, straight and with the view turned; hitting faded mobs; animals and food. */
    private static void buildMenus() {
        int py = 150;
        step(0, () -> {
            if (!mc().player.isAlive()) mc().player.respawn();
        });
        step(60, () -> serverHere((l, sp) -> {
            if (l.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
                sp.teleport(sp.findRespawnPositionAndUseSpawnBlock(false, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
            }
        }));
        step(140, () -> {
            cmd("gamemode creative");
            cmd("tp @s ~" + (300 + (int) (System.currentTimeMillis() % 400)) + " " + py + " ~ ~");
        });
        step(80, () -> {
            Vec4 p = ClientState4.pos;
            x = (int) Math.floor(p.x()); z = (int) Math.floor(p.z()); w = (int) Math.floor(p.w()); y = py;
            cmd("time set day");
            cmd("fill " + (x - 8) + " " + (py - 1) + " " + (z - 8) + " " + (w - 8) + " " + (x + 8) + " " + (py - 1) + " " + (z + 8) + " " + (w + 8) + " grass_block");
            cmd("fill " + (x - 8) + " " + py + " " + (z - 8) + " " + (w - 8) + " " + (x + 8) + " " + (py + 5) + " " + (z + 8) + " " + (w + 8) + " air");
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " -90 30 0");
            cmd("gamemode survival");
            cmd("clear @s");
        });
        step(20, () -> {
            cmd("setblock " + at(2, py, 0) + " crafting_table");
            cmd("setblock " + at(2, py, 2) + " chest");
        });
        step(10, () -> mc().player.setXRot(35));
        step(10, () -> {
            log("target " + ClientState4.target);
            net.minecraft.client.KeyMapping.click(mc().options.keyUse.getKey());
        });
        step(3, () -> logMenu("crafting table at zw 0, just opened"));
        step(40, () -> logMenu("crafting table at zw 0, 2 s later"));
        // craft: a log from the hotbar (menu slot 37) into the grid (slot 1), then shift-click the result (slot 0)
        step(5, () -> cmd("give @s oak_log 2"));
        step(10, () -> {
            var menu = mc().player.containerMenu;
            mc().gameMode.handleContainerInput(menu.containerId, 37, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, mc().player);
            mc().gameMode.handleContainerInput(menu.containerId, 1, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, mc().player);
        });
        step(10, () -> serverHere((l, sp) -> log("crafting grid: slot1 " + sp.containerMenu.getSlot(1).getItem() + " result " + sp.containerMenu.getSlot(0).getItem())));
        step(5, () -> mc().gameMode.handleContainerInput(mc().player.containerMenu.containerId, 0, 0, net.minecraft.world.inventory.ContainerInput.QUICK_MOVE, mc().player));
        step(10, () -> serverHere((l, sp) -> log("after taking the result: planks in inventory " + sp.getInventory().countItem(net.minecraft.world.item.Items.OAK_PLANKS))));
        step(5, () -> mc().player.closeContainer());
        // turned and walked: the on-screen position no longer matches the world one
        step(10, () -> cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " -90 30 90"));
        step(20, () -> mc().options.keyLeft.setDown(true));
        step(6, () -> mc().options.keyLeft.setDown(false));
        step(10, () -> mc().options.keyRight.setDown(true));
        step(6, () -> mc().options.keyRight.setDown(false));
        step(20, () -> {
            log("turned, back at " + ClientState4.pos + " target " + ClientState4.target);
            net.minecraft.client.KeyMapping.click(mc().options.keyUse.getKey());
        });
        step(3, () -> logMenu("crafting table at zw 90, just opened"));
        step(40, () -> logMenu("crafting table at zw 90, 2 s later"));
        step(5, () -> mc().player.closeContainer());
        // hitting faded creatures: one a layer off (half see-through), one nearly two layers off (very faint)
        step(10, () -> {
            cmd("gamemode creative");
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " -90 12 0");
            cmd("summon zombie " + (x + 3.5) + " " + py + " " + (z + 0.5) + " " + (w + 1.5) + " {NoAI:1b,PersistenceRequired:1b,Tags:[\"f1\"]}");
        });
        step(30, () -> log("aim at layer-1 zombie: target " + ClientState4.targetEntity + " alpha " + (ClientState4.targetEntity == null ? -1 : EntityView4.alpha(ClientState4.targetEntity))));
        step(2, () -> net.minecraft.client.KeyMapping.click(mc().options.keyAttack.getKey()));
        step(10, () -> serverHere((l, sp) -> {
            for (var e : l.getAllEntities()) if (e.entityTags().contains("f1")) log("layer-1 zombie after one hit: hp " + ((net.minecraft.world.entity.LivingEntity) e).getHealth() + " removed " + e.isRemoved());
        }));
        step(5, () -> {
            cmd("kill @e[tag=f1]");
            cmd("summon zombie " + (x + 3.5) + " " + py + " " + (z + 0.5) + " " + (w + 2.6) + " {NoAI:1b,PersistenceRequired:1b,Tags:[\"f2\"]}");
        });
        step(30, () -> log("aim at faint zombie (2.1 layers off): target " + ClientState4.targetEntity + " alpha " + (ClientState4.targetEntity == null ? -1 : EntityView4.alpha(ClientState4.targetEntity))));
        step(2, () -> mc().player.setYRot(-80));
        step(5, () -> log("aim 10 degrees beside it: target " + ClientState4.targetEntity));
        step(5, () -> cmd("kill @e[tag=f2]"));
        // animals: a cow two layers off follows wheat; two cows in love two layers apart find each other
        step(5, () -> {
            cmd("give @s wheat 8");
            mc().player.getInventory().setSelectedSlot(0);
            cmd("summon cow " + (x + 5.5) + " " + py + " " + (z + 0.5) + " " + (w + 2.5) + " {Tags:[\"c1\"],PersistenceRequired:1b}");
        });
        step(5, () -> log("held " + mc().player.getMainHandItem()));
        step(100, () -> serverHere((l, sp) -> {
            for (var e : l.getAllEntities()) if (e.entityTags().contains("c1")) log("cow tempted by wheat: W " + dev.tetraform.world.W4.get(e) + " (player W " + dev.tetraform.world.W4.get(sp) + ") distance " + Math.sqrt(e.distanceToSqr(sp)));
        }));
        step(5, () -> {
            cmd("clear @s");
            cmd("kill @e[tag=c1]");
            cmd("summon cow " + (x - 4.5) + " " + py + " " + (z + 3.5) + " " + (w + 0.5) + " {Tags:[\"m\"],InLove:600,PersistenceRequired:1b}");
            cmd("summon cow " + (x - 3.5) + " " + py + " " + (z + 4.5) + " " + (w + 2.5) + " {Tags:[\"m\"],InLove:600,PersistenceRequired:1b}");
        });
        step(200, () -> serverHere((l, sp) -> {
            StringBuilder sb = new StringBuilder();
            int cows = 0, babies = 0;
            for (var e : l.getAllEntities()) {
                if (!(e instanceof net.minecraft.world.entity.animal.cow.Cow c) || e.distanceToSqr(sp) > 400) continue;
                cows++;
                if (c.isBaby()) babies++;
                if (e.entityTags().contains("m")) sb.append(String.format("W %.2f ", dev.tetraform.world.W4.get(e)));
            }
            log("cows in love: " + sb + "| cows nearby " + cows + ", babies " + babies);
        }));
        step(20, () -> log("MARK done"));
        step(40, () -> mc().stop());
    }

    /** Picking up block drops and loose items, straight and with the view turned. */
    private static void buildPickup() {
        int py = 150;
        step(0, () -> {
            if (!mc().player.isAlive()) mc().player.respawn();
        });
        step(60, () -> serverHere((l, sp) -> {
            if (l.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
                sp.teleport(sp.findRespawnPositionAndUseSpawnBlock(false, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
            }
        }));
        step(140, () -> {
            cmd("gamemode creative");
            cmd("tp @s ~" + (300 + (int) (System.currentTimeMillis() % 400)) + " " + py + " ~ ~");
        });
        step(80, () -> {
            Vec4 p = ClientState4.pos;
            x = (int) Math.floor(p.x()); z = (int) Math.floor(p.z()); w = (int) Math.floor(p.w()); y = py;
            cmd("time set day");
            cmd("fill " + (x - 6) + " " + (py - 1) + " " + (z - 6) + " " + (w - 6) + " " + (x + 6) + " " + (py - 1) + " " + (z + 6) + " " + (w + 6) + " stone");
            cmd("fill " + (x - 6) + " " + py + " " + (z - 6) + " " + (w - 6) + " " + (x + 6) + " " + (py + 5) + " " + (z + 6) + " " + (w + 6) + " air");
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " -90 55 0");
            cmd("gamemode survival");
            cmd("clear @s");
        });
        // mine a dirt block in front
        step(20, () -> cmd("setblock " + at(1, py - 1, 0) + " dirt"));
        step(10, () -> {
            mc().options.keyAttack.setDown(true);
            net.minecraft.client.KeyMapping.click(mc().options.keyAttack.getKey());
        });
        step(25, () -> mc().options.keyAttack.setDown(false));
        step(5, () -> logPickup("dirt just broken"));
        step(40, () -> logPickup("dirt 2 s later"));
        // a loose item dropped right at the player's feet
        step(5, () -> cmd("summon item " + (x + 0.5) + " " + (py + 0.5) + " " + (z + 1.5) + " " + (w + 0.5) + " {Item:{id:\"minecraft:stone\",count:3}}"));
        step(40, () -> logPickup("stone at zw 0, 2 s later"));
        // turned into W: an item one block along +W (in view at zw 90)
        step(5, () -> cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " 0 30 90"));
        step(20, () -> cmd("summon item " + (x + 0.5) + " " + (py + 0.5) + " " + (z + 0.5) + " " + (w + 1.5) + " {Item:{id:\"minecraft:sand\",count:2}}"));
        step(40, () -> logPickup("sand at zw 90, 2 s later"));
        // turned and walking: the vanilla (on-screen) position drifts from the world position
        step(5, () -> mc().options.keyUp.setDown(true));
        step(20, () -> mc().options.keyUp.setDown(false));
        step(10, () -> {
            Vec4 p = ClientState4.pos;
            log("walked to " + p);
            cmd("summon item " + p.x() + " " + (p.y() + 0.5) + " " + p.z() + " " + (p.w() + 0.6) + " {Item:{id:\"minecraft:stone\",count:5}}");
        });
        step(40, () -> logPickup("stone after walking along W at zw 90, 2 s later (want stone 8)"));
        step(5, () -> ClientState4.setZW(0));
        step(20, () -> logPickup("after turning back"));
        // creatures on the slice, 1 layer off and 3 layers off (default fade distance 2)
        step(10, () -> {
            cmd("gamemode creative");
            cmd("kill @e[type=item]");
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " -90 10 0");
            cmd("summon zombie " + (x + 4.5) + " " + py + " " + (z - 1.5) + " " + (w + 0.5) + " {NoAI:1b,PersistenceRequired:1b}");
            cmd("summon zombie " + (x + 4.5) + " " + py + " " + (z + 0.5) + " " + (w + 1.5) + " {NoAI:1b,PersistenceRequired:1b}");
            cmd("summon zombie " + (x + 4.5) + " " + py + " " + (z + 2.5) + " " + (w + 3.5) + " {NoAI:1b,PersistenceRequired:1b}");
            cmd("time set 18000");
        });
        step(60, () -> log("MARK fade"));
        // the Mods page config screen, with the client section open
        step(5, () -> {
            var c = net.neoforged.fml.ModList.get().getModContainerById("tetraform").orElseThrow();
            mc().setScreenAndShow(new net.neoforged.neoforge.client.gui.ConfigurationScreen(c, null));
        });
        step(20, () -> log("MARK config-screen"));
        step(5, () -> mc().setScreenAndShow(null));
        step(20, () -> cmd("gamemode creative"));
        step(20, () -> log("MARK done"));
        step(40, () -> mc().stop());
    }

    /** Bows, snowballs and tridents through the real mouse input, and block-break particles. */
    private static void buildProjectiles() {
        int py = 150;
        step(0, () -> {
            if (!mc().player.isAlive()) mc().player.respawn();
        });
        step(60, () -> serverHere((l, sp) -> {
            if (l.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
                sp.teleport(sp.findRespawnPositionAndUseSpawnBlock(false, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
            }
        }));
        step(140, () -> {
            cmd("gamemode creative");
            cmd("tp @s ~" + (300 + (int) (System.currentTimeMillis() % 400)) + " " + py + " ~ ~");
        });
        step(80, () -> {
            Vec4 p = ClientState4.pos;
            x = (int) Math.floor(p.x()); z = (int) Math.floor(p.z()); w = (int) Math.floor(p.w()); y = py;
            cmd("time set day");
            cmd("fill " + at(-8, py - 1, -2) + " " + at(30, py - 1, 2) + " stone");
            cmd("fill " + at(-8, py, -2) + " " + at(30, py + 6, 2) + " air");
            cmd("gamemode survival");
            cmd("clear @s");
            cmd("give @s bow");
            cmd("give @s arrow 64");
            cmd("give @s snowball 16");
            cmd("summon zombie " + (x + 12.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " {NoAI:1b,PersistenceRequired:1b}");
        });
        // yaw -90 faces +x
        step(20, () -> {
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " -90 -2 0");
            mc().player.getInventory().setSelectedSlot(0);
        });
        step(30, () -> {
            log("held " + mc().player.getMainHandItem() + " target " + ClientState4.target + " hit " + mc().hitResult.getType());
            mc().options.keyUse.setDown(true);
            net.minecraft.client.KeyMapping.click(mc().options.keyUse.getKey());
        });
        step(25, () -> countProjectiles("bow drawn"));
        step(1, () -> mc().options.keyUse.setDown(false));
        step(10, () -> countProjectiles("bow released (air)"));
        step(40, () -> {
            countProjectiles("arrow 2 s later");
            log("MARK arrow");
        });
        // bow while looking at the floor close by (the 4D crosshair has a block)
        step(5, () -> mc().player.setXRot(60));
        step(5, () -> {
            log("floor target " + ClientState4.target);
            mc().options.keyUse.setDown(true);
            net.minecraft.client.KeyMapping.click(mc().options.keyUse.getKey());
        });
        step(25, () -> countProjectiles("bow drawn at floor"));
        step(1, () -> mc().options.keyUse.setDown(false));
        step(10, () -> countProjectiles("bow released (floor)"));
        // snowball
        step(10, () -> {
            mc().player.setXRot(-5);
            mc().player.getInventory().setSelectedSlot(2);
        });
        step(5, () -> {
            log("held " + mc().player.getMainHandItem());
            net.minecraft.client.KeyMapping.click(mc().options.keyUse.getKey());
        });
        step(3, () -> countProjectiles("snowball thrown"));
        step(20, () -> {
            countProjectiles("snowball 1 s later");
            log("MARK snowball");
        });
        // turned a quarter into W (zw 90): facing local +z means facing +W. A zombie 12 blocks along +W.
        step(10, () -> {
            cmd("kill @e[type=zombie]");
            cmd("time set 18000");
            cmd("fill " + (x - 2) + " " + (py - 1) + " " + (z - 1) + " " + (w - 2) + " " + (x + 2) + " " + (py - 1) + " " + (z + 1) + " " + (w + 30) + " stone");
            cmd("fill " + (x - 2) + " " + py + " " + (z - 1) + " " + (w - 2) + " " + (x + 2) + " " + (py + 5) + " " + (z + 1) + " " + (w + 30) + " air");
        });
        step(10, () -> {
            cmd("kill @e[type=arrow]");
            cmd("summon zombie " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 12.5) + " {NoAI:1b,PersistenceRequired:1b,Tags:[\"wtarget\"]}");
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " 0 -2 90");
            mc().player.getInventory().setSelectedSlot(0);
        });
        step(30, () -> {
            log("turned: zw " + Math.round(Math.toDegrees(ClientState4.zw)) + " look " + ClientState4.FRAME.lookDirection(mc().player.getYRot(), mc().player.getXRot()));
            mc().options.keyUse.setDown(true);
            net.minecraft.client.KeyMapping.click(mc().options.keyUse.getKey());
        });
        step(25, () -> mc().options.keyUse.setDown(false));
        step(3, () -> countProjectiles("turned: arrow just fired"));
        step(12, () -> {
            countProjectiles("turned: arrow 12 ticks later");
            log("MARK turned-arrow");
        });
        step(30, () -> countProjectiles("turned: arrow 2 s later (zombie hit?)"));
        // a snowball at zw 45 (half way between x-z and x-w)
        step(5, () -> {
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " 0 -10 45");
            mc().player.getInventory().setSelectedSlot(2);
        });
        step(20, () -> net.minecraft.client.KeyMapping.click(mc().options.keyUse.getKey()));
        step(4, () -> countProjectiles("zw 45: snowball"));
        step(10, () -> countProjectiles("zw 45: snowball 10 ticks later"));
        // block break particles: mine a dirt block in survival, back at zw 0
        step(10, () -> {
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " -90 55 0");
            mc().player.getInventory().setSelectedSlot(3);
            cmd("setblock " + at(1, py - 1, 0) + " dirt");
        });
        step(10, () -> {
            log("mine target " + ClientState4.target);
            mc().options.keyAttack.setDown(true);
            net.minecraft.client.KeyMapping.click(mc().options.keyAttack.getKey());
        });
        step(8, () -> log("MARK mining particles " + mc().particleEngine.countParticles() + " cracks " + Space4.CRACKS));
        step(9, () -> {
            mc().options.keyAttack.setDown(false);
            log("MARK broken particles " + mc().particleEngine.countParticles() + " block now " + ClientState4.LEVEL.getBlock(new dev.tetraform.math.BlockPos4(x + 1, py - 1, z, w)));
        });
        step(20, () -> cmd("gamemode creative"));
        // stacked villages, then bastions and ruined portals in the Nether (looked up and visited on the server)
        step(10, () -> cmd("gamemode spectator"));
        step(10, () -> serverHere((l, sp) -> visitStructure(l, sp, "village", 0)));
        step(200, () -> log("MARK village-layer"));
        step(5, () -> serverHere((l, sp) -> visitStructure(l, sp, "village", 1)));
        step(150, () -> log("MARK village-next-layer"));
        step(10, () -> serverHere((l, sp) -> {
            var nether = l.getServer().getLevel(net.minecraft.world.level.Level.NETHER);
            sp.teleport(new net.minecraft.world.level.portal.TeleportTransition(nether, new net.minecraft.world.phys.Vec3(0.5, 70, 0.5),
                    net.minecraft.world.phys.Vec3.ZERO, 0, 0, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
        }));
        step(150, () -> serverHere((l, sp) -> visitStructure(l, sp, "bastion_remnant", 0)));
        step(200, () -> log("MARK bastion"));
        step(5, () -> serverHere((l, sp) -> visitStructure(l, sp, "ruined_portal", 0)));
        step(150, () -> log("MARK nether-ruined-portal"));
        step(10, () -> serverHere((l, sp) -> {
            int piglins = 0, chests = 0;
            for (var e : l.getAllEntities()) if (e instanceof net.minecraft.world.entity.monster.piglin.AbstractPiglin) piglins++;
            log("bastion area: piglins " + piglins);
        }));
        step(20, () -> log("MARK done"));
        step(40, () -> mc().stop());
    }

    /** Server-thread action on the level the player is in. */
    private static void server2(java.util.function.Consumer<net.minecraft.server.level.ServerLevel> r) {
        serverHere((l, sp) -> r.accept(l));
    }

    private static final class ServerWorld4Pos {
        static Vec4 of(net.minecraft.server.level.ServerPlayer sp) {
            return dev.tetraform.world.ServerWorld4.state(sp).pos;
        }
    }

    /** How long a turn takes to fill the screen: fresh land, quarter turns, a tilted view, scrolling. */
    private static void buildTurns() {
        step(0, () -> {
            if (!mc().player.isAlive()) mc().player.respawn();
            mc().options.renderDistance().set(12);
            cmd("gamemode creative");
            cmd("time set 6000");
        });
        step(20, () -> {
            int far = Integer.getInteger("tetraform.selftest.x", new java.io.File("same.flag").exists() ? 77700 : 20000 + (int) (System.currentTimeMillis() / 1000 % 5000) * 20);
            cmd("tp @s " + far + " 110 100 0.5 0 20 0");
            mc().player.getAbilities().flying = true;
        });
        step(300, () -> {
            log("settled at " + ClientState4.pos + " missing columns " + TurnStats.missingColumns() + "; " + TurnStats.panels());
            log("MARK turn-0");
            log("limit " + dev.tetraform.client.render.PanelWarmer.limit() / (1 << 20) + " MB");
        });
        turn("first quarter turn", 90);
        turn("back to 0", 0);
        turn("to 270", 270);
        turn("to 180", 180);
        turn("to 45", 45);
        turn("to 50 (one notch)", 50);
        turn("to 55", 55);
        turn("to 0", 0);
        // scroll through a quarter turn, one notch every 2 ticks
        for (int i = 1; i <= 18; i++) {
            int a = i * 5;
            step(2, () -> ClientState4.setZW(Math.toRadians(a)));
        }
        step(70, () -> log("TURN after scrolling 90 degrees: " + TurnStats.report()));
        // walk into W (the hidden axis) for 5 s
        step(5, () -> Keys4.ANA.setDown(true));
        step(100, () -> Keys4.ANA.setDown(false));
        step(20, () -> log("walked along the hidden axis to " + ClientState4.pos + " heap " + (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1 << 20) + " MB"));
        step(20, () -> log("MARK done"));
        step(40, () -> mc().stop());
    }

    private static void turn(String name, int deg) {
        step(5, () -> ClientState4.setZW(Math.toRadians(deg)));
        step(4, () -> log("MARK turn-" + deg + "-200ms"));
        step(70, () -> log("TURN " + name + ": " + TurnStats.report()));
        step(1, () -> log("MARK turn-" + deg + "-after"));
    }

    private static void build() {
        // an earlier run may have left the player dead or in another dimension
        step(0, () -> {
            if (!mc().player.isAlive()) mc().player.respawn();
        });
        step(20, () -> serverHere((l, sp) -> {
            sp.setRespawnPosition(null, false);
            if (l.dimension() == net.minecraft.world.level.Level.OVERWORLD) return;
            var home = dev.tetraform.world.ServerWorld4.get(l.getServer().overworld());
            home.teleport(sp, home.findSurface(0.5, 0.5, 0.5), null);
        }));
        step(100, () -> log("starting in " + mc().level.dimension().identifier()));
        if (System.getProperty("tetraform.selftest.mode", "").startsWith("play")) {
            DevPlayTest.addSteps();
            return;
        }
        if ("parity".equals(System.getProperty("tetraform.selftest.mode")) || "redstone".equals(System.getProperty("tetraform.selftest.mode"))) {
            if ("redstone".equals(System.getProperty("tetraform.selftest.mode"))) step(1, DevLightTest::run);
            DevParityTest.addSteps();
            return;
        }
        if ("light".equals(System.getProperty("tetraform.selftest.mode"))) {
            step(1, DevLightTest::run);
            step(20, () -> mc().stop());
            return;
        }
        if (System.getProperty("tetraform.selftest.mode", "").startsWith("legacy")) {
            step(1, () -> {
                try {
                    DevLegacyTest.run(System.getProperty("tetraform.selftest.mode").endsWith("write"));
                } catch (Exception e) {
                    log("LEGACY FAIL " + e);
                }
            });
            step(20, () -> mc().stop());
            return;
        }
        if ("turns".equals(System.getProperty("tetraform.selftest.mode"))) {
            buildTurns();
            return;
        }
        if ("look".equals(System.getProperty("tetraform.selftest.mode"))) {
            buildLook();
            return;
        }
        if ("shaders".equals(System.getProperty("tetraform.selftest.mode"))) {
            buildShaders();
            return;
        }
        if ("bowwater".equals(System.getProperty("tetraform.selftest.mode"))) {
            buildBowWater();
            return;
        }
        if ("menus".equals(System.getProperty("tetraform.selftest.mode"))) {
            buildMenus();
            return;
        }
        if ("pickup".equals(System.getProperty("tetraform.selftest.mode"))) {
            buildPickup();
            return;
        }
        if ("proj".equals(System.getProperty("tetraform.selftest.mode"))) {
            buildProjectiles();
            return;
        }
        if ("dims".equals(System.getProperty("tetraform.selftest.mode"))) {
            buildDims();
            return;
        }
        int py = 150;
        // start somewhere new each run (earlier runs left portals behind)
        step(0, () -> {
            cmd("gamemode creative");
            cmd("tp @s ~" + (200 + (int) (System.currentTimeMillis() % 400)) + " " + py + " ~ ~");
        });
        step(80, () -> {
            Vec4 p = ClientState4.pos;
            x = (int) Math.floor(p.x()); z = (int) Math.floor(p.z()); w = (int) Math.floor(p.w()); y = py;
            log("start at " + x + " " + z + " " + w);
            cmd("gamemode creative");
            cmd("time set day");
            cmd("fill " + at(-8, py - 1, -8) + " " + at(8, py - 1, 8) + " stone");
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " 0 20 0");
        });
        // --- nether portal frame (x-y plane at z+4), lit with flint and steel through vanilla's item code
        step(40, () -> {
            cmd("fill " + at(2, py, 4) + " " + at(5, py + 4, 4) + " obsidian");
            cmd("fill " + at(3, py + 1, 4) + " " + at(4, py + 3, 4) + " air");
            cmd("item replace entity @s weapon.mainhand with flint_and_steel");
        });
        step(20, () -> useOnTop(x + 3, py, z + 4, w));
        step(20, () -> cmd("tetra probe " + at(3, py + 1, 4)));
        // --- chest and bed placed with vanilla placement
        step(10, () -> cmd("item replace entity @s weapon.mainhand with chest"));
        step(10, () -> useOnTop(x - 2, py - 1, z + 1, w));
        step(10, () -> cmd("item replace entity @s weapon.mainhand with red_bed"));
        step(10, () -> useOnTop(x - 4, py - 1, z - 2, w));
        step(10, () -> cmd("tetra probe " + at(-2, py, 1)));
        step(5, () -> cmd("tetra probe " + at(-4, py, -2)));
        // --- spawner with block entity data from the command
        step(10, () -> {
            // closed in all four dimensions (a room one W layer thick is open to the sky along W)
            cmd("fill " + (x - 9) + " " + (py - 8) + " " + (z - 1) + " " + (w - 1) + " " + (x - 1) + " " + (py - 2) + " " + (z + 7) + " " + (w + 1) + " stone");
            cmd("fill " + at(-8, py - 7, 0) + " " + at(-2, py - 3, 6) + " air");
        });
        step(10, () -> cmd("setblock " + at(-5, py - 7, 3) + " spawner{SpawnData:{entity:{id:\"minecraft:spider\"}},MinSpawnDelay:20,MaxSpawnDelay:40}"));
        step(200, () -> server(l -> {
            int n = 0;
            for (var e : l.getAllEntities()) if (e instanceof net.minecraft.world.entity.monster.spider.Spider && e.distanceToSqr(x, py, z) < 30 * 30) n++;
            log("spiders near the spawner: " + n);
            var w4 = dev.tetraform.world.ServerWorld4.get(l);
            var be = w4.vanillaBlockEntity(new dev.tetraform.math.BlockPos4(x - 5, py - 7, z + 3, w));
            dev.tetraform.world.Access4.inSlice(w4, w + 0.5, () -> {
                var sp = new net.minecraft.core.BlockPos(x - 4, py - 7, z + 4);
                var aabb = net.minecraft.world.entity.EntityTypes.SPIDER.getSpawnAABB(sp.getX() + 0.5, sp.getY(), sp.getZ() + 0.5);
                var spider = net.minecraft.world.entity.EntityTypes.SPIDER.create(l, net.minecraft.world.entity.EntitySpawnReason.SPAWNER);
                spider.snapTo(sp.getX() + 0.5, sp.getY(), sp.getZ() + 0.5, 0, 0);
                log("spawner checks: state=" + l.getBlockState(sp) + " below=" + l.getBlockState(sp.below())
                        + " noCollision=" + l.noCollision(aabb) + " noBlock=" + l.noBlockCollision(null, aabb) + " firstHit=" + (l.getBlockCollisions(null, aabb).iterator().hasNext() ? l.getBlockCollisions(null, aabb).iterator().next().bounds() : null) + " aabb=" + aabb + " raw=" + l.getRawBrightness(sp, 0) + " maxLocal=" + l.getMaxLocalRawBrightness(sp)
                        + " sky=" + l.getBrightness(net.minecraft.world.level.LightLayer.SKY, sp)
                        + " rules=" + net.minecraft.world.entity.SpawnPlacements.checkSpawnRules(net.minecraft.world.entity.EntityTypes.SPIDER, l,
                        net.minecraft.world.entity.EntitySpawnReason.SPAWNER, sp, l.getRandom())
                        + " mobRules=" + spider.checkSpawnRules(l, net.minecraft.world.entity.EntitySpawnReason.SPAWNER)
                        + " obstruction=" + spider.checkSpawnObstruction(l) + " nearPlayer=" + l.hasNearbyAlivePlayer(x - 4.5, py - 6.5, z + 3.5, 16)
                        + " spawnerEnabled=" + l.isSpawnerBlockEnabled());
            });
            log("spawner entity: " + be + " " + (be == null ? "" : be.saveWithoutMetadata(l.registryAccess())) + " block " + w4.getBlock(new dev.tetraform.math.BlockPos4(x - 5, py - 7, z + 3, w)));
        }));
        // --- eye of ender thrown into the air
        step(10, () -> {
            cmd("item replace entity @s weapon.mainhand with ender_eye");
            mc().player.setXRot(-60);
        });
        step(10, () -> mc().gameMode.useItem(mc().player, net.minecraft.world.InteractionHand.MAIN_HAND));
        step(10, () -> server(l -> {
            int n = 0;
            for (var e : l.getAllEntities()) if (e instanceof net.minecraft.world.entity.projectile.EyeOfEnder) n++;
            log("eyes of ender flying: " + n);
        }));
        step(5, () -> cmd("locate structure minecraft:stronghold"));
        // --- ender pearl: the 4D position must follow vanilla's teleport
        step(10, () -> {
            cmd("item replace entity @s weapon.mainhand with ender_pearl");
            mc().player.setXRot(55);
            log("before pearl pos " + ClientState4.pos);
        });
        step(10, () -> mc().gameMode.useItem(mc().player, net.minecraft.world.InteractionHand.MAIN_HAND));
        step(80, () -> log("after pearl pos " + ClientState4.pos));
        // --- creeper next to the platform: blocks must survive, damage reduced
        step(20, () -> {
            mc().player.setXRot(20);
            cmd("gamemode survival");
            cmd("summon creeper " + (x + 2.5) + " " + py + " " + (z - 1.5) + " " + (w + 0.5) + " {Tags:[\"t\"]}");
        });
        step(5, () -> server(l -> {
            for (var e : l.getAllEntities()) if (e instanceof net.minecraft.world.entity.monster.Creeper c && c.entityTags().contains("t")) {
                c.ignite();
                var sp = l.getServer().getPlayerList().getPlayers().get(0);
                float seen = dev.tetraform.world.Access4.inSlice(dev.tetraform.world.ServerWorld4.get(l), dev.tetraform.world.W4.get(c), () -> net.minecraft.world.level.ServerExplosion.getSeenPercent(c.position(), sp));
                log("test creeper: vanilla exposure " + seen + ", ground " + c.onGround() + " block below " + l.getBlockState(c.blockPosition().below()));
                log("test creeper lit at " + c.position() + " w " + dev.tetraform.world.W4.get(c) + ", player at " + ClientState4.pos + " health " + mc().player.getHealth() + " mode " + mc().gameMode.getPlayerMode());
            }
        }));
        step(60, () -> {
            server(l -> {
                for (var e : l.getAllEntities()) if (e.entityTags().contains("t")) log("test creeper still there: " + e + " swell " + ((net.minecraft.world.entity.monster.Creeper) e).getSwelling(1));
            });
            log("health after creeper: " + mc().player.getHealth());
            cmd("tetra probe " + at(2, py - 1, -2));
            cmd("gamerule tetraform:creepers_spare_terrain");
            cmd("gamemode creative");
            cmd("effect give @s instant_health 1 5");
        });
        // --- elytra glide
        step(20, () -> {
            cmd("item replace entity @s armor.chest with elytra");
            cmd("tp @s " + (x + 0.5) + " 220 " + (z + 0.5) + " " + (w + 0.5) + " 0 10 90");
        });
        step(40, () -> {
            log("before glide pos " + ClientState4.pos);
            mc().player.getAbilities().flying = false;
            if (mc().player.tryToStartFallFlying()) {
                mc().player.connection.send(new net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket(mc().player,
                        net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
            }
        });
        step(40, () -> log("gliding=" + mc().player.isFallFlying() + " pos " + ClientState4.pos + " vel " + Movement4.velocity(mc().player)));
        step(5, () -> {
            log("MARK glide");
            cmd("item replace entity @s armor.chest with air");
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " 0 20 0");
        });
        // --- night: hostile mobs spawn in 4D
        step(20, () -> cmd("time set midnight"));
        step(400, () -> server(l -> {
            int hostile = 0, passive = 0;
            for (var e : l.getAllEntities()) {
                var cat = e.getType().getCategory();
                if (cat == net.minecraft.world.entity.MobCategory.MONSTER) hostile++;
                else if (cat == net.minecraft.world.entity.MobCategory.CREATURE) passive++;
            }
            log("after 20 s of night: hostile " + hostile + ", passive " + passive);
        }));
        step(5, () -> cmd("time set day"));
        // --- Jade: look at the chest
        step(20, () -> {
            cmd("tp @s " + (x - 2 + 0.5) + " " + py + " " + (z - 1 + 0.5) + " " + (w + 0.5) + " 0 50 0");
        });
        step(40, () -> log("MARK jade-chest target=" + mc().hitResult))
        ;
        // --- nether and back
        step(10, () -> cmd("tp @s " + (x + 3.5) + " " + (py + 1) + " " + (z + 4.5) + " " + (w + 0.5) + " 0 0 0"));
        step(160, () -> log("dimension after entering portal: " + mc().level.dimension().identifier()));
        step(20, () -> log("MARK nether"));
        step(10, () -> {
            var p = mc().player;
            cmd("tp @s ~3 ~ ~3");
        });
        step(40, () -> {
            // walk back into the arrival portal
            var bp = mc().player.blockPosition();
            for (var q : net.minecraft.core.BlockPos.betweenClosed(bp.offset(-6, -4, -6), bp.offset(6, 4, 6))) {
                if (mc().level.getBlockState(q).is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL)) {
                    cmd("tp @s " + (q.getX() + 0.5) + " " + q.getY() + " " + (q.getZ() + 0.5));
                    break;
                }
            }
        });
        step(200, () -> {
            log("dimension after returning: " + mc().level.dimension().identifier() + " pos4 " + ClientState4.pos);
            cmd("tetra where");
        });
        step(60, () -> log("MARK back-from-nether"));
        // --- the End: fill a generated stronghold's frames with eyes, go through, die there, respawn at the 4D spawnpoint
        step(10, () -> {
            cmd("tp @s " + (x + 0.5) + " " + py + " " + (z + 0.5) + " " + (w + 0.5) + " 0 20 0");
            cmd("spawnpoint @s " + x + " " + py + " " + z);
        });
        int[] room = new int[4];
        step(20, () -> {
            var sv = mc().getSingleplayerServer();
            var w4 = dev.tetraform.world.ServerWorld4.get(sv.overworld());
            Vec4 s = dev.tetraform.world.Rooms4.nearestStronghold(w4.generator().seed(), ClientState4.pos);
            room[0] = (int) Math.floor(s.x() - 5.5); room[1] = (int) Math.floor(s.y()) - 2;
            room[2] = (int) Math.floor(s.z() - 11.5); room[3] = (int) Math.floor(s.w());
            log("stronghold room at " + room[0] + " " + room[1] + " " + room[2] + " " + room[3]);
            cmd("tp @s " + (room[0] + 2.5) + " " + (room[1] + 2) + " " + (room[2] + 8.5) + " " + (room[3] + 0.5) + " 0 30 0");
        });
        step(100, () -> {
            cmd("item replace entity @s weapon.mainhand with ender_eye 64");
            // hover over the middle of the ring so every frame is within reach
            mc().player.getAbilities().flying = true;
            cmd("tp @s " + (room[0] + 5.5) + " " + (room[1] + 3.5) + " " + (room[2] + 11.5) + " " + (room[3] + 0.5) + " 0 60 0");
            cmd("tetra probe " + (room[0] + 4) + " " + (room[1] + 2) + " " + (room[2] + 9) + " " + room[3]);
        });
        // one right click per few ticks, like a player placing eyes one after another
        int[][] ringPos = {{4, 9}, {5, 9}, {6, 9}, {4, 13}, {5, 13}, {6, 13}, {3, 10}, {3, 11}, {3, 12}, {7, 10}, {7, 11}, {7, 12}};
        for (int[] q : ringPos) step(4, () -> useOnTop(room[0] + q[0], room[1] + 2, room[2] + q[1], room[3]));
        step(20, () -> cmd("tetra probe " + (room[0] + 5) + " " + (room[1] + 2) + " " + (room[2] + 11) + " " + room[3]));
        step(5, () -> server(l -> {
            var w4 = dev.tetraform.world.ServerWorld4.get(l);
            StringBuilder sb = new StringBuilder();
            int fy = room[1] + 2, x0 = room[0], z0 = room[2], cw = room[3];
            int[][] ring = {{4, 9}, {5, 9}, {6, 9}, {4, 13}, {5, 13}, {6, 13}, {3, 10}, {3, 11}, {3, 12}, {7, 10}, {7, 11}, {7, 12}};
            for (int[] q : ring) {
                var s = w4.getBlock(new dev.tetraform.math.BlockPos4(x0 + q[0], fy, z0 + q[1], cw));
                sb.append(s.hasProperty(net.minecraft.world.level.block.EndPortalFrameBlock.HAS_EYE)
                        ? (s.getValue(net.minecraft.world.level.block.EndPortalFrameBlock.HAS_EYE) ? "E" : "o") + s.getValue(net.minecraft.world.level.block.EndPortalFrameBlock.FACING).getName().charAt(0) : "?").append(' ');
            }
            var match = dev.tetraform.world.Access4.inSlice(w4, cw + 0.5, () -> net.minecraft.world.level.block.EndPortalFrameBlock.getOrCreatePortalShape()
                    .find(l, new net.minecraft.core.BlockPos(x0 + 4, fy, z0 + 9)));
            log("frames: " + sb + " pattern match: " + (match != null));
        }));
        step(10, () -> log("MARK end-portal"));
        step(10, () -> cmd("tp @s " + (room[0] + 5.5) + " " + (room[1] + 2.2) + " " + (room[2] + 11.5) + " " + (room[3] + 0.5)));
        step(100, () -> log("dimension after end portal: " + mc().level.dimension().identifier()));
        step(20, () -> log("MARK the-end"));
        step(10, () -> cmd("kill @s"));
        step(40, () -> mc().player.respawn());
        step(120, () -> log("after respawn: " + mc().level.dimension().identifier() + " pos4 " + ClientState4.pos + " expected near " + x + " " + py + " " + z + " " + w));
        step(20, () -> log("MARK done"));
        step(40, () -> mc().stop());
    }

    public static void tick(Minecraft mc) {
        if (!ENABLED) return;
        // NeoForge's dev-time "mods loaded with warnings" screen would block the scripted run: press Proceed
        if (mc.gui.screen() instanceof net.neoforged.neoforge.client.gui.LoadingErrorScreen s) {
            try {
                var errors = net.neoforged.neoforge.client.gui.LoadingErrorScreen.class.getDeclaredField("modLoadErrors");
                errors.setAccessible(true);
                if (((java.util.List<?>) errors.get(s)).isEmpty()) {
                    var next = net.neoforged.neoforge.client.gui.LoadingErrorScreen.class.getDeclaredField("nextScreenTask");
                    next.setAccessible(true);
                    ((Runnable) next.get(s)).run();
                }
            } catch (ReflectiveOperationException e) {
                dev.tetraform.Tetraform.LOGGER.warn("SELFTEST could not skip the loading warning screen", e);
            }
        }
        if (mc.player == null) return;
        DevPlayTest.tick();
        if (t < 0 && !ClientState4.hasPos && mc.level != null && dev.tetraform.Tetraform.is4D(mc.level)) return;
        t++;
        if (t < 100) return;
        if (STEPS.isEmpty()) build();
        if (index >= STEPS.size()) return;
        if (wait < STEPS.get(index).delay) {
            wait++;
            return;
        }
        wait = 0;
        try {
            STEPS.get(index++).action.run();
        } catch (Throwable e) {
            dev.tetraform.Tetraform.LOGGER.error("SELFTEST step {} failed", index - 1, e);
        }
    }

    private static String gen() {
        long n = dev.tetraform.world.ServerWorld4.GEN_COUNT.sum(), t = dev.tetraform.world.ServerWorld4.GEN_NANOS.sum();
        return n + " columns, " + (n == 0 ? 0 : t / n / 1000) + " us each";
    }
}
