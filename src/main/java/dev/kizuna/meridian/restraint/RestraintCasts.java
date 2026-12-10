package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LimbStrike;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.server.TechniqueService;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

import java.util.Optional;
import java.util.UUID;

/**
 * 戴铐时拦功法式，用功法库扣费前的起式检查（拦下来不扣费，原因原样回给施放方）：
 * <ul>
 *     <li>手铐：要用手的式——兵器击、出拳掌的肢击、擒、摔、守式、整件消耗或绑在手上的物品、用药、
 *     放飞射物、开凿方块；</li>
 *     <li>脚铐：要用腿的式——腿击、出腿的肢击、冲刺类位移、轻功跃出。</li>
 * </ul>
 * 只看式里声明了哪些效果，不按功法名单写死。
 */
public final class RestraintCasts {
    public static final String HANDS_REJECTION = "meridian_restraint:hands_cuffed";
    public static final String LEGS_REJECTION = "meridian_restraint:legs_shackled";
    private static MinecraftServer server;

    private RestraintCasts() {
        // 只有静态入口。
    }

    static void register() {
        TechniqueFabric.SERVICE_STARTED.register(service -> service.addCastCheck(
                (entity, request) -> check(service, entity, request)));
    }

    static void serverStarted(MinecraftServer started) {
        server = started;
    }

    static void serverStopped() {
        server = null;
    }

    private static Optional<String> check(TechniqueService service, UUID entityUuid, CastRequest request) {
        // 只管戴铐的生物和玩家；找不到实体或没戴铐就放行。
        if (server == null) {
            return Optional.empty();
        }
        LivingEntity mob = find(entityUuid);
        if (mob == null) {
            return Optional.empty();
        }
        Restraint state = Restraints.state(mob);
        if (!state.cuffed()) {
            return Optional.empty();
        }
        TechniqueDefinition definition = service.registry().find(request.getTechnique()).orElse(null);
        if (definition == null) {
            return Optional.empty();
        }
        if (state.hands().isPresent() && usesHands(definition)) {
            return Optional.of(HANDS_REJECTION);
        }
        if (state.legs().isPresent() && usesLegs(definition)) {
            return Optional.of(LEGS_REJECTION);
        }
        return Optional.empty();
    }

    private static LivingEntity find(UUID entityUuid) {
        for (Mob mob : Restraints.loaded()) {
            if (mob.getUUID().equals(entityUuid)) {
                return mob;
            }
        }
        for (ServerPlayer player : Restraints.players()) {
            if (player.getUUID().equals(entityUuid)) {
                // 创造、旁观模式不受铐的限制。
                return player.isCreative() || player.isSpectator() ? null : player;
            }
        }
        return null;
    }

    public static boolean usesHands(TechniqueDefinition definition) {
        for (TechniqueEffect effect : definition.getEffectsList()) {
            boolean hands = switch (effect.getOperationCase()) {
                case WEAPON_STRIKE, GRAPPLE, THROW, GUARD, CONSUME_HELD_ITEM, WEAPON_BIND, USE_BREW,
                     LAUNCH_PROJECTILE, BREAK_BLOCKS, BLOCK_WORK, BOUND_ARM_CUT -> true;
                case LIMB_STRIKE -> effect.getLimbStrike().getLimbCase() == LimbStrike.LimbCase.ARM;
                default -> false;
            };
            if (hands) {
                return true;
            }
        }
        return false;
    }

    public static boolean usesLegs(TechniqueDefinition definition) {
        for (TechniqueEffect effect : definition.getEffectsList()) {
            boolean legs = switch (effect.getOperationCase()) {
                case LEG_STRIKE, IMPULSE -> true;
                case LIMB_STRIKE -> effect.getLimbStrike().getLimbCase() == LimbStrike.LimbCase.LEG;
                case STATUS_BENEFIT -> effect.getStatusBenefit().hasLeap();
                default -> false;
            };
            if (legs) {
                return true;
            }
        }
        return false;
    }
}
