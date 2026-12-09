package dev.kizuna.meridian.restraint;

import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 囚禁状态的唯一读写口。状态挂在实体附件上（随实体存档，卸载再加载照旧）；
 * 已加载、戴着铐的生物另记一份名单，挣扎和拴的每 tick 处理只扫名单，不扫全世界的实体。
 */
public final class Restraints {
    public static final AttachmentType<Restraint> STATE = AttachmentRegistry.create(RestraintMod.id("restraint"),
            builder -> builder.persistent(Restraint.CODEC)
                    .syncWith(Restraint.STREAM_CODEC, AttachmentSyncPredicate.all()));
    private static final AttributeModifier SHACKLE_JUMP = new AttributeModifier(RestraintMod.id("shackled_jump"),
            -1, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
    private static final Map<UUID, Mob> LOADED = new LinkedHashMap<>();

    private Restraints() {
        // 只有静态入口。
    }

    static void register() {
        // 引用本类即完成附件登记；附件要在世界读档前登记好。
    }

    public static Restraint state(Mob mob) {
        return mob.getAttachedOrElse(STATE, Restraint.NONE);
    }

    public static boolean restrained(Mob mob, CuffKind kind) {
        return state(mob).cuff(kind).isPresent();
    }

    /** 名单里的生物（已加载、身上有铐或拴）。只读视图，遍历时不要改状态以外的东西。 */
    public static Collection<Mob> loaded() {
        return Collections.unmodifiableCollection(LOADED.values());
    }

    public static void put(Mob mob, Restraint restraint) {
        // 写附件、同步、更新属性和名单，三件事一起做，不留半截状态。
        if (restraint.empty()) {
            mob.removeAttached(STATE);
        } else {
            mob.setAttached(STATE, restraint);
        }
        applyEffects(mob, restraint);
        track(mob, restraint);
        RestraintAnimations.sync(mob, restraint);
    }

    public static void cuff(Mob mob, CuffKind kind, CuffTier tier) {
        put(mob, state(mob).withCuff(kind, Optional.of(new Restraint.Cuff(tier.id(), 0))));
    }

    static void loaded(Mob mob) {
        // 实体进世界（新生成、区块加载、读档）：属性修正是临时的，照附件重新挂上。
        Restraint restraint = state(mob);
        applyEffects(mob, restraint);
        track(mob, restraint);
        RestraintAnimations.sync(mob, restraint);
        restraint.tether().flatMap(Restraint.Tether::anchor)
                .ifPresent(anchor -> mob.setHomeTo(anchor, restraint.tether().get().radius()));
    }

    static void unloaded(Mob mob) {
        LOADED.remove(mob.getUUID());
        RestraintAnimations.unloaded(mob);
    }

    static void clear() {
        LOADED.clear();
        RestraintAnimations.clear();
    }

    private static void track(Mob mob, Restraint restraint) {
        if (restraint.empty() || mob.isRemoved()) {
            LOADED.remove(mob.getUUID());
        } else {
            LOADED.put(mob.getUUID(), mob);
        }
    }

    private static void applyEffects(Mob mob, Restraint restraint) {
        // 脚铐：移速乘配置的倍数，跳跃归零；手铐的限制在出手和起式的拦截里。
        if (!(mob.level() instanceof ServerLevel)) {
            return;
        }
        boolean shackled = restraint.legs().isPresent();
        AttributeInstance speed = mob.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null) {
            speed.removeModifier(RestraintMod.id("shackled_speed"));
            if (shackled) {
                double multiplier = RestraintMod.config().shackledSpeedMultiplier();
                speed.addTransientModifier(new AttributeModifier(RestraintMod.id("shackled_speed"), multiplier - 1,
                        AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            }
        }
        AttributeInstance jump = mob.getAttribute(Attributes.JUMP_STRENGTH);
        if (jump != null) {
            jump.removeModifier(SHACKLE_JUMP.id());
            if (shackled) {
                jump.addTransientModifier(SHACKLE_JUMP);
            }
        }
    }
}
