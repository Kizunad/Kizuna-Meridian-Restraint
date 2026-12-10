package dev.kizuna.meridian.restraint.clienttest;

import dev.kizuna.meridian.restraint.CuffKind;
import dev.kizuna.meridian.restraint.CuffTier;
import dev.kizuna.meridian.restraint.RestraintConfig;
import dev.kizuna.meridian.restraint.RestraintMod;
import dev.kizuna.meridian.restraint.Restraints;
import dev.kizuna.meridian.restraint.Struggles;
import dev.kizuna.meridian.restraint.client.RestraintClient;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.CameraType;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

import java.util.Locale;
import java.util.Map;

/**
 * 玩家被铐实拍，连拍出图做 mp4：第三人称正面，先站着；用调试命令铐上手铐、脚铐（动作栏出挣扎提示）；
 * 把锁链档上限压到这名玩家实测爆发的 0.8，一下一下按挣扎键，挣到锁链崩开，再多拍一阵放开以后的样子。
 * 挣扎走正式入口：客户端按键发包，服务端按节拍限速、按爆发比磨铐。
 */
public final class PlayerRestraintScenes implements FabricClientGameTest {
    private static final int FLOOR_Y = 99;
    private static final int STAND_Y = 100;
    private static final int FRAME_TICKS = 3;
    private static final int HOLD_FRAMES = 8;
    /** 铐上以后多拍一阵，动作栏提示每 60 tick 出一次，至少拍到一回。 */
    private static final int CUFFED_HOLD_FRAMES = 24;
    private static final int FREED_HOLD_FRAMES = 12;
    /** 比值 1.25 八下左右崩开；累得出不了力的那几下不磨，多留余量。 */
    private static final int STRUGGLE_ATTEMPTS = 40;
    private static final int SYNC_TICKS = 6;
    private static final double BREAKABLE_SHARE = 0.8;
    private int frame;

    @Override
    public void runTest(ClientGameTestContext ctx) {
        RestraintConfig bundled = RestraintMod.config();
        try (var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runOnServer(host -> {
                var player = player(host);
                host.getPlayerList().op(player.nameAndId());
                // 创造、旁观模式铐不生效，实拍用生存。
                player.setGameMode(GameType.SURVIVAL);
            });
            server.runCommand("fill -10 " + FLOOR_Y + " -8 10 " + FLOOR_Y + " 10 minecraft:spruce_planks");
            server.runCommand("fill -10 " + STAND_Y + " -8 10 " + (STAND_Y + 6) + " 10 minecraft:air");
            server.runCommand("weather clear");
            server.runCommand("time set noon");
            server.runCommand("gamerule advance_time false");
            server.runOnServer(host -> player(host).teleportTo(0.5, STAND_Y, 0.5));
            world.getConnection().waitForChunksRender();
            ctx.getInput().lookAt(0, 10);
            ctx.runOnClient(client -> {
                client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
                // 平时收起界面，免得快捷栏挡住脚铐；只有拍动作栏提示那一段打开。
                hud(client, true);
                client.gui.setScreen(null);
                client.gui.toastManager().clear();
                client.gui.hud.getChat().clearMessages(false /* clearSentHistory */);
            });
            hold(ctx, "player-stand", HOLD_FRAMES);
            cuff(ctx, server);
            breakFree(ctx, server);
        } finally {
            RestraintMod.useConfig(bundled);
            ctx.runOnClient(client -> hud(client, false));
        }
    }

    private void cuff(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("restraint cuff @p hands chain");
        server.runCommand("restraint cuff @p legs chain");
        ctx.waitTicks(SYNC_TICKS);
        boolean cuffed = server.computeOnServer(host -> Restraints.state(player(host)).cuffed());
        if (!cuffed) {
            throw new AssertionError("调试命令没把玩家铐上");
        }
        ctx.runOnClient(client -> {
            client.gui.hud.getChat().clearMessages(false /* clearSentHistory */);
            hud(client, false);
        });
        hold(ctx, "player-cuffed", CUFFED_HOLD_FRAMES);
        ctx.runOnClient(client -> hud(client, true));
    }

    private static void hud(net.minecraft.client.Minecraft client, boolean hidden) {
        // 26.2 没有 options.hideGui，界面开关在 Hud 上（F1 同一处）。
        if (client.gui.hud.isHidden() != hidden) {
            client.gui.hud.toggle();
        }
    }

    private void breakFree(ClientGameTestContext ctx, TestServerContext server) {
        // 锁链档上限压到这名玩家实测爆发的 0.8（比值 1.25，和生物实拍同一比值），按键挣到崩开。
        server.runOnServer(host -> {
            var player = player(host);
            double arms = Struggles.peakWatts(player, CuffKind.HANDS).orElseThrow() * BREAKABLE_SHARE;
            double legs = Struggles.peakWatts(player, CuffKind.LEGS).orElseThrow() * BREAKABLE_SHARE;
            RestraintConfig bundled = RestraintMod.config();
            RestraintMod.useConfig(new RestraintConfig(bundled.cuffing(), bundled.struggle(),
                    bundled.shackledSpeedMultiplier(), bundled.tether(),
                    Map.of(CuffTier.CHAIN, new CuffTier(CuffTier.CHAIN, arms, legs),
                            CuffTier.REINFORCED, bundled.tier(CuffTier.REINFORCED))));
        });
        int interval = RestraintMod.config().struggle().intervalTicks();
        int framesPerTry = Math.max(1, interval / FRAME_TICKS + 1);
        for (int attempt = 0; attempt < STRUGGLE_ATTEMPTS; attempt++) {
            ctx.getInput().pressKey(RestraintClient.struggleKey());
            for (int index = 0; index < framesPerTry; index++) {
                ctx.waitTicks(FRAME_TICKS);
                shot(ctx, "player-struggle");
            }
            boolean free = server.computeOnServer(host -> !Restraints.state(player(host)).cuffed());
            if (free) {
                hold(ctx, "player-free", FREED_HOLD_FRAMES);
                return;
            }
        }
        throw new AssertionError("按了 " + STRUGGLE_ATTEMPTS + " 下挣扎键仍没挣开");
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
}
