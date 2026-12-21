package dev.tetraform.client;

import dev.tetraform.Hooks4;
import dev.tetraform.Tetraform;
import dev.tetraform.client.render.EntityRenderer4;
import dev.tetraform.client.render.SliceMesher;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = Tetraform.MODID, dist = Dist.CLIENT)
public final class TetraformClient {
    public TetraformClient(IEventBus modBus, ModContainer container) {
        // settings: config/tetraform-client.toml, and a Config button for every Tetraform setting on the Mods page
        container.registerConfig(net.neoforged.fml.config.ModConfig.Type.CLIENT, ClientConfig4.SPEC);
        container.registerExtensionPoint(net.neoforged.neoforge.client.gui.IConfigScreenFactory.class, net.neoforged.neoforge.client.gui.ConfigurationScreen::new);
        modBus.addListener(Keys4::register);
        modBus.addListener(ClientNet4::register);
        modBus.addListener(CompassProperties4::register);
        NeoForge.EVENT_BUS.addListener(SliceMesher::onAddSectionGeometry);
        NeoForge.EVENT_BUS.addListener(EntityRenderer4::onSubmit);
        NeoForge.EVENT_BUS.addListener(Hud4::onRenderGui);
        NeoForge.EVENT_BUS.addListener(TetraformClient::onClientTick);
        NeoForge.EVENT_BUS.addListener(TetraformClient::onMovementInput);
        NeoForge.EVENT_BUS.addListener(TetraformClient::onLogout);
        NeoForge.EVENT_BUS.addListener(Rotation4::onScroll);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.RenderFrameEvent.Pre e) -> SliceManager.onFrame());
        // Tetraform draws the outline of the 4D target itself; vanilla's would sit on the render-space cell.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent e) -> {
            if (ClientState4.active) e.setCanceled(true);
        });
        Hooks4.local = LOCAL;
        Space4.install();
    }

    private static void onClientTick(ClientTickEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        if (DevSelfTest.ENABLED) DevSelfTest.tick(mc);
        boolean now = Tetraform.is4D(mc.level);
        if (ClientState4.active && !now) {
            ClientState4.reset();
            ClientChunks4.reset();
            ClientNet4.clearPending();
        }
        ClientState4.active = now;
        if (!now) {
            hintIn3D(mc);
            return;
        }
        ClientNet4.drain();
        ClientChunks4.tick();
        LocalPlayer player = mc.player;
        if (player != null) {
            Movement4.preTick(player);
            MovingBlocks4.tick(player);
        }
    }

    private static final Hooks4.Local LOCAL = new Hooks4.Local() {
        @Override
        public boolean beforeTravel(net.minecraft.world.entity.player.Player p) {
            return !(p instanceof LocalPlayer lp) || Movement4.beforeTravel(lp);
        }

        @Override
        public void afterTravel(net.minecraft.world.entity.player.Player p) {
            if (p instanceof LocalPlayer lp) Movement4.afterTravel(lp);
        }

        @Override
        public void accelerated(net.minecraft.world.entity.Entity e, float rate) {
            Movement4.onAccelerate(e, rate);
        }

        @Override
        public boolean motion(net.minecraft.world.entity.Entity e, net.minecraft.world.phys.Vec3 v) {
            if (!ClientState4.active || !ClientState4.hasPos || e != Minecraft.getInstance().player) return false;
            Movement4.setMotion((LocalPlayer) e, v);
            return true;
        }
    };

    private static long lastHint;

    /** Pressing a 4D control in a 3D world explains why nothing happens instead of failing silently. */
    private static void hintIn3D(Minecraft mc) {
        boolean pressed = false;
        for (var k : new net.minecraft.client.KeyMapping[]{Keys4.ANA, Keys4.KATA, Keys4.ROTATE_ANA, Keys4.ROTATE_KATA, Keys4.SNAP_270, Keys4.SNAP_0, Keys4.SNAP_90, Keys4.SNAP_180}) {
            while (k.consumeClick()) pressed = true;
        }
        if (!pressed || mc.player == null || mc.level == null) return;
        long now = mc.level.getGameTime();
        if (now - lastHint < 60) return;
        lastHint = now;
        mc.gui.hud.setOverlayMessage(net.minecraft.network.chat.Component.translatable("tetraform.hint.not_4d"), false);
    }

    private static void onMovementInput(MovementInputUpdateEvent event) {
        if (!ClientState4.active || !(event.getEntity() instanceof LocalPlayer lp)) return;
        Movement4.onInput(lp, event.getInput());
    }

    private static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientChunks4.reset();
        ClientState4.active = false;
        ClientState4.reset();
        ClientNet4.clearPending();
    }
}
