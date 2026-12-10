package dev.kizuna.meridian.restraint;

import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 囚禁状态的唯一读写口。状态挂在实体附件上（随实体存档，卸载再加载照旧；玩家随玩家存档，下线重登照旧），
 * 同步到所有客户端。已加载、戴着铐或拴着的生物和玩家各记一份名单，每 tick 的处理只扫名单，不扫全世界的实体。
 *
 * <p>身上有铐或拴时实体带 {@link #RESTRAINED_TAG} 标签：类人附属的脱困看到这个标签就不拆块、不翻墙。
 */
public final class Restraints {
    public static final AttachmentType<Restraint> STATE = AttachmentRegistry.create(RestraintMod.id("restraint"),
            builder -> builder.persistent(Restraint.CODEC)
                    .syncWith(Restraint.STREAM_CODEC, AttachmentSyncPredicate.all()));
    /** 和类人附属脱困约定的实体标签（{@code HumanoidEscape.RESTRAINED_TAG}）。 */
    public static final String RESTRAINED_TAG = "meridian.restrained";
    private static final AttributeModifier SHACKLE_JUMP = new AttributeModifier(RestraintMod.id("shackled_jump"),
            -1, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
    private static final Map<UUID, Mob> LOADED = new LinkedHashMap<>();
    private static final Map<UUID, ServerPlayer> PLAYERS = new LinkedHashMap<>();

    private Restraints() {
        // 只有静态入口。
    }

    static void register() {
        // 引用本类即完成附件登记；附件要在世界读档前登记好。
    }

    public static Restraint state(LivingEntity entity) {
        return entity.getAttachedOrElse(STATE, Restraint.NONE);
    }

    public static boolean restrained(LivingEntity entity, CuffKind kind) {
        return state(entity).cuff(kind).isPresent();
    }

    /** 这个玩家此刻受不受铐的限制：创造、旁观模式不受（铐留着，切回生存再生效）。 */
    public static boolean binds(Player player, CuffKind kind) {
        return restrained(player, kind) && !player.isCreative() && !player.isSpectator();
    }

    /** 名单里的生物（已加载、身上有铐或拴）。只读视图，遍历时不要改状态以外的东西。 */
    public static Collection<Mob> loaded() {
        return Collections.unmodifiableCollection(LOADED.values());
    }

    /** 名单里的玩家（在线、身上有铐或拴）。 */
    public static Collection<ServerPlayer> players() {
        return Collections.unmodifiableCollection(PLAYERS.values());
    }

    public static void put(LivingEntity entity, Restraint restraint) {
        // 写附件、同步、更新属性、标签和名单，几件事一起做，不留半截状态。
        if (restraint.empty()) {
            entity.removeAttached(STATE);
            entity.removeTag(RESTRAINED_TAG);
        } else {
            entity.setAttached(STATE, restraint);
            entity.addTag(RESTRAINED_TAG);
        }
        applyEffects(entity, restraint);
        track(entity, restraint);
        RestraintAnimations.sync(entity, restraint);
    }

    public static void cuff(LivingEntity entity, CuffKind kind, CuffTier tier) {
        put(entity, state(entity).withCuff(kind, Optional.of(new Restraint.Cuff(tier.id(), 0))));
    }

    /** 全部解开：铐、拴一起去掉（不掉物品）。调试命令和剧情用。 */
    public static void release(LivingEntity entity) {
        if (entity instanceof Mob mob) {
            mob.clearHome();
        }
        put(entity, Restraint.NONE);
    }

    static void loaded(LivingEntity entity) {
        // 实体进世界（新生成、区块加载、读档、玩家上线或重生）：属性修正是临时的，照附件重新挂上。
        Restraint restraint = state(entity);
        if (restraint.empty()) {
            entity.removeTag(RESTRAINED_TAG);
            return;
        }
        applyEffects(entity, restraint);
        track(entity, restraint);
        RestraintAnimations.sync(entity, restraint);
        if (entity instanceof Mob mob) {
            restraint.tether().flatMap(Restraint.Tether::anchor)
                    .ifPresent(anchor -> mob.setHomeTo(anchor, restraint.tether().get().radius()));
        }
    }

    static void unloaded(LivingEntity entity) {
        LOADED.remove(entity.getUUID());
        PLAYERS.remove(entity.getUUID());
        RestraintAnimations.unloaded(entity);
    }

    static void clear() {
        LOADED.clear();
        PLAYERS.clear();
        RestraintAnimations.clear();
    }

    private static void track(LivingEntity entity, Restraint restraint) {
        boolean gone = restraint.empty() || entity.isRemoved();
        if (entity instanceof Mob mob) {
            if (gone) {
                LOADED.remove(mob.getUUID());
            } else {
                LOADED.put(mob.getUUID(), mob);
            }
        } else if (entity instanceof ServerPlayer player) {
            if (gone) {
                PLAYERS.remove(player.getUUID());
            } else {
                PLAYERS.put(player.getUUID(), player);
            }
        }
    }

    private static void applyEffects(LivingEntity entity, Restraint restraint) {
        // 脚铐：移速乘配置的倍数，跳跃归零（玩家的移速、跳跃属性同步到客户端，本人客户端也照这个走）；
        // 手铐的限制在出手、用物品和起式的拦截里。
        if (!(entity.level() instanceof ServerLevel)) {
            return;
        }
        boolean shackled = restraint.legs().isPresent();
        AttributeInstance speed = entity.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null) {
            speed.removeModifier(RestraintMod.id("shackled_speed"));
            if (shackled) {
                double multiplier = RestraintMod.config().shackledSpeedMultiplier();
                speed.addTransientModifier(new AttributeModifier(RestraintMod.id("shackled_speed"), multiplier - 1,
                        AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            }
        }
        AttributeInstance jump = entity.getAttribute(Attributes.JUMP_STRENGTH);
        if (jump != null) {
            jump.removeModifier(SHACKLE_JUMP.id());
            if (shackled) {
                jump.addTransientModifier(SHACKLE_JUMP);
            }
        }
        if (shackled) {
            entity.setSprinting(false);
        }
    }
}
