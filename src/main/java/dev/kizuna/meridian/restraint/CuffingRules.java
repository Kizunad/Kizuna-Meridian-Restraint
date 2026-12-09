package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.minecraft.util.Mth;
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
 * 身体判断只看有没有对应的肌肉组（手臂肌或腿肌标签），不按物种写死；没有身体的生物铐不上。
 */
public final class CuffingRules {
    private static final double HALF = 0.5;

    private CuffingRules() {
        // 纯判断。
    }

    public enum Verdict { ALLOWED, NO_LIMBS, ALREADY_CUFFED, RESISTING }

    public static Verdict judge(Player applier, Mob target, CuffKind kind) {
        if (!target.isAlive()) {
            return Verdict.NO_LIMBS;
        }
        Restraint state = Restraints.state(target);
        if (state.cuff(kind).isPresent()) {
            return Verdict.ALREADY_CUFFED;
        }
        // 铐是玩家一次性的动作，读一次推进到此刻的身体（首次会建身）；每 tick 的挣扎才只读已提交的。
        var body = VanillaDamageFabric.inspectBody(target);
        if (body.isEmpty() || MuscleBurst.read(body.get(), kind).empty()) {
            return Verdict.NO_LIMBS;
        }
        if (state.cuffed() || weakened(target) || staggered(target) || ambushed(applier, target)) {
            return Verdict.ALLOWED;
        }
        return Verdict.RESISTING;
    }

    static boolean weakened(Mob target) {
        return target.getHealth() <= target.getMaxHealth() * RestraintMod.config().cuffing().weakenedHealthRatio();
    }

    static boolean staggered(Mob target) {
        return TechniqueFabric.running()
                && TechniqueFabric.service().staggerRemainingMillis(target.getUUID()) > 0;
    }

    static boolean ambushed(Player applier, Mob target) {
        // 只看水平面：它头朝的方向和指向你的方向夹角超过视野的一半，就是在它背后。
        if (!applier.isCrouching() || target.getTarget() == applier) {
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
