package dev.kizuna.meridian.restraint.mixin;

import dev.kizuna.meridian.restraint.CuffKind;
import dev.kizuna.meridian.restraint.Restraints;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 戴手铐的拉不开弓、上不了弩、举不起盾（原版「开始使用物品」直接不开始）；玩家吃喝、服药照样能（手铐在身前）。
 * 戴脚铐的跳不起来（跳跃属性已归零，这里再挡一次原版直接给的起跳速度），玩家也跑不起来。
 * 生物只在服务端拦；玩家两端都拦（状态附件同步到客户端），本人客户端不会先动了再被拉回。
 * 创造、旁观模式的玩家不受限制。
 */
@Mixin(LivingEntity.class)
abstract class LivingEntityRestraintMixin {
    @Inject(method = "startUsingItem", at = @At("HEAD"), cancellable = true)
    private void meridianRestraint$handcuffed(InteractionHand hand, CallbackInfo callback) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (self instanceof Mob mob && !mob.level().isClientSide() && Restraints.restrained(mob, CuffKind.HANDS)) {
            callback.cancel();
        } else if (self instanceof Player player && Restraints.binds(player, CuffKind.HANDS)
                && !player.getItemInHand(hand).has(DataComponents.CONSUMABLE)) {
            callback.cancel();
        }
    }

    @Inject(method = "jumpFromGround", at = @At("HEAD"), cancellable = true)
    private void meridianRestraint$shackled(CallbackInfo callback) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (self instanceof Mob mob && !mob.level().isClientSide() && Restraints.restrained(mob, CuffKind.LEGS)) {
            callback.cancel();
        } else if (self instanceof Player player && Restraints.binds(player, CuffKind.LEGS)) {
            callback.cancel();
        }
    }

    @Inject(method = "setSprinting", at = @At("HEAD"), cancellable = true)
    private void meridianRestraint$noSprint(boolean sprinting, CallbackInfo callback) {
        if (sprinting && (Object) this instanceof Player player && Restraints.binds(player, CuffKind.LEGS)) {
            callback.cancel();
        }
    }
}
