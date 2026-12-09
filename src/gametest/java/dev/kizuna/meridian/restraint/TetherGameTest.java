package dev.kizuna.meridian.restraint;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 拴：跑出半径会被拉回来，闲逛也只在半径里；拴点被拆锁链掉下来；
 * 卸载再加载（等同重进世界读回实体）铐、磨损、拴和脚铐减速都还在。
 */
public final class TetherGameTest {
    private static final BlockPos POST = new BlockPos(1, 1, 1);
    private static final BlockPos FAR = new BlockPos(6, 1, 6);
    private static final BlockPos NEAR = new BlockPos(2, 1, 1);
    private static final int RADIUS = 2;
    /** 拉回后允许超出半径的余量：每 tick 按超出量加速度往回拉，停在边上会来回晃一点。 */
    private static final double SLACK = 0.75;
    private static final int PULL_TICKS = 80;
    private static final int REMOVE_CHECK_TICKS = 30;
    private static final double SAVED_WEAR = 0.4;
    private static final double EPSILON = 1.0e-6;

    @GameTest(maxTicks = 200)
    public void anchoredPrisonerStaysWithinRadius(GameTestHelper test) {
        test.setBlock(POST, RestraintItems.tetherPost());
        var prisoner = RestraintFixtures.prisoner(test, FAR, "mortal");
        prisoner.setNoAi(false /* noAi */);
        Restraints.cuff(prisoner, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
        BlockPos anchor = test.absolutePos(POST);
        Tethers.anchor(prisoner, anchor, RADIUS);
        test.assertTrue(prisoner.hasHome() && prisoner.getHomeRadius() == RADIUS, "拴上后闲逛范围没限制");
        Vec3 center = Vec3.atBottomCenterOf(anchor);
        test.runAfterDelay(PULL_TICKS, () -> {
            double distance = horizontal(prisoner.position(), center);
            test.assertTrue(distance <= RADIUS + SLACK, "拴住后还在半径外：" + distance);
            System.out.println("RESTRAINT_TEST_OK anchored_prisoner_stays_within_radius distance=" + distance);
            test.succeed();
        });
    }

    @GameTest(maxTicks = 60)
    public void removedAnchorDropsChain(GameTestHelper test) {
        test.setBlock(POST, Blocks.OAK_FENCE);
        var prisoner = RestraintFixtures.prisoner(test, NEAR, "mortal");
        Restraints.cuff(prisoner, CuffKind.LEGS, RestraintMod.config().tier(CuffTier.CHAIN));
        Tethers.anchor(prisoner, test.absolutePos(POST), RADIUS);
        test.setBlock(POST, Blocks.AIR);
        test.runAfterDelay(REMOVE_CHECK_TICKS, () -> {
            test.assertTrue(Restraints.state(prisoner).tether().isEmpty(), "拴点拆了还拴着");
            test.assertTrue(Restraints.state(prisoner).legs().isPresent(), "拴点拆了脚铐也没了");
            var box = new AABB(test.absolutePos(NEAR)).inflate(2);
            boolean dropped = test.getLevel().getEntitiesOfClass(ItemEntity.class, box).stream()
                    .anyMatch(item -> item.getItem().is(Items.IRON_CHAIN));
            test.assertTrue(dropped, "锁链没掉下来");
            System.out.println("RESTRAINT_TEST_OK removed_anchor_drops_chain");
            test.succeed();
        });
    }

    @GameTest
    public void reloadKeepsCuffsWearAndTether(GameTestHelper test) {
        test.setBlock(POST, Blocks.COBBLESTONE_WALL);
        var prisoner = RestraintFixtures.prisoner(test, NEAR, "wandering_qi");
        double speed = prisoner.getAttributeValue(Attributes.MOVEMENT_SPEED);
        Restraints.cuff(prisoner, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.REINFORCED));
        Restraints.cuff(prisoner, CuffKind.LEGS, RestraintMod.config().tier(CuffTier.CHAIN));
        var worn = Restraints.state(prisoner).withCuff(CuffKind.HANDS,
                java.util.Optional.of(new Restraint.Cuff(CuffTier.REINFORCED, SAVED_WEAR)));
        Restraints.put(prisoner, worn);
        BlockPos anchor = test.absolutePos(POST);
        Tethers.anchor(prisoner, anchor, RADIUS);
        Restraint saved = Restraints.state(prisoner);
        Mob reloaded = RestraintFixtures.reload(test.getLevel(), prisoner);
        Restraint restored = Restraints.state(reloaded);
        test.assertTrue(restored.equals(saved), "读回的状态不一样：" + restored + " 原来 " + saved);
        test.assertTrue(Restraints.loaded().contains(reloaded), "读回后不在名单里，不会挣扎");
        // 只核自家的减速修饰：别的附属（伤势、疲劳）读回时也会改移速，总值对不上不说明脚铐没挂。
        var speedAttribute = reloaded.getAttribute(Attributes.MOVEMENT_SPEED);
        var shackle = speedAttribute.getModifier(RestraintMod.id("shackled_speed"));
        double expectedAmount = RestraintMod.config().shackledSpeedMultiplier() - 1;
        test.assertTrue(shackle != null
                        && shackle.operation() == AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL
                        && Math.abs(shackle.amount() - expectedAmount) < EPSILON,
                "读回后脚铐减速没挂上：" + shackle + "，读回前移速 " + speed + "，读回后 "
                        + reloaded.getAttributeValue(Attributes.MOVEMENT_SPEED));
        test.assertTrue(reloaded.getAttributeValue(Attributes.JUMP_STRENGTH) == 0, "读回后又能跳了");
        System.out.println("RESTRAINT_TEST_OK reload_keeps_cuffs_wear_and_tether");
        test.succeed();
    }

    private static double horizontal(Vec3 from, Vec3 to) {
        double dx = from.x - to.x;
        double dz = from.z - to.z;
        return Math.sqrt(dx * dx + dz * dz);
    }
}
