package dev.kizuna.meridian.restraint.mixin;

import dev.kizuna.meridian.restraint.CuffKind;
import dev.kizuna.meridian.restraint.Restraints;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 戴手铐的生物拉不开弓、上不了弩、举不起盾（原版「开始使用物品」直接不开始）；
 * 戴脚铐的跳不起来（跳跃属性已归零，这里再挡一次原版直接给的起跳速度）。只管服务端的生物，玩家不在这一版里。
 */
@Mixin(LivingEntity.class)
abstract class LivingEntityRestraintMixin {
    @Inject(method = "startUsingItem", at = @At("HEAD"), cancellable = true)
    private void meridianRestraint$handcuffed(InteractionHand hand, CallbackInfo callback) {
        if ((Object) this instanceof Mob mob && !mob.level().isClientSide()
                && Restraints.restrained(mob, CuffKind.HANDS)) {
            callback.cancel();
        }
    }

    @Inject(method = "jumpFromGround", at = @At("HEAD"), cancellable = true)
    private void meridianRestraint$shackled(CallbackInfo callback) {
        if ((Object) this instanceof Mob mob && !mob.level().isClientSide()
                && Restraints.restrained(mob, CuffKind.LEGS)) {
            callback.cancel();
        }
    }
}
