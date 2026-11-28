package de.hugo.kit;

import com.mojang.logging.LogUtils;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.BlockUpdateEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.text.TextRenderer;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector2d;
import org.slf4j.Logger;

import java.awt.Color;
import java.util.HashMap;
import java.util.Map;

public class HugoKit extends MeteorAddon {
    public static final Logger LOG = LogUtils.getLogger();
    public static final Category CATEGORY = new Category("HugoKit", new ItemStack(Items.NETHERITE_SWORD));

    @Override
    public void onInitialize() {
        LOG.info("HugoKit geladen");
        Modules.get().add(new HitboxExpand());
        Modules.get().add(new AutoMace());
        Modules.get().add(new ElytraMace());
        Modules.get().add(new NameTags());
        Modules.get().add(new PlayerBypass());
        Modules.get().add(new FollowBot());
    }

    @Override public String getPackage() { return "de.hugo.kit"; }
    @Override public String getName()    { return "HugoKit"; }
    @Override public String getAuthors() { return "DEIN_NAME"; }
    @Override public String getRepo()    { return "https://github.com/DEIN_NAME/hugokit"; }
    @Override public Color  getColor()   { return new Color(120, 200, 255); }

    // ---------------------------------------------------------------- Hitbox

    public static class HitboxExpand extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        private final Setting<Double> horizontal = sg.add(new DoubleSetting.Builder()
            .name("horizontal").description("Seitliche Ausdehnung.").defaultValue(0.1).min(0).sliderMax(0.4).build());
        private final Setting<Double> vertical = sg.add(new DoubleSetting.Builder()
            .name("vertical").defaultValue(0.05).min(0).sliderMax(0.4).build());

        public HitboxExpand() {
            super(CATEGORY, "hitbox-expand", "Vergrößert Spieler-Trefferboxen.");
        }

        @EventHandler
        private void onTick(TickEvent.Pre event) {
            if (mc.world == null) return;
            for (PlayerEntity player : mc.world.getPlayers()) {
                if (player == mc.player) continue;
                Box base = player.getDimensions(EntityPose.STANDING).getBoxAt(player.getPos());
                player.setBoundingBox(base.expand(horizontal.get(), vertical.get(), horizontal.get()));
            }
        }
    }

    // -------------------------------------------------------------- AutoMace

    public static class AutoMace extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        private final Setting<Double> range = sg.add(new DoubleSetting.Builder()
            .name("range").defaultValue(3.2).min(1).sliderMax(6).build());
        private final Setting<Double> minFall = sg.add(new DoubleSetting.Builder()
            .name("min-fall").description("Mindest-Fallhöhe für den Smash.").defaultValue(1.5).min(0).sliderMax(10).build());
        private final Setting<Boolean> swapBack = sg.add(new BoolSetting.Builder()
            .name("swap-back").defaultValue(true).build());

        public AutoMace() {
            super(CATEGORY, "auto-mace", "Schlägt automatisch mit der Mace im Fall zu.");
        }

        @EventHandler
        private void onTick(TickEvent.Pre event) {
            if (mc.player == null || mc.world == null) return;
            if (mc.player.fallDistance < minFall.get()) return;
            if (mc.player.getAttackCooldownProgress(0) < 1f) return;

            PlayerEntity target = null;
            double best = range.get();
            for (PlayerEntity player : mc.world.getPlayers()) {
                if (player == mc.player || !player.isAlive()) continue;
                double dist = mc.player.distanceTo(player);
                if (dist <= best) { best = dist; target = player; }
            }
            if (target == null) return;

            FindItemResult mace = InvUtils.findInHotbar(Items.MACE);
            if (!mace.found()) return;

            InvUtils.swap(mace.slot(), swapBack.get());
            Rotations.rotate(Rotations.getYaw(target), Rotations.getPitch(target), 50);
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
        }
    }

    // ------------------------------------------------------------ ElytraMace

    public static class ElytraMace extends Module {
        private enum State { IDLE, ASCEND, DIVE, COOLDOWN }

        private final SettingGroup sg = settings.getDefaultGroup();
        private final Setting<Double> range = sg.add(new DoubleSetting.Builder()
            .name("target-range").defaultValue(40).min(5).sliderMax(60).build());
        private final Setting<Double> ascent = sg.add(new DoubleSetting.Builder()
            .name("ascent-height").defaultValue(8.5).min(2).sliderMax(30).build());
        private final Setting<Double> cooldown = sg.add(new DoubleSetting.Builder()
            .name("cooldown").description("Sekunden zwischen den Dives.").defaultValue(0.4).min(0).sliderMax(3).build());

        private State state = State.IDLE;
        private int timer;
        private PlayerEntity target;

        public ElytraMace() {
            super(CATEGORY, "elytra-mace", "Fliegt hoch, stürzt sich auf das Ziel und schlägt mit der Mace zu.");
        }

        @Override
        public void onActivate() { state = State.IDLE; timer = 0; target = null; }

        @Override
        public void onDeactivate() { mc.options.jumpKey.setPressed(false); }

        @EventHandler
        private void onTick(TickEvent.Pre event) {
            if (mc.player == null || mc.world == null) return;

            switch (state) {
                case IDLE -> {
                    if (!has(Items.ELYTRA) || !has(Items.MACE) || !has(Items.FIREWORK_ROCKET)) {
                        info("Elytra, Mace und Raketen nötig.");
                        toggle();
                        return;
                    }
                    target = findTarget();
                    if (target == null) return;
                    equip(Items.ELYTRA);
                    state = State.ASCEND;
                    timer = 0;
                }
                case ASCEND -> {
                    if (target == null || !target.isAlive()) { state = State.IDLE; return; }
                    Rotations.rotate(Rotations.getYaw(target), -30);
                    if (!mc.player.isGliding()) {
                        mc.options.jumpKey.setPressed(true);
                        if (mc.player.isOnGround()) mc.player.jump();
                    } else if (mc.player.getY() > target.getY() + ascent.get()) {
                        mc.options.jumpKey.setPressed(false);
                        state = State.DIVE;
                    } else if (timer % 10 == 0) {
                        useItem(Items.FIREWORK_ROCKET);
                    }
                    timer++;
                }
                case DIVE -> {
                    if (target == null || !target.isAlive()) { state = State.IDLE; return; }
                    Rotations.rotate(Rotations.getYaw(target), 55);
                    if (mc.player.distanceTo(target) <= 4.0 && mc.player.fallDistance > 0.8
                        && mc.player.getAttackCooldownProgress(0) >= 1f) {
                        equip(Items.NETHERITE_CHESTPLATE);
                        equip(Items.MACE);
                        Rotations.rotate(Rotations.getYaw(target), Rotations.getPitch(target), 60);
                        mc.interactionManager.attackEntity(mc.player, target);
                        mc.player.swingHand(Hand.MAIN_HAND);
                        state = State.COOLDOWN;
                        timer = 0;
                    }
                    timer++;
                }
                case COOLDOWN -> {
                    if (timer++ > cooldown.get() * 20) state = State.IDLE;
                }
            }
        }

        private PlayerEntity findTarget() {
            PlayerEntity best = null;
            double bestDist = range.get();
            for (PlayerEntity player : mc.world.getPlayers()) {
                if (player == mc.player || !player.isAlive()) continue;
                double dist = mc.player.distanceTo(player);
                if (dist <= bestDist) { bestDist = dist; best = player; }
            }
            return best;
        }

        private boolean has(Item item) { return InvUtils.find(item).found(); }

        private void equip(Item item) {
            FindItemResult res = InvUtils.findInHotbar(item);
            if (res.found()) InvUtils.swap(res.slot(), false);
        }

        private void useItem(Item item) {
            FindItemResult res = InvUtils.findInHotbar(item);
            if (!res.found()) return;
            InvUtils.swap(res.slot(), false);
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        }
    }

    // --------------------------------------------------------------- NameTags

    public static class NameTags extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        private final Setting<Double> range = sg.add(new DoubleSetting.Builder()
            .name("range").defaultValue(64).min(8).sliderMax(128).build());
        private final Setting<Double> scale = sg.add(new DoubleSetting.Builder()
            .name("scale").defaultValue(1.0).min(0.5).sliderMax(2).build());
        private final Setting<Boolean> health = sg.add(new BoolSetting.Builder()
            .name("health").defaultValue(true).build());

        public NameTags() {
            super(CATEGORY, "nametags", "Zeichnet eigene Nametags mit HP.");
        }

        @EventHandler
        private void onRender2D(Render2DEvent event) {
            if (mc.world == null || mc.player == null) return;

            TextRenderer text = TextRenderer.get();
            text.begin(scale.get().floatValue(), false, true);

            for (PlayerEntity player : mc.world.getPlayers()) {
                if (player == mc.player) continue;
                if (mc.player.distanceTo(player) > range.get()) continue;

                Vec3d pos = player.getLerpedPos(event.tickDelta).add(0, player.getHeight() + 0.6, 0);
                Vector2d screen = Utils.project(pos);
                if (screen == null) continue;

                String label = player.getName().getString();
                if (health.get()) label += " " + (int) Math.ceil(player.getHealth());

                text.render(label, screen.x, screen.y, new Color(255, 255, 255), true);
            }

            text.end();
        }
    }

    // ----------------------------------------------------------- PlayerBypass

    public static class PlayerBypass extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        private final Setting<Integer> minChanges = sg.add(new IntSetting.Builder()
            .name("min-changes").description("Blockänderungen bis ein Chunk markiert wird.")
            .defaultValue(3).min(1).sliderMax(10).build());
        private final Setting<Boolean> chat = sg.add(new BoolSetting.Builder()
            .name("chat-alert").defaultValue(true).build());

        private final Map<ChunkPos, Integer> flagged = new HashMap<>();
        private final Map<ChunkPos, BlockPos> marks = new HashMap<>();

        public PlayerBypass() {
            super(CATEGORY, "player-bypass",
                "Markiert Chunks, in denen nur Spieler Blöcke verändert haben können.");
        }

        @Override
        public void onActivate() { flagged.clear(); marks.clear(); }

        @EventHandler
        private void onBlockUpdate(BlockUpdateEvent event) {
            BlockState state = event.newState;
            if (state.isAir()) return;
            if (!isPlayerPlaced(state)) return;

            ChunkPos chunk = new ChunkPos(event.blockPos);
            int count = flagged.merge(chunk, 1, Integer::sum);
            marks.putIfAbsent(chunk, event.blockPos.toImmutable());

            if (count == minChanges.get() && chat.get()) {
                info("Spuren bei %d %d %d", event.blockPos.getX(),
                    event.blockPos.getY(), event.blockPos.getZ());
            }
        }

        @EventHandler
        private void onRender3D(Render3DEvent event) {
            for (BlockPos pos : marks.values()) {
                event.renderer.box(pos, new Color(120, 200, 255, 120),
                    new Color(120, 200, 255, 220), 0, 0);
            }
        }

        private boolean isPlayerPlaced(BlockState state) {
            return state.isOf(Blocks.CRAFTING_TABLE) || state.isOf(Blocks.FURNACE)
                || state.isOf(Blocks.CHEST) || state.isOf(Blocks.TORCH)
                || state.isOf(Blocks.OAK_PLANKS) || state.isOf(Blocks.COBBLESTONE)
                || state.isOf(Blocks.DIRT) || state.isOf(Blocks.OBSIDIAN)
                || state.isOf(Blocks.SPAWNER) || state.isOf(Blocks.SHULKER_BOX);
        }
    }

    // ------------------------------------------------------------- FollowBot

    public static class FollowBot extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        private final Setting<Double> range = sg.add(new DoubleSetting.Builder()
            .name("search-range").defaultValue(32).min(4).sliderMax(64).build());
        private final Setting<Double> stopDistance = sg.add(new DoubleSetting.Builder()
            .name("stop-distance").defaultValue(3).min(1).sliderMax(8).build());

        public FollowBot() {
            super(CATEGORY, "follow-bot", "Läuft automatisch hinter dem nächsten Spieler her.");
        }

        @Override
        public void onDeactivate() {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
        }

        @EventHandler
        private void onTick(TickEvent.Pre event) {
            if (mc.player == null || mc.world == null) return;

            PlayerEntity target = null;
            double best = range.get();
            for (PlayerEntity player : mc.world.getPlayers()) {
                if (player == mc.player || !player.isAlive()) continue;
                double dist = mc.player.distanceTo(player);
                if (dist <= best) { best = dist; target = player; }
            }

            if (target == null || best <= stopDistance.get()) {
                mc.options.forwardKey.setPressed(false);
                return;
            }

            Rotations.rotate(Rotations.getYaw(target), 0);
            mc.options.forwardKey.setPressed(true);
            mc.options.jumpKey.setPressed(mc.player.horizontalCollision && mc.player.isOnGround());
        }
    }
}
