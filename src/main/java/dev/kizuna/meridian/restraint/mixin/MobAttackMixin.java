package dev.kizuna.meridian.restraint.mixin;

import dev.kizuna.meridian.restraint.CuffKind;
import dev.kizuna.meridian.restraint.Restraints;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 戴手铐的生物出不了手：原版近战一击直接落空。 */
@Mixin(Mob.class)
abstract class MobAttackMixin {
    @Inject(method = "doHurtTarget", at = @At("HEAD"), cancellable = true)
    private void meridianRestraint$handcuffed(ServerLevel level, Entity target, CallbackInfoReturnable<Boolean> result) {
        if (Restraints.restrained((Mob) (Object) this, CuffKind.HANDS)) {
            result.setReturnValue(false);
        }
    }
}
