package dev.kizuna.meridian.restraint;

import dev.kizuna.playeranimation.mobs.MobAnimationServer;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationRequest;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;

import java.util.List;
import java.util.Optional;

/**
 * 囚禁的动作经 PA Mobs 登记在生物身上：手铐挂被铐循环，只拴挂被拴循环，全卸了就停；
 * 村民这类播 _robed 版；挣一下起一段挣扎，比不过铐放慢，没放完不被下一次挣扎掐断。
 */
public final class RestraintAnimationGameTest {
    private static final BlockPos SPOT = new BlockPos(1, 1, 1);
    private static final BlockPos POST = new BlockPos(3, 1, 1);
    private static final int RADIUS = 2;
    /** 上限是爆发的两倍：比值 0.5，比不过，挣扎放到最慢。 */
    private static final double HOPELESS_SHARE = 2.0;
    private static final float SLOWEST_RATE = 0.6F;
    private static final float RATE_EPSILON = 1.0e-4F;

    @GameTest
    public void loopFollowsCuffsAndTether(GameTestHelper test) {
        var prisoner = RestraintFixtures.prisoner(test, SPOT, "mortal");
        var chain = RestraintMod.config().tier(CuffTier.CHAIN);
        Restraints.cuff(prisoner, CuffKind.LEGS, chain);
        test.assertTrue(loops(prisoner).isEmpty(), "只戴脚铐不该挂上身循环：" + loops(prisoner));
        Restraints.cuff(prisoner, CuffKind.HANDS, chain);
        Tethers.anchor(prisoner, test.absolutePos(POST), RADIUS);
        test.assertValueEqual(loops(prisoner), List.of(RestraintAnimations.HANDS_BOUND), "戴手铐又被拴");
        Restraints.put(prisoner, Restraints.state(prisoner).withCuff(CuffKind.HANDS, Optional.empty()));
        test.assertValueEqual(loops(prisoner), List.of(RestraintAnimations.TETHERED), "卸了手铐还拴着");
        Restraints.put(prisoner, Restraints.state(prisoner).withTether(Optional.empty()));
        test.assertTrue(loops(prisoner).isEmpty(), "拴也卸了还挂着循环：" + loops(prisoner));
        Restraints.put(prisoner, Restraint.NONE);
        test.assertTrue(MobAnimationServer.snapshot(prisoner).isEmpty(), "全卸了 PA Mobs 还登记着动作");
        System.out.println("RESTRAINT_TEST_OK loop_follows_cuffs_and_tether");
        test.succeed();
    }

    @GameTest
    public void villagerPlaysRobedClips(GameTestHelper test) {
        var trader = RestraintFixtures.prisoner(test, SPOT, EntityTypes.WANDERING_TRADER, "mortal");
        Restraints.cuff(trader, CuffKind.HANDS, RestraintMod.config().tier(CuffTier.CHAIN));
        test.assertValueEqual(loops(trader), List.of(RestraintAnimations.HANDS_BOUND + "_robed"), "流浪商人被铐");
        Struggles.struggle(trader, RestraintFixtures.tiersAt(trader, HOPELESS_SHARE));
        test.assertTrue(played(trader, RestraintAnimations.STRUGGLE_HANDS + "_robed").isPresent(),
                "流浪商人挣扎没播村民骨架版：" + ids(trader));
        System.out.println("RESTRAINT_TEST_OK villager_plays_robed_clips");
        test.succeed();
    }

    @GameTest
    public void struggleClipSlowsAndIsNotCutShort(GameTestHelper test) {
        var prisoner = RestraintFixtures.prisoner(test, SPOT, "mortal");
        Restraints.cuff(prisoner, CuffKind.LEGS, RestraintMod.config().tier(CuffTier.CHAIN));
        var tiers = RestraintFixtures.tiersAt(prisoner, HOPELESS_SHARE);
        test.assertValueEqual(Struggles.struggle(prisoner, tiers), Struggles.Outcome.HELD, "比不过的一挣");
        var first = played(prisoner, RestraintAnimations.STRUGGLE_LEGS).orElseThrow();
        float rate = first.getPlay().getPlaybackRate();
        test.assertTrue(Math.abs(rate - SLOWEST_RATE) < RATE_EPSILON, "比不过没放慢：" + rate);
        Struggles.struggle(prisoner, tiers);
        var second = played(prisoner, RestraintAnimations.STRUGGLE_LEGS).orElseThrow();
        test.assertValueEqual(second.getRequestId(), first.getRequestId(), "上一段没放完又起了一段");
        System.out.println("RESTRAINT_TEST_OK struggle_clip_slows_and_is_not_cut_short rate=" + rate);
        test.succeed();
    }

    private static List<String> loops(Mob mob) {
        return MobAnimationServer.snapshot(mob).stream()
                .filter(request -> request.getPlay().getLoop())
                .map(request -> request.getPlay().getAnimationId())
                .toList();
    }

    private static Optional<EntityAnimationRequest> played(Mob mob, String clip) {
        return MobAnimationServer.snapshot(mob).stream()
                .filter(request -> request.getPlay().getAnimationId().equals(clip))
                .findFirst();
    }

    private static List<String> ids(Mob mob) {
        return MobAnimationServer.snapshot(mob).stream().map(request -> request.getPlay().getAnimationId()).toList();
    }
}
