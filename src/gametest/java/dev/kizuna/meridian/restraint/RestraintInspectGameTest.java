package dev.kizuna.meridian.restraint;

import com.mojang.authlib.GameProfile;
import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.server.BodyHealthHost;
import dev.kizuna.meridian.technique.fabric.testing.RecordingConnection;
import dev.kizuna.meridian.technique.fabric.testing.TestPlayers;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 读戴铐玩家的身体改走进程内 inspect：同一刻和原来走字节读到的一样；顺带量每次多少毫秒。 */
public final class RestraintInspectGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_restraint_test");
    private static final int BENCH_READS = 40;

    @GameTest(maxTicks = 200)
    public void playerReadMatchesTheOldByteRead(GameTestHelper test) {
        var level = test.getLevel();
        UUID id = UUID.randomUUID();
        var player = new ServerPlayer(level.getServer(), level, new GameProfile(id, "rinsp_" + id.toString().substring(0, 8)),
                ClientInformation.createDefault());
        // Human 缺必装 UI 接收通道会暂停身体，这里都声明上。
        var connection = new RecordingConnection(List.of(Identifier.parse("meridian:body_view"),
                Identifier.parse("meridian:gathering_response"), Identifier.parse("meridian:opening_response"),
                Identifier.parse("meridian_progression:event"), Identifier.parse("kizuna_players_animation:play"),
                Identifier.parse("kizuna_players_animation:stop")));
        TestPlayers.logIn(player, connection);
        player.setGameMode(GameType.SURVIVAL);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(byteRead(player).isPresent(), "玩家身体还没建好"))
                .thenExecute(() -> {
                    // 同一刻先旧后新、再新后旧，两种读法都得逐字段相同。
                    Optional<BodySnapshot> old = byteRead(player);
                    test.assertTrue(old.equals(Bodies.inspect(player)), "新旧读法同一刻读到的身体不同");
                    test.assertTrue(Bodies.committed(player).equals(byteRead(player)), "只读读法也应相同");
                    double[] byteMs = new double[BENCH_READS];
                    double[] inspectMs = new double[BENCH_READS];
                    for (int index = 0; index < BENCH_READS; index++) {
                        long start = System.nanoTime();
                        byteRead(player);
                        byteMs[index] = (System.nanoTime() - start) / 1e6;
                        start = System.nanoTime();
                        Bodies.inspect(player);
                        inspectMs[index] = (System.nanoTime() - start) / 1e6;
                    }
                    LOGGER.info("RSREAD-BENCH restraint player inspect[ms] median={} p90={} bytes[ms] median={} p90={}",
                            percentile(inspectMs, 50), percentile(inspectMs, 90),
                            percentile(byteMs, 50), percentile(byteMs, 90));
                    connection.disconnectFromClient();
                })
                .thenSucceed();
    }

    /** 改之前读玩家身体的写法，原样留作对照。 */
    private static Optional<BodySnapshot> byteRead(ServerPlayer player) {
        String requestId = UUID.randomUUID().toString();
        byte[] payload = HealthHostProtobuf.encodeRequest(HealthHostRequest.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION).setRequestId(requestId)
                .setSubjectId(player.getStringUUID()).setInspect(true).build());
        for (BodyHealthHost host : Bodies.hosts()) {
            HealthHostResponse response = HealthHostProtobuf.decodeResponse(host.exchange(payload));
            if (response.hasUnbound()) {
                continue;
            }
            return response.hasBody() ? Optional.of(response.getBody()) : Optional.empty();
        }
        return Optional.empty();
    }

    private static String percentile(double[] values, int percent) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int index = Math.min(sorted.length - 1, (int) Math.ceil(percent / 100.0 * sorted.length) - 1);
        return String.format("%.3f", sorted[Math.max(0, index)]);
    }
}
