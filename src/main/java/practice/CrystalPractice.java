package practice;

import com.mojang.authlib.GameProfile;
import java.util.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.*;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.*;

/** Everything here exists only on your computer. */
public class CrystalPractice implements ClientModInitializer {
    enum Level { EASY(0.12, 16, 2), NORMAL(0.2, 12, 4), HARD(0.28, 10, 6);
        final double speed; final int delay; final float hit;
        Level(double s, int d, float h) { speed = s; delay = d; hit = h; }
    }

    private Level level = Level.NORMAL;
    private RemotePlayer bot;
    private boolean openMenu, fightsBack = true, strafes = true;
    private ClientLevel world;
    private final List<EndCrystal> crystals = new ArrayList<>();
    private Vec3 push = Vec3.ZERO;
    private float botHp, myHp;
    private int botPops, myPops, attackTimer, immune, ticks, nextId = -1000;

    @Override public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((d, a) -> {
            d.register(ClientCommands.literal("pbot").executes(c -> { openMenu = true; return 1; }));
        });

        AttackEntityCallback.EVENT.register((p, w, hand, e, hit) -> {
            if (!w.isClientSide()) return InteractionResult.PASS;
            if (e == bot) {
                float charge = p.getAttackStrengthScale(0.5f);
                if (hurtBot(1 + 7 * charge * charge)) push = p.getLookAngle().multiply(0.5, 0, 0.5).add(0, 0.3, 0);
                p.resetAttackStrengthTicker();
            } else if (e instanceof EndCrystal c && crystals.contains(c)) {
                explode(c);
            } else return InteractionResult.PASS;
            return InteractionResult.FAIL; // never tell the server
        });

        UseBlockCallback.EVENT.register((p, w, hand, hit) -> {
            if (!w.isClientSide() || bot == null || !p.getItemInHand(hand).is(Items.END_CRYSTAL)) return InteractionResult.PASS;
            BlockPos base = hit.getBlockPos(), up = base.above();
            var state = w.getBlockState(base);
            if (!state.is(Blocks.OBSIDIAN) && !state.is(Blocks.BEDROCK)) return InteractionResult.PASS;
            AABB space = new AABB(up.getX(), up.getY(), up.getZ(), up.getX() + 1, up.getY() + 2, up.getZ() + 1);
            if (w.getBlockState(up).isAir() && !space.intersects(bot.getBoundingBox())
                    && crystals.stream().noneMatch(c -> c.getBoundingBox().intersects(space))) {
                EndCrystal c = new EndCrystal(world, up.getX() + 0.5, up.getY(), up.getZ() + 0.5);
                c.setShowBottom(false);
                c.setId(nextId--);
                world.addEntity(c);
                crystals.add(c);
                p.swing(hand, SwingAnimation.DEFAULT, false);
            }
            return InteractionResult.FAIL;
        });

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    /** The control menu opened by /pbot. */
    private class Menu extends Screen {
        Menu() { super(Component.literal("Crystal Practice")); }

        @Override protected void init() {
            int y = height / 2 - 60;
            button(y, bot == null ? "Start" : "Stop", () -> {
                if (bot == null) { spawn(); onClose(); } else stop();
            });
            button(y + 24, "Difficulty: " + level, () -> level = Level.values()[(level.ordinal() + 1) % 3]);
            button(y + 48, "Fights back: " + (fightsBack ? "ON" : "OFF"), () -> fightsBack = !fightsBack);
            button(y + 72, "Strafing: " + (strafes ? "ON" : "OFF"), () -> strafes = !strafes);
            button(y + 96, "Reset health and pops", () -> { botHp = myHp = 20; botPops = myPops = 0; });
            button(y + 120, "Close", this::onClose);
        }

        private void button(int y, String label, Runnable action) {
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                action.run();
                if (minecraft.gui.screen() == this) rebuildWidgets(); // refresh labels
            }).bounds(width / 2 - 100, y, 200, 20).build());
        }

        @Override public boolean isPauseScreen() { return false; }
    }

    private void spawn() {
        stop();
        Minecraft mc = Minecraft.getInstance();
        world = mc.level;
        Vec3 look = mc.player.getLookAngle().multiply(1, 0, 1).normalize().scale(3);
        Vec3 at = mc.player.position().add(look);
        bot = new RemotePlayer(world, new GameProfile(UUID.randomUUID(), "PracticeBot"));
        bot.setId(nextId--);
        bot.snapTo(at.x, at.y, at.z, 0, 0);
        bot.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.NETHERITE_HELMET));
        bot.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.NETHERITE_CHESTPLATE));
        bot.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.NETHERITE_LEGGINGS));
        bot.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.NETHERITE_BOOTS));
        bot.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.NETHERITE_SWORD));
        bot.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
        world.addEntity(bot);
        botHp = myHp = 20;
        botPops = myPops = immune = 0;
        push = Vec3.ZERO;
    }

    private void stop() {
        if (bot != null) world.removeEntity(bot.getId(), Entity.RemovalReason.DISCARDED);
        crystals.forEach(c -> world.removeEntity(c.getId(), Entity.RemovalReason.DISCARDED));
        crystals.clear();
        bot = null;
    }

    private void tick(Minecraft mc) {
        if (openMenu) { openMenu = false; mc.gui.setScreen(new Menu()); } // after chat has closed
        if (bot == null) return;
        if (mc.level != world || mc.player == null) { stop(); return; }
        if (mc.isPaused()) return;
        ticks++;
        if (immune > 0) immune--;

        Vec3 to = mc.player.position().subtract(bot.position());
        double dist = Math.hypot(to.x, to.z);
        Vec3 dir = new Vec3(to.x, 0, to.z).normalize();
        double strafe = !strafes ? 0 : (ticks / 30) % 2 == 0 ? 1 : -1;
        Vec3 walk = dir.scale(dist > 2.5 ? 1 : -0.3).add(-dir.z * strafe * 0.6, 0, dir.x * strafe * 0.6).scale(level.speed);
        move(walk.x + push.x, 0, walk.z + push.z);
        if (!move(0, push.y, 0)) push = new Vec3(push.x, 0, push.z);
        push = new Vec3(push.x * 0.6, Math.max(push.y - 0.08, -0.6), push.z * 0.6);

        float yaw = (float) Math.toDegrees(Math.atan2(-to.x, to.z));
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);

        if (fightsBack && ++attackTimer >= level.delay && to.length() <= 3) {
            attackTimer = 0;
            bot.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
            hurtMe(level.hit);
        }
        if (ticks % 40 == 0) { botHp = Math.min(20, botHp + 2); myHp = Math.min(20, myHp + 2); }
        mc.player.sendOverlayMessage(Component.literal(String.format(
            "You %.1f HP (%d pops)  |  Bot %.1f HP (%d pops)", myHp, myPops, botHp, botPops)));
    }

    /** Moves the bot unless a block is in the way; steps up one block when walking. */
    private boolean move(double x, double y, double z) {
        for (double step : new double[] {0, 1}) {
            if (step > 0 && y != 0) break;
            if (world.noCollision(bot, bot.getBoundingBox().move(x, y + step, z))) {
                bot.setPos(bot.getX() + x, bot.getY() + y + step, bot.getZ() + z);
                return true;
            }
        }
        return false;
    }

    private boolean hurtBot(float damage) {
        if (immune > 0) return false;
        immune = 10;
        botHp -= damage * 0.25f; // rough netherite armour reduction
        bot.animateHurt(0);
        if (botHp <= 0) { botPops++; botHp = 9; sound(bot.position(), SoundEvents.TOTEM_USE); }
        return true;
    }

    private void hurtMe(float damage) {
        myHp -= damage;
        if (myHp <= 0) { myPops++; myHp = 9; sound(Minecraft.getInstance().player.position(), SoundEvents.TOTEM_USE); }
    }

    private void explode(EndCrystal c) {
        Vec3 at = c.position();
        crystals.remove(c);
        world.removeEntity(c.getId(), Entity.RemovalReason.DISCARDED);
        world.addParticle(ParticleTypes.EXPLOSION_EMITTER, at.x, at.y, at.z, 0, 0, 0);
        sound(at, SoundEvents.GENERIC_EXPLODE.value());
        float toBot = blast(at, bot.position());
        if (toBot > 0) {
            hurtBot(toBot);
            push = bot.position().subtract(at).normalize().scale(0.8).add(0, 0.3, 0);
        }
        float toMe = blast(at, Minecraft.getInstance().player.position());
        if (toMe > 0 && bot != null) hurtMe(toMe * 0.25f);
    }

    /** Vanilla explosion curve for power 6, ignoring cover. */
    private float blast(Vec3 from, Vec3 to) {
        double impact = 1 - from.distanceTo(to) / 12;
        return impact <= 0 ? 0 : (float) ((impact * impact + impact) / 2 * 84 + 1);
    }

    private void sound(Vec3 p, SoundEvent s) {
        world.playLocalSound(p.x, p.y, p.z, s, SoundSource.PLAYERS, 1f, 1f, false);
    }
}
