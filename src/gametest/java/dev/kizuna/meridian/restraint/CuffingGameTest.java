package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ArmSelection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LeapProfile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LegStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LimbStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrike;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * 怎么铐、铐了有什么用：清醒的不让铐，打伤了、从背后摸过去能铐；手铐出不了手（近战、拉弓、手上的式），
 * 脚铐跑不快、跳不起、出不了腿上的式和轻功。
 */
public final class CuffingGameTest {
    private static final BlockPos PRISONER = new BlockPos(1, 1, 1);
    private static final BlockPos FRONT = new BlockPos(1, 1, 3);
    private static final BlockPos BEHIND = new BlockPos(1, 1, 0);
    private static final BlockPos ASIDE = new BlockPos(3, 1, 1);
    private static final double EPSILON = 1.0e-6;
    private static final int SETTLE_TICKS = 5;

    @GameTest
    public void alertFoeResistsUntilWeakened(GameTestHelper test) {
        Mob prisoner = RestraintFixtures.prisoner(test, PRISONER, "wandering_qi");
        var player = RestraintFixtures.applier(test, FRONT);
        var cuffs = new ItemStack(RestraintItems.cuff(CuffKind.HANDS, CuffTier.CHAIN));
        player.setItemInHand(InteractionHand.MAIN_HAND, cuffs);
        InteractionResult refused = cuffs.interactLivingEntity(player, prisoner, InteractionHand.MAIN_HAND);
        test.assertTrue(refused == InteractionResult.FAIL, "清醒的对手被铐上了：" + refused);
        test.assertTrue(Restraints.state(prisoner).hands().isEmpty(), "拒绝后仍挂了手铐");
        test.assertTrue(cuffs.getCount() == 1, "拒绝时扣了手铐");
        prisoner = RestraintFixtures.weaken(test, prisoner);
        InteractionResult allowed = cuffs.interactLivingEntity(player, prisoner, InteractionHand.MAIN_HAND);
        test.assertTrue(allowed.consumesAction(), "打伤以后仍铐不上：" + allowed);
        test.assertTrue(Restraints.state(prisoner).hands().orElseThrow().tier().equals(CuffTier.CHAIN), "档位不对");
        test.assertTrue(cuffs.isEmpty(), "铐上以后没扣物品");
        System.out.println("RESTRAINT_TEST_OK alert_foe_resists_until_weakened");
        test.succeed();
    }

    @GameTest
    public void crippledArmCuffsBeforeHealthLine(GameTestHelper test) {
        // 连打要害常在血条六成时就打死；打残一条胳膊、血条还高，也算打伤了。
        Mob prisoner = RestraintFixtures.prisoner(test, PRISONER, "wandering_qi");
        var player = RestraintFixtures.applier(test, FRONT);
        test.assertTrue(CuffingRules.judge(player, prisoner, CuffKind.HANDS) == CuffingRules.Verdict.RESISTING,
                "没受伤就能铐");
        prisoner = RestraintFixtures.crippleArm(test, prisoner);
        var cuffing = RestraintMod.config().cuffing();
        test.assertTrue(prisoner.isAlive()
                        && prisoner.getHealth() > prisoner.getMaxHealth() * cuffing.weakenedHealthRatio(),
                "打残一条胳膊血条就到线下了，验不出部位门槛：" + prisoner.getHealth());
        double worst = CuffingRules.worstPartRatio(
                VanillaDamageFabric.inspectBody(prisoner).orElseThrow());
        test.assertTrue(worst <= cuffing.weakenedPartRatio(), "最伤部位没到门槛：" + worst);
        test.assertTrue(CuffingRules.judge(player, prisoner, CuffKind.HANDS) == CuffingRules.Verdict.ALLOWED,
                "打残一条胳膊仍铐不上");
        System.out.println("RESTRAINT_TEST_OK crippled_arm_cuffs_before_health_line");
        test.succeed();
    }

    @GameTest
    public void ambushFromBehindCuffs(GameTestHelper test) {
        // 它面朝南（+z），站北边蹲着摸过去能铐；站着、或站在它正面都不行。
        var prisoner = RestraintFixtures.prisoner(test, PRISONER, "true_qi");
        prisoner.setYHeadRot(0);
        prisoner.setYBodyRot(0);
        var behind = RestraintFixtures.applier(test, BEHIND);
        test.assertTrue(CuffingRules.judge(behind, prisoner, CuffKind.LEGS) == CuffingRules.Verdict.RESISTING,
                "站着从背后也能铐");
        behind.setShiftKeyDown(true /* sneaking */);
        behind.setPose(Pose.CROUCHING);
        test.assertTrue(CuffingRules.judge(behind, prisoner, CuffKind.LEGS) == CuffingRules.Verdict.ALLOWED,
                "蹲着从背后铐不上");
        var front = RestraintFixtures.applier(test, FRONT);
        front.setShiftKeyDown(true /* sneaking */);
        front.setPose(Pose.CROUCHING);
        test.assertTrue(CuffingRules.judge(front, prisoner, CuffKind.LEGS) == CuffingRules.Verdict.RESISTING,
                "正面蹲着也能铐");
        prisoner.setTarget(behind);
        test.assertTrue(CuffingRules.judge(behind, prisoner, CuffKind.LEGS) == CuffingRules.Verdict.RESISTING,
                "它盯着你时从背后也能铐");
        System.out.println("RESTRAINT_TEST_OK ambush_from_behind_cuffs");
        test.succeed();
    }

    @GameTest
    public void secondCuffNeedsNoAmbushAndBodylessRefused(GameTestHelper test) {
        var prisoner = RestraintFixtures.prisoner(test, PRISONER, "mortal");
        var player = RestraintFixtures.applier(test, FRONT);
        Restraints.cuff(prisoner, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
        test.assertTrue(CuffingRules.judge(player, prisoner, CuffKind.LEGS) == CuffingRules.Verdict.ALLOWED,
                "戴着手铐的还上不了脚铐");
        test.assertTrue(CuffingRules.judge(player, prisoner, CuffKind.HANDS)
                == CuffingRules.Verdict.ALREADY_CUFFED, "重复铐手没拦");
        Cow cow = test.spawn(EntityTypes.COW, ASIDE);
        cow.setHealth(1);
        test.assertTrue(CuffingRules.judge(player, cow, CuffKind.HANDS) == CuffingRules.Verdict.NO_LIMBS,
                "没有身体的牛被铐上了");
        System.out.println("RESTRAINT_TEST_OK second_cuff_needs_no_ambush_and_bodyless_refused");
        test.succeed();
    }

    @GameTest
    public void handcuffsStopAttacksAndHandForms(GameTestHelper test) {
        var prisoner = RestraintFixtures.prisoner(test, PRISONER, "wandering_qi");
        var victim = test.spawn(EntityTypes.COW, ASIDE);
        float before = victim.getHealth();
        Restraints.cuff(prisoner, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
        boolean hit = prisoner.doHurtTarget(test.getLevel(), victim);
        test.assertTrue(!hit && victim.getHealth() == before, "戴手铐还打中了");
        prisoner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.CROSSBOW));
        prisoner.startUsingItem(InteractionHand.MAIN_HAND);
        test.assertTrue(!prisoner.isUsingItem(), "戴手铐还上得了弩");
        var weapon = form(TechniqueEffect.newBuilder().setWeaponStrike(WeaponStrike.getDefaultInstance()));
        var palm = form(TechniqueEffect.newBuilder().setLimbStrike(LimbStrike.newBuilder()
                .setArm(ArmSelection.FRONT_ARM)));
        var kick = form(TechniqueEffect.newBuilder().setLegStrike(LegStrike.getDefaultInstance()));
        test.assertTrue(RestraintCasts.usesHands(weapon) && RestraintCasts.usesHands(palm), "兵器、拳掌式没认成手上的式");
        test.assertTrue(!RestraintCasts.usesHands(kick), "腿击被当成手上的式");
        System.out.println("RESTRAINT_TEST_OK handcuffs_stop_attacks_and_hand_forms");
        test.succeed();
    }

    @GameTest
    public void shacklesSlowAndGroundPrisoner(GameTestHelper test) {
        var prisoner = RestraintFixtures.prisoner(test, PRISONER, "wandering_qi");
        double speed = prisoner.getAttributeValue(Attributes.MOVEMENT_SPEED);
        Restraints.cuff(prisoner, CuffKind.LEGS, RestraintMod.config().tier(CuffTier.CHAIN));
        double shackled = prisoner.getAttributeValue(Attributes.MOVEMENT_SPEED);
        double expected = speed * RestraintMod.config().shackledSpeedMultiplier();
        test.assertTrue(Math.abs(shackled - expected) < EPSILON, "脚铐移速不对：" + shackled + " 应为 " + expected);
        test.assertTrue(prisoner.getAttributeValue(Attributes.JUMP_STRENGTH) == 0, "脚铐没把跳跃归零");
        Vec3 velocity = prisoner.getDeltaMovement();
        prisoner.jumpFromGround();
        test.assertTrue(prisoner.getDeltaMovement().y == velocity.y, "戴脚铐还跳起来了");
        var kick = form(TechniqueEffect.newBuilder().setLegStrike(LegStrike.getDefaultInstance()));
        var leap = form(TechniqueEffect.newBuilder().setStatusBenefit(StatusBenefit.newBuilder()
                .setLeap(LeapProfile.getDefaultInstance())));
        test.assertTrue(RestraintCasts.usesLegs(kick) && RestraintCasts.usesLegs(leap), "腿击、轻功跃出没认成腿上的式");
        Restraints.put(prisoner, Restraints.state(prisoner).withCuff(CuffKind.LEGS, java.util.Optional.empty()));
        test.runAfterDelay(SETTLE_TICKS, () -> {
            test.assertTrue(Math.abs(prisoner.getAttributeValue(Attributes.MOVEMENT_SPEED) - speed) < EPSILON,
                    "取下脚铐移速没恢复");
            System.out.println("RESTRAINT_TEST_OK shackles_slow_and_ground_prisoner");
            test.succeed();
        });
    }

    private static TechniqueDefinition form(TechniqueEffect.Builder effect) {
        return TechniqueDefinition.newBuilder().addEffects(effect).build();
    }
}
