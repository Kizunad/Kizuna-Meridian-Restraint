package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.server.BodyHealthHost;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 读戴铐对象的身体。生物走 Vanilla-Damage 的读法（推进到此刻、首次会建身；或只读已提交的）；
 * 玩家走健康宿主的 inspect（Human 宿主推进到此刻再返回）。
 */
final class Bodies {
    private static final String HEALTH_HOST_ENTRYPOINT = "meridian_health_host";
    private static List<BodyHealthHost> hosts;

    private Bodies() {
        // 只有静态入口。
    }

    static void start() {
        hosts = FabricLoader.getInstance().getEntrypoints(HEALTH_HOST_ENTRYPOINT, BodyHealthHost.class);
        if (hosts.isEmpty()) {
            throw new IllegalStateException("囚禁附属缺少必需的身体宿主");
        }
    }

    static List<BodyHealthHost> hosts() {
        return hosts;
    }

    /** 推进到此刻的身体；没有身体为空。 */
    static Optional<BodySnapshot> inspect(LivingEntity entity) {
        if (entity instanceof Mob mob) {
            return VanillaDamageFabric.inspectBody(mob);
        }
        return inspectHost(entity);
    }

    /** 只读、不推进（生物）；玩家的宿主读法本身就推进到此刻，开销一样。 */
    static Optional<BodySnapshot> committed(LivingEntity entity) {
        if (entity instanceof Mob mob) {
            return VanillaDamageFabric.existingMobBody(mob);
        }
        return inspectHost(entity);
    }

    private static Optional<BodySnapshot> inspectHost(LivingEntity entity) {
        String requestId = UUID.randomUUID().toString();
        byte[] payload = HealthHostProtobuf.encodeRequest(HealthHostRequest.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(requestId)
                .setSubjectId(entity.getStringUUID())
                .setInspect(true)
                .build());
        for (BodyHealthHost host : hosts) {
            HealthHostResponse response = HealthHostProtobuf.decodeResponse(host.exchange(payload));
            if (response.hasUnbound()) {
                continue;
            }
            return response.hasBody() ? Optional.of(response.getBody()) : Optional.empty();
        }
        return Optional.empty();
    }
}
