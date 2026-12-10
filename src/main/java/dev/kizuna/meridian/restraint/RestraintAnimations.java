package dev.kizuna.meridian.restraint;

import dev.kizuna.playeranimation.animation.PlayerAnimationAction;
import dev.kizuna.playeranimation.mobs.MobAnimationServer;
import dev.kizuna.playeranimation.server.ServerPlayerAnimations;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.villager.AbstractVillager;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 囚禁的动作：生物身上一段状态循环（被铐、被拴）加每次挣扎的一次性动作，玩家上铐一段。
 * 剪辑都在 PA 的 restraint 分组，每种各是各的；村民这类挂袍子的几何播 _robed 版。
 */
final class RestraintAnimations {
    static final String HANDS_BOUND = "restraint_hands_bound";
    static final String TETHERED = "restraint_tethered";
    static final String STRUGGLE_HANDS = "restraint_struggle_hands";
    static final String STRUGGLE_LEGS = "restraint_struggle_legs";
    private static final String ROBED_SUFFIX = "_robed";
    private static final int TICKS_PER_SECOND = 20;
    private static final double STRUGGLE_HANDS_SECONDS = 1.5;
    private static final double STRUGGLE_LEGS_SECONDS = 2.3;
    /** 比不过铐的生物挣得慢，最慢放到原速的这么多；比得过的原速。 */
    private static final float SLOWEST_STRUGGLE_RATE = 0.6F;
    private static final float FULL_RATE = 1.0F;
    /** 正在放的状态循环；只在换段时发请求，同一段不重发。 */
    private static final Map<UUID, String> LOOPS = new HashMap<>();
    /** 正在放的挣扎动作和放到哪一 tick 为止；没放完不再起播，不让一段动作被下一次挣扎掐断。 */
    private static final Map<UUID, Struggling> STRUGGLE_UNTIL = new HashMap<>();

    private record Struggling(String clip, long until) {
    }

    private RestraintAnimations() {
        // 只有静态入口。
    }

    /** 状态改了或生物、玩家刚进世界：按铐和拴换状态循环。 */
    static void sync(LivingEntity entity, Restraint state) {
        if (!(entity.level() instanceof ServerLevel)) {
            return;
        }
        Optional<String> desired = loop(state).map(id -> variant(entity, id));
        String current = LOOPS.get(entity.getUUID());
        if (desired.isPresent() && desired.get().equals(current)) {
            return;
        }
        if (current != null) {
            stop(entity, current);
            LOOPS.remove(entity.getUUID());
        }
        if (desired.isPresent()) {
            repeat(entity, desired.get());
            LOOPS.put(entity.getUUID(), desired.get());
        }
        if (!state.cuffed()) {
            // 铐全断了：崩开那一下起播的挣扎动作立刻停，不然手还并在身前挣上一两秒。
            Struggling struggling = STRUGGLE_UNTIL.remove(entity.getUUID());
            if (struggling != null && entity.level().getGameTime() < struggling.until()) {
                stop(entity, struggling.clip());
            }
        }
    }

    private static void repeat(LivingEntity entity, String clip) {
        // 生物走 PA Mobs；玩家走 PA 本体（循环段由剪辑自己声明循环）。
        if (entity instanceof Mob mob) {
            MobAnimationServer.repeat(mob, clip);
        } else if (entity instanceof ServerPlayer player) {
            ServerPlayerAnimations.play(player, clip);
        }
    }

    private static void stop(LivingEntity entity, String clip) {
        if (entity instanceof Mob mob) {
            MobAnimationServer.stop(mob, clip);
        } else if (entity instanceof ServerPlayer player) {
            ServerPlayerAnimations.stop(player, clip);
        }
    }

    /** 实际挣了一下：戴手铐挣手，只戴脚铐挣脚；比值越低放得越慢。 */
    static void struggled(LivingEntity mob, Restraint state, double ratio) {
        long now = mob.level().getGameTime();
        Struggling playing = STRUGGLE_UNTIL.get(mob.getUUID());
        if (playing != null && now < playing.until()) {
            return;
        }
        boolean hands = state.hands().isPresent();
        String clip = hands ? STRUGGLE_HANDS : STRUGGLE_LEGS;
        double seconds = hands ? STRUGGLE_HANDS_SECONDS : STRUGGLE_LEGS_SECONDS;
        float rate = (float) Math.clamp(ratio, SLOWEST_STRUGGLE_RATE, FULL_RATE);
        String shown = variant(mob, clip);
        if (mob instanceof Mob creature) {
            MobAnimationServer.playFrom(creature, shown, now, rate);
        } else if (mob instanceof ServerPlayer player) {
            ServerPlayerAnimations.playFrom(player, shown, now, rate);
        }
        STRUGGLE_UNTIL.put(mob.getUUID(),
                new Struggling(shown, now + (long) Math.ceil(seconds * TICKS_PER_SECOND / rate)));
    }

    /** 玩家给生物上铐。 */
    static void applied(ServerPlayer player) {
        ServerPlayerAnimations.play(player, PlayerAnimationAction.RESTRAINT_APPLY_CUFFS);
    }

    static void unloaded(LivingEntity mob) {
        // 出世界时 PA Mobs 那边不再补发，本地记录一起清；回来时 sync 重新起播。
        LOOPS.remove(mob.getUUID());
        STRUGGLE_UNTIL.remove(mob.getUUID());
    }

    static void clear() {
        LOOPS.clear();
        STRUGGLE_UNTIL.clear();
    }

    /** 测试用：这只生物现在在放哪段挣扎动作（没放完的）。 */
    static Optional<String> struggleOf(LivingEntity mob) {
        Struggling playing = STRUGGLE_UNTIL.get(mob.getUUID());
        if (playing == null || mob.level().getGameTime() >= playing.until()) {
            return Optional.empty();
        }
        return Optional.of(playing.clip());
    }

    /** 测试用：这只生物现在挂着哪段状态循环。 */
    static Optional<String> loopOf(LivingEntity mob) {
        return Optional.ofNullable(LOOPS.get(mob.getUUID()));
    }

    private static Optional<String> loop(Restraint state) {
        // 手铐的姿势盖过被拴：两段都只管上身，戴着手铐被拴还是两手并在身前。
        if (state.hands().isPresent()) {
            return Optional.of(HANDS_BOUND);
        }
        if (state.tether().isPresent()) {
            return Optional.of(TETHERED);
        }
        return Optional.empty();
    }

    private static String variant(LivingEntity mob, String clip) {
        if (mob instanceof AbstractVillager) {
            return clip + ROBED_SUFFIX;
        }
        return clip;
    }
}
