package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import net.minecraft.util.Mth;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * 铐不铐得上。清醒、能动、正看着你的对手会反抗，铐不上；满足任一条就能铐：
 * <ol>
 *     <li>已经戴着另一副铐：手被铐住踢不动人，脚被铐住躲不开；</li>
 *     <li>打到配置的程度：原版血量占上限的比例不高于血量门槛。伤重了反抗无力（只看血条，用户 12-10 定）；</li>
 *     <li>晕住：功法打出的僵直没过，身体不听使唤；</li>
 *     <li>从背后偷袭：蹲着、在它正前方视野以外、它没把你当目标。它没察觉，来不及反应。</li>
 * </ol>
 * 玩家也能被铐（用户 12-10 定），条件同上；另外创造、旁观模式不能铐，原版不让你打这个玩家（PvP 关、同队不许友伤）就不能铐。
 * 身体判断只看有没有对应的肌肉组（手臂肌或腿肌标签），不按物种写死；没有身体的生物铐不上。
 */
public final class CuffingRules {
    private static final double HALF = 0.5;

    private CuffingRules() {
        // 纯判断。
    }

    /** IMMUNE：玩家在创造、旁观模式，或服务器没开 PvP。 */
    public enum Verdict { ALLOWED, NO_LIMBS, ALREADY_CUFFED, RESISTING, IMMUNE }

    public static Verdict judge(Player applier, LivingEntity target, CuffKind kind) {
        if (!target.isAlive()) {
            return Verdict.NO_LIMBS;
        }
        if (target instanceof Player victim && (victim.isCreative() || victim.isSpectator()
                || applier instanceof ServerPlayer attacker && !attacker.canHarmPlayer(victim))) {
            // 原版判断能不能打这个玩家：PvP 规则、队伍友伤，铐人跟着走。
            return Verdict.IMMUNE;
        }
        Restraint state = Restraints.state(target);
        if (state.cuff(kind).isPresent()) {
            return Verdict.ALREADY_CUFFED;
        }
        // 铐是玩家一次性的动作，读一次推进到此刻的身体（首次会建身）；每 tick 的挣扎才只读已提交的。
        var body = Bodies.inspect(target);
        if (body.isEmpty() || MuscleBurst.read(body.get(), kind).empty()) {
            return Verdict.NO_LIMBS;
        }
        if (state.cuffed() || weakened(target) || staggered(target) || ambushed(applier, target)) {
            return Verdict.ALLOWED;
        }
        return Verdict.RESISTING;
    }

    static boolean weakened(LivingEntity target) {
        return target.getHealth() <= target.getMaxHealth() * RestraintMod.config().cuffing().weakenedHealthRatio();
    }

    static boolean staggered(LivingEntity target) {
        return TechniqueFabric.running()
                && TechniqueFabric.service().staggerRemainingMillis(target.getUUID()) > 0;
    }

    static boolean ambushed(Player applier, LivingEntity target) {
        // 只看水平面：它头朝的方向和指向你的方向夹角超过视野的一半，就是在它背后。玩家没有攻击目标，只看朝向。
        if (!applier.isCrouching() || target instanceof Mob mob && mob.getTarget() == applier) {
            return false;
        }
        Vec3 toApplier = applier.position().subtract(target.position()).multiply(1, 0, 1);
        if (toApplier.lengthSqr() == 0) {
            return false;
        }
        float yaw = target.getYHeadRot() * Mth.DEG_TO_RAD;
        Vec3 facing = new Vec3(-Mth.sin(yaw), 0, Mth.cos(yaw));
        double cosine = facing.dot(toApplier.normalize());
        double halfView = RestraintMod.config().cuffing().frontViewDegrees() * HALF * Mth.DEG_TO_RAD;
        return cosine < Math.cos(halfView);
    }
}
