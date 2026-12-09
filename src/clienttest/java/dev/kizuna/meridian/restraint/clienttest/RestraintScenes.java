package dev.kizuna.meridian.restraint.clienttest;

import dev.kizuna.meridian.restraint.CuffKind;
import dev.kizuna.meridian.restraint.CuffTier;
import dev.kizuna.meridian.restraint.CuffingRules;
import dev.kizuna.meridian.restraint.RestraintMod;
import dev.kizuna.meridian.restraint.RestraintItems;
import dev.kizuna.meridian.restraint.Restraints;
import dev.kizuna.meridian.restraint.Struggles;
import dev.kizuna.meridian.restraint.Tethers;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 实拍三段，连拍出图做 GIF：铐上（打伤以后拿手铐、脚铐对它用）、牵着走到拴桩拴上、挣开（把上限压到它爆发以下，
 * 一下下挣到锁链崩断）。动作都走正式入口：铐用物品交互，牵和拴用拴的入口，挣扎用和每 tick 一样的挣扎入口。
 */
public final class RestraintScenes implements FabricClientGameTest {
    private static final int FLOOR_Y = 99;
    private static final int STAND_Y = 100;
    private static final BlockPos POST = new BlockPos(3, STAND_Y, 0);
    private static final double PRISONER_X = -2;
    private static final double CAMERA_Z = 6;
    private static final float CAMERA_YAW = 180;
    private static final float CAMERA_PITCH = 18;
    private static final int FRAME_TICKS = 3;
    private static final int HOLD_FRAMES = 4;
    /** 挣开以后多拍一阵，看得出手已经放开、动作停了。 */
    private static final int FREED_HOLD_FRAMES = 12;
    private static final int WALK_STEPS = 10;
    private static final double WALK_STEP = 0.45;
    /** 比值 1.25 八下崩开；累得出不了力的那几下不磨，多留余量。 */
    private static final int STRUGGLE_ATTEMPTS = 24;
    private static final int SYNC_TICKS = 6;
    /** 写伤势时比打伤线再低这么多，免得生命折算的舍入正好压在线上。 */
    private static final double BELOW_LINE = 0.75;
    /** 生人附属存身体的存档键。 */
    private static final String HUMANOID_KEY = "meridian_humanoid";
    private static final String BODY_KEY = "body";
    /** 原版血条的存档键：血条只在挨打时跟身体结算，读回存档不会重算，所以一起写。 */
    private static final String HEALTH_KEY = "Health";
    private static final double BREAKABLE_SHARE = 0.8;
    private int frame;

    @Override
    public void runTest(ClientGameTestContext ctx) {
        try (var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runOnServer(host -> {
                var player = player(host);
                host.getPlayerList().op(player.nameAndId());
                player.setGameMode(GameType.CREATIVE);
            });
            server.runCommand("fill -10 " + FLOOR_Y + " -8 10 " + FLOOR_Y + " 10 minecraft:spruce_planks");
            server.runCommand("fill -10 " + STAND_Y + " -8 10 " + (STAND_Y + 6) + " 10 minecraft:air");
            server.runCommand("weather clear");
            server.runCommand("time set noon");
            server.runCommand("gamerule advance_time false");
            server.runOnServer(host -> host.overworld().setBlockAndUpdate(POST,
                    RestraintItems.tetherPost().defaultBlockState()));
            UUID id = server.computeOnServer(RestraintScenes::spawnPrisoner);
            server.runOnServer(host -> player(host).teleportTo(0, STAND_Y, CAMERA_Z));
            world.getConnection().waitForChunksRender();
            ctx.waitFor(client -> client.level.getEntity(id) != null);
            ctx.getInput().lookAt(CAMERA_YAW, CAMERA_PITCH);
            ctx.runOnClient(client -> {
                client.gui.setScreen(null);
                client.gui.toastManager().clear();
                client.gui.hud.getChat().clearMessages(false /* clearSentHistory */);
            });
            cuff(ctx, server, id);
            tether(ctx, server, id);
            breakFree(ctx, server, id);
        }
    }

    private static UUID spawnPrisoner(MinecraftServer host) {
        var level = host.overworld();
        Mob mob = EntityTypes.PILLAGER.create(level, EntitySpawnReason.COMMAND);
        mob.addTag("meridian_humanoid.tier.wandering_qi");
        mob.setPos(PRISONER_X, STAND_Y, 0);
        mob.setNoAi(true /* noAi */);
        level.addFreshEntity(mob);
        if (VanillaDamageFabric.inspectBody(mob).isEmpty()) {
            throw new AssertionError("实拍演员缺少类人身体");
        }
        return mob.getUUID();
    }

    private void cuff(ClientGameTestContext ctx, TestServerContext server, UUID id) {
        // 先拍它站着；伤势写到打伤线以下，拿手铐、脚铐真的对它用一次。
        hold(ctx, "cuff");
        server.runOnServer(host -> {
            var level = host.overworld();
            double line = mob(host, id).getMaxHealth() * RestraintMod.config().cuffing().weakenedHealthRatio();
            // 生命按全身各部位折算：连着打同一处会先打死要害，所以把各部位伤势写进存档、读回同一只。
            Mob mob = weakened(level, mob(host, id));
            var player = player(host);
            for (CuffKind kind : CuffKind.values()) {
                var cuffs = new ItemStack(RestraintItems.cuff(kind, CuffTier.CHAIN));
                player.setItemInHand(InteractionHand.MAIN_HAND, cuffs);
                var verdict = CuffingRules.judge(player, mob, kind);
                if (!cuffs.interactLivingEntity(player, mob, InteractionHand.MAIN_HAND).consumesAction()) {
                    throw new AssertionError("打伤以后仍铐不上：" + kind + "，判定 " + verdict + "，生命 "
                            + mob.getHealth() + " / 打伤线 " + line);
                }
            }
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        });
        ctx.waitTicks(SYNC_TICKS);
        hold(ctx, "cuff");
    }

    private void tether(ClientGameTestContext ctx, TestServerContext server, UUID id) {
        // 牵在手上，人往拴桩走，生物跟着挪；到了拴上，再拍几张站在桩边。
        server.runOnServer(host -> {
            Mob mob = mob(host, id);
            Tethers.lead(mob, player(host));
            mob.setNoAi(false /* noAi */);
        });
        for (int step = 1; step <= WALK_STEPS; step++) {
            double x = step * WALK_STEP;
            server.runOnServer(host -> {
                var player = player(host);
                player.teleportTo(x, STAND_Y, CAMERA_Z - 2);
                mob(host, id).getNavigation().moveTo(player, 1.0);
            });
            ctx.waitTicks(FRAME_TICKS);
            shot(ctx, "tether");
        }
        server.runOnServer(host -> {
            Tethers.anchor(mob(host, id), POST);
            player(host).teleportTo(0, STAND_Y, CAMERA_Z);
        });
        ctx.waitTicks(SYNC_TICKS);
        hold(ctx, "tether");
    }

    private void breakFree(ClientGameTestContext ctx, TestServerContext server, UUID id) {
        // 把两档上限压到它实测爆发的 0.8，比值 1.25：和 GameTest 同一比值，八下左右崩开。
        // 按配置的挣扎节拍一下一下来，中间照常拍帧，体力在两下之间恢复；连着挣会累得出不了力，一点不磨。
        int interval = RestraintMod.config().struggle().intervalTicks();
        int framesPerTry = Math.max(1, interval / FRAME_TICKS);
        var outcomes = new ArrayList<Struggles.Outcome>();
        for (int attempt = 0; attempt < STRUGGLE_ATTEMPTS; attempt++) {
            Struggles.Outcome outcome = server.computeOnServer(host -> {
                Mob mob = mob(host, id);
                if (!Restraints.state(mob).cuffed()) {
                    return Struggles.Outcome.SKIPPED;
                }
                double arms = Struggles.peakWatts(mob, CuffKind.HANDS).orElseThrow() * BREAKABLE_SHARE;
                double legs = Struggles.peakWatts(mob, CuffKind.LEGS).orElseThrow() * BREAKABLE_SHARE;
                var tier = new CuffTier(CuffTier.CHAIN, arms, legs);
                return Struggles.struggle(mob, Map.of(CuffTier.CHAIN, tier)::get);
            });
            outcomes.add(outcome);
            for (int index = 0; index < framesPerTry; index++) {
                ctx.waitTicks(FRAME_TICKS);
                shot(ctx, "break");
            }
            if (outcome == Struggles.Outcome.BROKE || outcome == Struggles.Outcome.SKIPPED) {
                break;
            }
        }
        boolean free = server.computeOnServer(host -> !Restraints.state(mob(host, id)).cuffed());
        if (!free) {
            throw new AssertionError("实拍里没挣开，每次结果：" + outcomes);
        }
        hold(ctx, "break", FREED_HOLD_FRAMES);
    }

    private void hold(ClientGameTestContext ctx, String scene) {
        hold(ctx, scene, HOLD_FRAMES);
    }

    private void hold(ClientGameTestContext ctx, String scene, int frames) {
        for (int index = 0; index < frames; index++) {
            ctx.waitTicks(FRAME_TICKS);
            shot(ctx, scene);
        }
    }

    private void shot(ClientGameTestContext ctx, String scene) {
        String name = String.format(Locale.ROOT, "restraint-%s-%03d", scene, frame++);
        ctx.takeScreenshot(TestScreenshotOptions.of(name).disableCounterPrefix());
    }

    private static ServerPlayer player(MinecraftServer host) {
        return host.getPlayerList().getPlayers().getFirst();
    }

    /** 全身各部位按「打伤线乘余量」写进存档，卸下原实体，读回一只同 UUID 的。 */
    private static Mob weakened(ServerLevel level, Mob previous) {
        double ratio = RestraintMod.config().cuffing().weakenedHealthRatio() * BELOW_LINE;
        var snapshot = VanillaDamageFabric.inspectBody(previous).orElseThrow().toBuilder();
        var parts = snapshot.getStructure().getPartsList();
        for (var part : snapshot.getPartStatesBuilderList()) {
            var definition = parts.stream().filter(entry -> entry.getId().equals(part.getId()))
                    .findFirst().orElseThrow();
            part.setHp(definition.getMaxHp() * ratio);
        }
        var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        previous.saveWithoutId(output);
        CompoundTag data = output.buildResult();
        data.getCompound(HUMANOID_KEY).orElseThrow().putByteArray(BODY_KEY, snapshot.build().toByteArray());
        data.putFloat(HEALTH_KEY, (float) (previous.getMaxHealth() * ratio));
        var type = previous.getType();
        previous.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
        Mob mob = (Mob) type.create(level, EntitySpawnReason.LOAD);
        mob.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data));
        if (!level.addFreshEntity(mob)) {
            throw new AssertionError("写了伤势的实体没有进世界");
        }
        return mob;
    }

    private static Mob mob(MinecraftServer host, UUID id) {
        return (Mob) host.overworld().getEntity(id);
    }
}
