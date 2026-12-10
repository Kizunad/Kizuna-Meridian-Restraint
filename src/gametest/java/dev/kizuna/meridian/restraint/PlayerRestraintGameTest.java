package dev.kizuna.meridian.restraint;

import com.mojang.authlib.GameProfile;
import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.server.BodyHealthHost;
import dev.kizuna.meridian.technique.fabric.testing.RecordingConnection;
import dev.kizuna.meridian.technique.fabric.testing.TestPlayers;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/**
 * 玩家被铐（用户 12-10 定）：铐上后出不了手、用不了东西、挖不了方块、跳不起跑不动、移速降；能吃；挣扎键限速，
 * 按爆发比磨损、崩断；玩家铐玩家的条件和 PvP；死了铐掉地上；下线重登还戴着；调试命令。
 * 玩家都是走正式进服入口的假玩家，身上有 Human 的身体。
 */
public final class PlayerRestraintGameTest {
    private static final BlockPos SPOT = new BlockPos(1, 2, 1);
    private static final double SPEED_EPSILON = 1.0e-6;
    private static final double STRONG_SHARE = 0.8;
    private static final double SNAP_SHARE = 0.5;
    // Human 部位上限（HumanAnatomy）：全身合计 306，低于两成判死，头颈胸归零即死。
    // 只打四肢和骨盆、腹部，每处留 2 点，合计能打掉 218（剩约 29%），够到四成又碰不到死线。
    private static final String[] WOUND_PARTS = {
            "left_thigh", "right_thigh", "left_lower_leg", "right_lower_leg",
            "left_upper_arm", "right_upper_arm", "left_forearm", "right_forearm",
            "left_foot", "right_foot", "left_hand", "right_hand", "pelvis", "abdomen"};
    private static final double[] WOUND_PART_MAX = {25, 25, 18, 18, 15, 15, 12, 12, 10, 10, 8, 8, 30, 30};
    private static final double PART_RESERVE = 2.0;
    /** Healing 血条每 20 tick 对齐一次，多推一下保证跨过一次对齐。 */
    private static final int HEALTH_SYNC_TICKS = 21;
    private static final double WOUND_HP = 4.0;

    private static final class Session implements AutoCloseable {
        private final ServerPlayer player;
        private final RecordingConnection connection;

        private Session(GameTestHelper test, String prefix, UUID id) {
            var level = test.getLevel();
            var profile = new GameProfile(id, prefix + id.toString().substring(0, 8));
            player = new ServerPlayer(level.getServer(), level, profile,
                    net.minecraft.server.level.ClientInformation.createDefault());
            connection = new RecordingConnection(List.of());
            TestPlayers.logIn(player, connection);
            player.setGameMode(GameType.SURVIVAL);
            Vec3 spot = Vec3.atBottomCenterOf(test.absolutePos(SPOT));
            player.teleportTo(level, spot.x, spot.y, spot.z, java.util.Set.of(), 0, 0, false);
        }

        @Override
        public void close() {
            connection.disconnectFromClient();
        }
    }

    /** 手动推玩家 tick，直到 Healing 的每秒对齐跑过一次（和 Human 复活测试显式 doTick 同理）。 */
    private static void syncHealth(ServerPlayer player) {
        for (int tick = 0; tick < HEALTH_SYNC_TICKS; tick++) {
            player.doTick();
        }
    }

    /** 经健康宿主往指定部位记一笔可信伤害（和 Human 复活测试同一条路），拒绝就让测试直接失败。 */
    private static void wound(ServerPlayer player, String part, double hp) {
        BodySnapshot body = Bodies.inspect(player).orElseThrow(() -> new AssertionError("玩家没有身体"));
        String requestId = UUID.randomUUID().toString();
        var damage = DamageBody.newBuilder()
                .setSourceId("meridian_restraint_test:wound")
                .setDamageType("meridian_restraint_test:wound")
                .setKind(DamageKind.CUSTOM)
                .setHit(HealthTarget.newBuilder().setPartId(part).build())
                .setDamageHp(hp)
                .build();
        var envelope = RequestEnvelope.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(requestId)
                .setBodyCommand(BodyCommand.newBuilder()
                        .setBodyId(player.getStringUUID())
                        .setExpectedRevision(body.getRevision())
                        .setDamageBody(damage))
                .build();
        byte[] payload = HealthHostProtobuf.encodeRequest(HealthHostRequest.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(requestId)
                .setSubjectId(player.getStringUUID())
                .setEffect(envelope)
                .build());
        for (BodyHealthHost host : Bodies.hosts()) {
            HealthHostResponse response = HealthHostProtobuf.decodeResponse(host.exchange(payload));
            if (response.hasUnbound()) {
                continue;
            }
            if (response.hasFailure()) {
                throw new AssertionError(part + " 记伤被拒：" + response.getFailure());
            }
            return;
        }
        throw new AssertionError("没有宿主认领玩家身体");
    }

    private static void floor(GameTestHelper test) {
        for (int x = 0; x < 4; x++) {
            for (int z = 0; z < 4; z++) {
                test.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
            }
        }
    }

    @GameTest
    public void cuffedPlayerIsHeldBack(GameTestHelper test) {
        floor(test);
        try (var session = new Session(test, "cuff_", UUID.randomUUID())) {
            ServerPlayer player = session.player;
            double speedBefore = player.getAttributeValue(Attributes.MOVEMENT_SPEED);
            Restraints.cuff(player, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
            Restraints.cuff(player, CuffKind.LEGS, RestraintMod.config().tier(CuffTier.CHAIN));
            var level = test.getLevel();
            var cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
            test.assertTrue(AttackEntityCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND,
                    cow, null) == InteractionResult.FAIL, "戴手铐还能打");
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BOW));
            test.assertTrue(UseItemCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND)
                    == InteractionResult.FAIL, "戴手铐还能用弓");
            player.startUsingItem(InteractionHand.MAIN_HAND);
            test.assertFalse(player.isUsingItem(), "戴手铐还拉得开弓");
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BREAD));
            test.assertTrue(UseItemCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND)
                    == InteractionResult.PASS, "戴手铐吃不了东西");
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STONE));
            BlockPos floorBlock = test.absolutePos(new BlockPos(2, 1, 2));
            var hit = new BlockHitResult(Vec3.atCenterOf(floorBlock), Direction.UP, floorBlock, false);
            test.assertTrue(UseBlockCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND, hit)
                    == InteractionResult.FAIL, "戴手铐还能放方块");
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            test.assertTrue(UseBlockCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND, hit)
                    == InteractionResult.PASS, "戴手铐空手开不了门");
            test.assertFalse(PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(level, player, floorBlock,
                    level.getBlockState(floorBlock), null), "戴手铐还能挖方块");
            double speed = player.getAttributeValue(Attributes.MOVEMENT_SPEED);
            double expected = speedBefore * RestraintMod.config().shackledSpeedMultiplier();
            test.assertTrue(Math.abs(speed - expected) < SPEED_EPSILON, "脚铐移速不对：" + speed + " 应 " + expected);
            player.setSprinting(true);
            test.assertFalse(player.isSprinting(), "戴脚铐还能疾跑");
            player.setDeltaMovement(Vec3.ZERO);
            player.jumpFromGround();
            test.assertTrue(player.getDeltaMovement().y <= 0, "戴脚铐还跳得起来");
            test.assertTrue(player.entityTags().contains(Restraints.RESTRAINED_TAG), "没打上被捆的标签");
            player.setGameMode(GameType.CREATIVE);
            test.assertTrue(AttackEntityCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND,
                    cow, null) == InteractionResult.PASS, "创造模式还受铐的限制");
        }
        System.out.println("RESTRAINT_TEST_OK cuffed_player_is_held_back");
        test.succeed();
    }

    @GameTest
    public void playerStruggleIsRateLimitedAndBreaks(GameTestHelper test) {
        floor(test);
        try (var session = new Session(test, "strg_", UUID.randomUUID())) {
            ServerPlayer player = session.player;
            Restraints.cuff(player, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
            var first = PlayerRestraints.struggle(player);
            test.assertTrue(first != Struggles.Outcome.SKIPPED && first != Struggles.Outcome.NO_BODY,
                    "第一下没挣：" + first);
            test.assertValueEqual(PlayerRestraints.struggle(player), Struggles.Outcome.SKIPPED, "一秒内连按算了两下");
            var worn = Struggles.struggle(player, RestraintFixtures.tiersAt(player, STRONG_SHARE));
            test.assertTrue(worn == Struggles.Outcome.WORN || worn == Struggles.Outcome.EXHAUSTED,
                    "比值 1.25 没磨损：" + worn);
            var snapped = Struggles.struggle(player, RestraintFixtures.tiersAt(player, SNAP_SHARE));
            test.assertTrue(snapped == Struggles.Outcome.BROKE || snapped == Struggles.Outcome.EXHAUSTED,
                    "比值 2 没崩断：" + snapped);
            if (snapped == Struggles.Outcome.BROKE) {
                test.assertTrue(Restraints.state(player).empty(), "崩断后还戴着");
                test.assertFalse(player.entityTags().contains(Restraints.RESTRAINED_TAG), "崩断后标签没去");
            }
        }
        System.out.println("RESTRAINT_TEST_OK player_struggle_is_rate_limited_and_breaks");
        test.succeed();
    }

    @GameTest
    public void playerCuffsPlayerUnderSameRules(GameTestHelper test) {
        floor(test);
        try (var victim = new Session(test, "vict_", UUID.randomUUID())) {
            var applier = TestPlayersSpot.detached(test, "aplr");
            var cuffs = new ItemStack(RestraintItems.cuff(CuffKind.HANDS, CuffTier.CHAIN));
            applier.setItemInHand(InteractionHand.MAIN_HAND, cuffs);
            var rules = test.getLevel().getGameRules();
            boolean pvp = rules.get(GameRules.PVP);
            rules.set(GameRules.PVP, true, test.getLevel().getServer());
            try {
                test.assertValueEqual(CuffingRules.judge(applier, victim.player, CuffKind.HANDS),
                        CuffingRules.Verdict.RESISTING, "满血清醒的玩家被铐上了");
                // 玩家的血条跟着 Human 身体走，直接 setHealth 会被下一次读身体改回去；原版泛伤害又摊到四肢，打满也到不了四成。
                // 照 Human 自己的测试经健康宿主记伤；只记胸口会先打穿胸口判死，所以挨个记四肢、骨盆、腹部，每处留底。
                // 血条由 Healing 在玩家 tick 末尾每秒对齐一次；内存连接不轮询，玩家不会自己 tick，所以每记完一个部位就手动 tick 满一秒。
                for (int i = 0; i < WOUND_PARTS.length && !CuffingRules.weakened(victim.player); i++) {
                    double left = WOUND_PART_MAX[i] - PART_RESERVE;
                    while (left > 0) {
                        double hp = Math.min(WOUND_HP, left);
                        wound(victim.player, WOUND_PARTS[i], hp);
                        left -= hp;
                    }
                    syncHealth(victim.player);
                }
                test.assertTrue(victim.player.isAlive() && CuffingRules.weakened(victim.player),
                        "打不到四成血：" + victim.player.getHealth() + "/" + victim.player.getMaxHealth());
                test.assertValueEqual(CuffingRules.judge(applier, victim.player, CuffKind.HANDS),
                        CuffingRules.Verdict.ALLOWED, "打到四成血还铐不上");
                rules.set(GameRules.PVP, false, test.getLevel().getServer());
                test.assertValueEqual(CuffingRules.judge(applier, victim.player, CuffKind.HANDS),
                        CuffingRules.Verdict.IMMUNE, "PvP 关了还能铐");
                rules.set(GameRules.PVP, true, test.getLevel().getServer());
                victim.player.setGameMode(GameType.CREATIVE);
                test.assertValueEqual(CuffingRules.judge(applier, victim.player, CuffKind.HANDS),
                        CuffingRules.Verdict.IMMUNE, "创造模式的玩家能被铐");
                victim.player.setGameMode(GameType.SURVIVAL);
                InteractionResult result = cuffs.interactLivingEntity(applier, victim.player, InteractionHand.MAIN_HAND);
                test.assertTrue(result.consumesAction(), "对玩家用手铐没铐上：" + result);
                test.assertTrue(Restraints.state(victim.player).hands().isPresent(), "玩家身上没挂手铐");
            } finally {
                rules.set(GameRules.PVP, pvp, test.getLevel().getServer());
            }
        }
        System.out.println("RESTRAINT_TEST_OK player_cuffs_player_under_same_rules");
        test.succeed();
    }

    @GameTest
    public void deathDropsCuffsAndRelogKeepsThem(GameTestHelper test) {
        floor(test);
        UUID id = UUID.randomUUID();
        try (var session = new Session(test, "relg_", id)) {
            Restraints.cuff(session.player, CuffKind.LEGS, RestraintMod.config().tier(CuffTier.REINFORCED));
        }
        try (var back = new Session(test, "relg_", id)) {
            test.assertTrue(Restraints.state(back.player).legs().isPresent(), "下线重登脚铐没了");
            test.assertTrue(Restraints.players().contains(back.player), "重登后不在名单里");
            Vec3 at = back.player.position();
            back.player.kill(test.getLevel());
            test.assertTrue(Restraints.state(back.player).empty(), "死了还戴着铐");
            var dropped = test.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(at, at).inflate(2),
                    item -> item.getItem().is(RestraintItems.cuff(CuffKind.LEGS, CuffTier.REINFORCED)));
            test.assertFalse(dropped.isEmpty(), "死了脚铐没掉在原地");
        }
        System.out.println("RESTRAINT_TEST_OK death_drops_cuffs_and_relog_keeps_them");
        test.succeed();
    }

    @GameTest
    public void debugCommandCuffsAndReleases(GameTestHelper test) {
        floor(test);
        try (var session = new Session(test, "cmd_", UUID.randomUUID())) {
            var server = test.getLevel().getServer();
            String name = session.player.getScoreboardName();
            var source = server.createCommandSourceStack();
            server.getCommands().performPrefixedCommand(source, "restraint cuff " + name + " hands reinforced");
            test.assertTrue(Restraints.state(session.player).hands().map(Restraint.Cuff::tier)
                    .filter(CuffTier.REINFORCED::equals).isPresent(), "命令没铐上");
            server.getCommands().performPrefixedCommand(source, "restraint release " + name);
            test.assertTrue(Restraints.state(session.player).empty(), "命令没解开");
        }
        System.out.println("RESTRAINT_TEST_OK debug_command_cuffs_and_releases");
        test.succeed();
    }

    /** 不进玩家列表的施铐人，站在受铐人背后一格外。 */
    private static final class TestPlayersSpot {
        static ServerPlayer detached(GameTestHelper test, String name) {
            ServerPlayer player = TestPlayers.detached(test.getLevel(), name + UUID.randomUUID().toString().substring(0, 6));
            Vec3 spot = Vec3.atBottomCenterOf(test.absolutePos(SPOT.south()));
            player.snapTo(spot.x, spot.y, spot.z, 0, 0);
            player.setGameMode(GameType.SURVIVAL);
            return player;
        }
    }
}
