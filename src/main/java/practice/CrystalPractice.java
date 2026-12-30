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
    private Vec3 vel = Vec3.ZERO;
    private double strafe = 1;
    private boolean inArena;
    private int enterWait, spawnWait;
    private String backWorld;
    private Vec3 backPos;
    private EndCrystal mine;
    private int fuse, cooldown;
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
                if (hurtBot(1 + 7 * charge * charge)) vel = vel.add(p.getLookAngle().multiply(0.5, 0, 0.5)).add(0, 0.35, 0);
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
            if (minecraft.getSingleplayerServer() != null)
                button(y + 120, inArena ? "Leave arena" : "Fight in arena", () -> {
                    if (inArena) leaveArena(); else enterArena();
                    onClose();
                });
            else button(y + 120, "Arena: singleplayer only", () -> { });
            button(y + 144, "Close", this::onClose);
        }

        private void button(int y, String label, Runnable action) {
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                action.run();
                if (minecraft.gui.screen() == this) rebuildWidgets(); // refresh labels
            }).bounds(width / 2 - 100, y, 200, 20).build());
        }

        @Override public boolean isPauseScreen() { return false; }
    }

    private void command(String text) {
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null) server.execute(() ->
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), text));
    }

    private void enterArena() {
        Minecraft mc = Minecraft.getInstance();
        stop();
        backWorld = mc.level.dimension().identifier().toString();
        backPos = mc.player.position();
        inArena = true;
        command("execute in minecraft:the_end run forceload add 9984 9984 10016 10016");
        enterWait = 40; // give the chunks time to load
    }

    private void buildArena() {
        String in = "execute in minecraft:the_end run ";
        command(in + "fill 9985 200 9985 10015 200 10015 obsidian");
        command(in + "fill 9985 201 9985 10015 210 10015 air");
        command(in + "fill 9984 201 9984 10016 205 9984 barrier");
        command(in + "fill 9984 201 10016 10016 205 10016 barrier");
        command(in + "fill 9984 201 9985 9984 205 10015 barrier");
        command(in + "fill 10016 201 9985 10016 205 10015 barrier");
        command(in + "tp " + Minecraft.getInstance().player.getScoreboardName() + " 10000.5 201 9996.5 0 0");
        spawnWait = 40;
    }

    private void leaveArena() {
        stop();
        inArena = false;
        enterWait = spawnWait = 0;
        command("execute in minecraft:the_end run forceload remove 9984 9984 10016 10016");
        command("execute in " + backWorld + " run tp " + Minecraft.getInstance().player.getScoreboardName()
            + " " + backPos.x + " " + backPos.y + " " + backPos.z);
    }

    private void spawn() {
        stop();
        Minecraft mc = Minecraft.getInstance();
        world = mc.level;
        Vec3 look = mc.player.getLookAngle().multiply(1, 0, 1).normalize().scale(3);
        Vec3 at = mc.player.position().add(look);
        bot = new RemotePlayer(world, new GameProfile(UUID.randomUUID(), "PracticeBot")) {
            @Override public void aiStep() {
                botWalk();
                super.aiStep();
            }
        };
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
        vel = Vec3.ZERO;
    }

    private void stop() {
        if (bot != null) world.removeEntity(bot.getId(), Entity.RemovalReason.DISCARDED);
        crystals.forEach(c -> world.removeEntity(c.getId(), Entity.RemovalReason.DISCARDED));
        crystals.clear();
        mine = null;
        bot = null;
    }

    private void tick(Minecraft mc) {
        if (openMenu) { openMenu = false; mc.gui.setScreen(new Menu()); } // after chat has closed
        if (mc.level == null) { inArena = false; enterWait = spawnWait = 0; }
        else if (!mc.isPaused()) {
            if (enterWait > 0 && --enterWait == 0) buildArena();
            if (spawnWait > 0 && mc.gui.screen() == null
                    && mc.level.dimension() == net.minecraft.world.level.Level.END && --spawnWait == 0) spawn();
        }
        if (bot == null) return;
        if (mc.level != world || mc.player == null) { stop(); return; }
        if (mc.isPaused()) return;
        ticks++;
        if (immune > 0) immune--;

        Vec3 to = mc.player.position().subtract(bot.position());
        if (fightsBack) crystalAttack(mc);
        if (fightsBack && ++attackTimer >= level.delay && to.length() <= 3) {
            attackTimer = 0;
            bot.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
            hurtMe(level.hit);
        }
        if (ticks % 40 == 0) { botHp = Math.min(20, botHp + 2); myHp = Math.min(20, myHp + 2); }
        mc.player.sendOverlayMessage(Component.literal(String.format(
            "You %.1f HP (%d pops)  |  Bot %.1f HP (%d pops)", myHp, myPops, botHp, botPops)));
    }

    private void botWalk() {
        if (bot == null || Minecraft.getInstance().player == null) return;
        Vec3 to = Minecraft.getInstance().player.position().subtract(bot.position());
        double dist = Math.hypot(to.x, to.z);
        Vec3 dir = new Vec3(to.x, 0, to.z).normalize();
        if (ticks % 25 == 0 && world.getRandom().nextBoolean()) strafe = -strafe;
        double forward = dist > 3 ? 1 : dist < 2 ? -0.6 : 0; // the gap stops it jittering
        double side = strafes ? strafe * 0.7 : 0;
        Vec3 want = dir.scale(forward).add(-dir.z * side, 0, dir.x * side).scale(level.speed);
        boolean grounded = !world.noCollision(bot, bot.getBoundingBox().move(0, -0.06, 0));
        vel = new Vec3(vel.x * 0.6 + want.x * 0.4, (vel.y - 0.08) * 0.98, vel.z * 0.6 + want.z * 0.4);
        boolean freeX = move(vel.x, 0, 0), freeZ = move(0, 0, vel.z); // separately, so it slides along walls
        if (grounded && (!freeX || !freeZ) && vel.y <= 0) vel = new Vec3(vel.x, 0.42, vel.z); // jump
        if (!move(0, vel.y, 0)) {
            if (vel.y < 0) while (move(0, -0.01, 0)) { } // settle on the floor
            vel = new Vec3(vel.x, 0, vel.z);
        }

        float yaw = (float) Math.toDegrees(Math.atan2(-to.x, to.z));
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);
        bot.setYBodyRot(yaw);
    }

    /** The bot puts a crystal beside you, then blows it up unless you hit it first. */
    private void crystalAttack(Minecraft mc) {
        if (mine != null && !crystals.contains(mine)) mine = null;
        if (mine != null) {
            if (--fuse <= 0) explode(mine);
            return;
        }
        if (--cooldown > 0 || mc.player.distanceTo(bot) > 6) return;
        BlockPos feet = mc.player.blockPosition();
        for (BlockPos at : new BlockPos[] {feet.north(), feet.south(), feet.east(), feet.west(),
                feet.north(2), feet.south(2), feet.east(2), feet.west(2)}) {
            AABB space = new AABB(at.getX(), at.getY(), at.getZ(), at.getX() + 1, at.getY() + 2, at.getZ() + 1);
            if (!world.getBlockState(at).isAir() || world.getBlockState(at.below()).isAir()
                    || space.intersects(mc.player.getBoundingBox()) || space.intersects(bot.getBoundingBox())) continue;
            mine = new EndCrystal(world, at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
            mine.setShowBottom(false);
            mine.setId(nextId--);
            world.addEntity(mine);
            crystals.add(mine);
            bot.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
            fuse = level.delay / 2;
            cooldown = level.delay * 2;
            return;
        }
    }

    /** Moves the bot unless a block is in the way. */
    private boolean move(double x, double y, double z) {
        if (!world.noCollision(bot, bot.getBoundingBox().move(x, y, z))) return false;
        bot.setPos(bot.getX() + x, bot.getY() + y, bot.getZ() + z);
        return true;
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
        boolean botOwned = c == mine;
        float toBot = botOwned ? 0 : blast(at, bot.position());
        if (toBot > 0) {
            hurtBot(toBot);
            vel = vel.add(bot.position().subtract(at).multiply(1, 0, 1).normalize().scale(0.7)).add(0, 0.4, 0);
        }
        float toMe = blast(at, Minecraft.getInstance().player.position());
        if (toMe > 0 && bot != null) hurtMe(toMe * 0.25f * (botOwned ? level.hit / 10 : 1));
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
