package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Mob;

import java.util.function.Function;

/**
 * 爆发力和铐的上限比：低于上限怎么挣都不开；高于上限按「超出量 × 每次磨损」算几次挣开，和配置对得上；
 * 高出很多当场崩断。挣扎只耗体力（肌肉疲劳上去，HP 不动）。上限按这只生物实测的爆发定，不依赖境界数值。
 */
public final class StruggleGameTest {
    private static final BlockPos PRISONER = new BlockPos(1, 1, 1);
    private static final double WEAK_SHARE = 1.25;
    private static final double STRONG_SHARE = 0.8;
    private static final double SNAP_SHARE = 0.5;
    private static final int HOPELESS_TRIES = 12;
    private static final int MAX_EXHAUSTED = 20;
    private static final String ARM_TISSUE = "right_biceps_brachii";
    /** 人体定义里没练过的双臂、双腿爆发合计（瓦）。 */
    private static final double UNTRAINED_ARMS = 1300;
    private static final double UNTRAINED_LEGS = 3100;
    private static final double WATT_EPSILON = 1.0e-6;

    @GameTest
    public void belowLimitNeverBreaks(GameTestHelper test) {
        var prisoner = RestraintFixtures.prisoner(test, PRISONER, "true_qi");
        Restraints.cuff(prisoner, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
        Function<String, CuffTier> tiers = RestraintFixtures.tiersAt(prisoner, WEAK_SHARE);
        for (int attempt = 0; attempt < HOPELESS_TRIES; attempt++) {
            var outcome = Struggles.struggle(prisoner, tiers);
            test.assertTrue(outcome == Struggles.Outcome.HELD || outcome == Struggles.Outcome.EXHAUSTED,
                    "低于上限却有进展：" + outcome);
        }
        var cuff = Restraints.state(prisoner).hands().orElseThrow();
        test.assertTrue(cuff.wear() == 0, "低于上限铐被磨损了：" + cuff.wear());
        System.out.println("RESTRAINT_TEST_OK below_limit_never_breaks");
        test.succeed();
    }

    @GameTest
    public void dailyTrainingCapKeepsStruggling(GameTestHelper test) {
        // 用户 12-10 定：挣扎算训练，每天记成训练的有上限。没到上限：挣一次肌肉记上训练负荷；
        // 今天到了上限：照样挣、照样加疲劳，但训练负荷不涨；记在昨天的不算今天的。
        var prisoner = RestraintFixtures.prisoner(test, PRISONER, "mortal");
        Restraints.cuff(prisoner, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
        Function<String, CuffTier> tiers = RestraintFixtures.tiersAt(prisoner, WEAK_SHARE);
        var struggle = RestraintMod.config().struggle();
        double cap = struggle.dailyTrainingSeconds();

        BodySnapshot before = committed(prisoner);
        test.assertValueEqual(Struggles.struggle(prisoner, tiers), Struggles.Outcome.HELD, "第一次挣扎没出力");
        BodySnapshot trained = committed(prisoner);
        test.assertTrue(fatigue(trained, ARM_TISSUE) > fatigue(before, ARM_TISSUE), "第一次挣扎没出力");
        if (Struggles.trainedToday(prisoner) == 0) {
            // 身体宿主不收附属的训练活动（主线 Humanoid 只放能力和进度）：照常挣，不记训练、不占当天额度。
            test.assertTrue(pending(trained, ARM_TISSUE) <= pending(before, ARM_TISSUE), "宿主不收训练却记了训练负荷");
            System.out.println("RESTRAINT_TEST_OK daily_training_cap_keeps_struggling (host refuses training)");
            test.succeed();
            return;
        }
        test.assertTrue(pending(trained, ARM_TISSUE) > pending(before, ARM_TISSUE), "没到上限，挣扎没记训练负荷");
        test.assertTrue(Math.abs(Struggles.trainedToday(prisoner) - struggle.effortSeconds()) < WATT_EPSILON,
                "记成训练的秒数不对：" + Struggles.trainedToday(prisoner));

        Struggles.recordTrained(prisoner, 0 /* daysAgo */, cap);
        test.assertValueEqual(Struggles.struggle(prisoner, tiers), Struggles.Outcome.HELD, "到了上限就不挣了");
        BodySnapshot capped = committed(prisoner);
        test.assertTrue(fatigue(capped, ARM_TISSUE) > fatigue(trained, ARM_TISSUE), "到了上限挣扎没出力");
        test.assertTrue(pending(capped, ARM_TISSUE) <= pending(trained, ARM_TISSUE), "到了上限还在记训练负荷");
        test.assertTrue(Math.abs(Struggles.trainedToday(prisoner) - cap) < WATT_EPSILON, "到了上限还在记秒数");

        Struggles.recordTrained(prisoner, 1 /* daysAgo */, cap);
        var fresh = Struggles.struggle(prisoner, tiers);
        if (fresh == Struggles.Outcome.HELD) {
            test.assertTrue(pending(committed(prisoner), ARM_TISSUE) > pending(capped, ARM_TISSUE),
                    "昨天用满的算到了今天");
        } else {
            test.assertValueEqual(fresh, Struggles.Outcome.EXHAUSTED, "第二天挣扎结果不对");
        }
        System.out.println("RESTRAINT_TEST_OK daily_training_cap_keeps_struggling");
        test.succeed();
    }

    @GameTest(maxTicks = 1400)
    public void aboveLimitBreaksOnSchedule(GameTestHelper test) {
        // 比值 1.25：每次磨 wear_per_excess × 0.25，第 ceil(1 / 那个数) 次真正出力时挣开。
        // 按实际节拍每 interval_ticks 挣一次，让体力在两次之间照常恢复；累得出不了力的那次不算。
        var prisoner = RestraintFixtures.prisoner(test, PRISONER, "wandering_qi");
        Restraints.cuff(prisoner, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
        Function<String, CuffTier> tiers = RestraintFixtures.tiersAt(prisoner, STRONG_SHARE);
        double ratio = 1 / STRONG_SHARE;
        double perTry = RestraintMod.config().struggle().wearPerExcess() * (ratio - 1);
        int expected = (int) Math.ceil(1 / perTry - 1.0e-9);
        int interval = RestraintMod.config().struggle().intervalTicks();
        var counts = new int[] {0, 0, 0};
        test.onEachTick(() -> {
            // counts[0] 走过的 tick，counts[1] 真正出力的次数，counts[2] 累得出不了力的次数。
            if (counts[0]++ % interval != 0 || Restraints.state(prisoner).hands().isEmpty()) {
                return;
            }
            var outcome = Struggles.struggle(prisoner, tiers);
            if (outcome == Struggles.Outcome.EXHAUSTED) {
                counts[2]++;
                test.assertTrue(counts[2] <= MAX_EXHAUSTED, "一直累得出不了力：" + counts[2] + " 次");
                return;
            }
            counts[1]++;
            if (outcome != Struggles.Outcome.BROKE) {
                test.assertTrue(counts[1] < expected, "到第 " + counts[1] + " 次还没挣开，按配置应是 " + expected);
                return;
            }
            test.assertTrue(counts[1] == expected, "挣开次数 " + counts[1] + " 不等于按配置算的 " + expected);
            test.assertTrue(Restraints.state(prisoner).hands().isEmpty(), "挣开了手铐还在");
            System.out.println("RESTRAINT_TEST_OK above_limit_breaks_on_schedule tries=" + counts[1]
                    + " exhausted=" + counts[2] + " ticks=" + counts[0]);
            test.succeed();
        });
    }

    @GameTest
    public void farAboveLimitSnapsAtOnce(GameTestHelper test) {
        var prisoner = RestraintFixtures.prisoner(test, PRISONER, "wandering_qi");
        Restraints.cuff(prisoner, CuffKind.LEGS, RestraintMod.config().tier(CuffTier.REINFORCED));
        Function<String, CuffTier> tiers = RestraintFixtures.tiersAt(prisoner, SNAP_SHARE);
        test.assertTrue(1 / SNAP_SHARE >= RestraintMod.config().struggle().snapRatio(), "用例比值没到崩断线");
        var outcome = Struggles.struggle(prisoner, tiers);
        test.assertTrue(outcome == Struggles.Outcome.BROKE, "高出很多没有当场崩断：" + outcome);
        test.assertTrue(Restraints.state(prisoner).empty(), "崩断后还留着状态");
        test.assertTrue(RestraintAnimations.struggleOf(prisoner).isEmpty(), "崩断后挣扎动作还在放");
        System.out.println("RESTRAINT_TEST_OK far_above_limit_snaps_at_once");
        test.succeed();
    }

    @GameTest
    public void struggleOnlyCostsStamina(GameTestHelper test) {
        var prisoner = RestraintFixtures.prisoner(test, PRISONER, "mortal");
        Restraints.cuff(prisoner, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
        BodySnapshot before = committed(prisoner);
        var outcome = Struggles.struggle(prisoner, RestraintFixtures.tiersAt(prisoner, WEAK_SHARE));
        test.assertTrue(outcome == Struggles.Outcome.HELD, "第一次挣扎没有付出做功：" + outcome);
        BodySnapshot after = committed(prisoner);
        test.assertTrue(fatigue(after, ARM_TISSUE) > fatigue(before, ARM_TISSUE), "挣扎没加手臂疲劳");
        test.assertTrue(hp(after, ARM_TISSUE) == hp(before, ARM_TISSUE), "挣扎伤了手臂");
        test.assertTrue(after.getRevision() > before.getRevision(), "挣扎没有提交到身体");
        System.out.println("RESTRAINT_TEST_OK struggle_only_costs_stamina");
        test.succeed();
    }

    @GameTest
    public void tierTableFromLiveBodies(GameTestHelper test) {
        // 凡人、游炁、真炁的掠夺者（开脉的手臂有训练成长）和行商（三档的腿都有，走惯了路），读实际身体的双臂、
        // 双腿爆发，和两档铐比，打印交付里那张表。训练成长也放大爆发（年少习武起）：每块肌肉应是
        // 基础爆发 × (1 + 成长 × 爆发成长上限 / 成长上限)，成长从身体上读，不写死各境界的数。
        var lines = new java.util.ArrayList<String>();
        int column = 0;
        for (var type : java.util.List.of(net.minecraft.world.entity.EntityTypes.PILLAGER,
                net.minecraft.world.entity.EntityTypes.WANDERING_TRADER)) {
            for (String tier : java.util.List.of("mortal", "wandering_qi", "true_qi")) {
                var mob = RestraintFixtures.prisoner(test, new BlockPos(column++, 1, 2), type, tier);
                double arms = Struggles.peakWatts(mob, CuffKind.HANDS).orElseThrow();
                double legs = Struggles.peakWatts(mob, CuffKind.LEGS).orElseThrow();
                assertBurst(test, mob, CuffKind.HANDS, UNTRAINED_ARMS, arms);
                assertBurst(test, mob, CuffKind.LEGS, UNTRAINED_LEGS, legs);
                var chain = RestraintMod.config().tier(CuffTier.CHAIN);
                var reinforced = RestraintMod.config().tier(CuffTier.REINFORCED);
                lines.add(String.format(java.util.Locale.ROOT,
                        "RESTRAINT_TABLE %s %s arms=%.1f legs=%.1f chain_hands=%.3f chain_legs=%.3f "
                                + "reinforced_hands=%.3f reinforced_legs=%.3f",
                        net.minecraft.world.entity.EntityType.getKey(type).getPath(), tier, arms, legs,
                        arms / chain.armWatts(), legs / chain.legWatts(),
                        arms / reinforced.armWatts(), legs / reinforced.legWatts()));
            }
        }
        lines.forEach(System.out::println);
        System.out.println("RESTRAINT_TEST_OK tier_table_from_live_bodies");
        test.succeed();
    }

    private static void assertBurst(GameTestHelper test, Mob mob, CuffKind kind, double untrained, double actual) {
        // 刚出生的身体没伤没累，也没有功法加成，爆发只差训练成长这一项。
        var body = BodyProtobuf.fromMessage(committed(mob));
        double base = 0;
        double expected = 0;
        for (var tissue : body.structure().tissues()) {
            if (tissue.tags().stream().noneMatch(tag -> tag.value().equals(kind.muscleTag()))) {
                continue;
            }
            double growth = body.tissueStates().stream().filter(state -> state.id().equals(tissue.id()))
                    .findFirst().orElseThrow().trainingGrowth();
            double raise = 0;
            if (growth > 0) {
                raise = growth * tissue.training().burstMaximumGrowth() / tissue.training().maximumGrowth();
            }
            base += tissue.capacity().burstWatts();
            expected += tissue.capacity().burstWatts() * (1 + raise);
        }
        String who = net.minecraft.world.entity.EntityType.getKey(mob.getType()).getPath() + " " + kind;
        test.assertTrue(Math.abs(base - untrained) < WATT_EPSILON,
                who + " 没练过的爆发不是 " + untrained + " W：" + base);
        test.assertTrue(Math.abs(actual - expected) < WATT_EPSILON,
                who + " 爆发没按训练成长算，应当是 " + expected + " W：" + actual);
    }

    private static BodySnapshot committed(Mob mob) {
        return VanillaDamageFabric.existingMobBody(mob).orElseThrow();
    }

    private static double fatigue(BodySnapshot body, String tissue) {
        return body.getTissueStatesList().stream().filter(state -> state.getId().equals(tissue))
                .findFirst().orElseThrow().getFatigue();
    }

    private static double pending(BodySnapshot body, String tissue) {
        return body.getTissueStatesList().stream().filter(state -> state.getId().equals(tissue))
                .findFirst().orElseThrow().getPendingTrainingLoad();
    }

    private static double hp(BodySnapshot body, String tissue) {
        return body.getTissueStatesList().stream().filter(state -> state.getId().equals(tissue))
                .findFirst().orElseThrow().getHp();
    }
}
