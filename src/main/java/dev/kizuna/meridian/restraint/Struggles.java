package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ExertTissue;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ExertTissues;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.server.BodyHealthHost;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * 挣扎。每只戴铐的生物按自己的节拍（实体编号打散后错开，不扎堆在同一 tick）每 interval 试一次；
 * 上回已知挣不开的、上回累得出不了力的，隔 hopeless_interval 才再试。每次：
 * <ol>
 *     <li>读推进到此刻的身体（和宿主做功前那一步推进到同一时刻，版本对得上；只读已提交的旧版本，
 *     宿主一推进时间版本就变，做功必然撞版本）；</li>
 *     <li>按戴着的铐把对应肌肉此刻能出的功率全力做功 effort_seconds，经健康宿主的可信做功入口提交，只耗体力；
 *     付不起（累到疲劳满）这次就落空；</li>
 *     <li>拿不算疲劳的爆发和铐的上限比：低于上限挣不开；超出越多磨得越快；比值到 snap_ratio 当场崩断。</li>
 * </ol>
 * 挣扎做功走可信做功入口，算训练。每只每个游戏日真正出力的秒数有上限（daily_effort_seconds），
 * 用完当天不再挣，免得铐着自家生物刷爆发成长。这笔账只记在内存里，服务器重启清零。
 */
public final class Struggles {
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_restraint");
    private static final String HEALTH_HOST_ENTRYPOINT = "meridian_health_host";
    /** 提交的功率留一点余量，免得和 Framework 在整个时段取最低值的校验撞线。 */
    private static final double EFFORT_SHARE = 0.95;
    /** 磨损逐次相加的浮点误差：差这么一点算磨满。 */
    private static final double WEAR_EPSILON = 1.0e-9;
    private static final float STRUGGLE_VOLUME = 0.6F;
    private static final float BREAK_VOLUME = 1.0F;
    private static final float BREAK_PITCH = 0.7F;
    private static final float JITTER_DEGREES = 12;
    private static final int BREAK_PARTICLES = 16;
    private static final int STRUGGLE_PARTICLES = 3;
    private static final double PARTICLE_SPREAD = 0.25;
    private static final double PARTICLE_SPEED = 0.08;
    private static final double TORSO_HEIGHT = 0.5;
    private static final double FEET_HEIGHT = 0.1;
    private static List<BodyHealthHost> hosts;
    private static final Map<UUID, Memory> MEMORY = new HashMap<>();
    private static final Map<UUID, Spent> SPENT = new HashMap<>();
    private static final long TICKS_PER_DAY = 24_000;
    private static final RestraintMetrics METRICS = new RestraintMetrics();

    /** 上回这只生物的结果：上回是不是挣不开、上回是不是累得出不了力。两样都隔慢节拍再试。 */
    private record Memory(boolean hopeless, boolean resting) {
        boolean slow() {
            return hopeless || resting;
        }
    }

    /** 某只生物某个游戏日已经真正出力挣扎了多少秒。 */
    private record Spent(long day, double seconds) {
        double on(long today) {
            return day == today ? seconds : 0;
        }
    }

    /** 一次挣扎的结果，GameTest 和性能实测读。SPENT：今天挣扎做功已到上限，不挣。 */
    public enum Outcome { SKIPPED, NO_BODY, SPENT, EXHAUSTED, CONFLICT, HELD, WORN, BROKE }

    /** 宿主对一次做功的答复：成功给新身体，失败给失败码。 */
    private record Exertion(Optional<BodySnapshot> body, FailureCode failure) {
        static Exertion refused(FailureCode failure) {
            return new Exertion(Optional.empty(), failure);
        }
    }

    private Struggles() {
        // 只有静态入口。
    }

    static void start() {
        hosts = FabricLoader.getInstance().getEntrypoints(HEALTH_HOST_ENTRYPOINT, BodyHealthHost.class);
        if (hosts.isEmpty()) {
            throw new IllegalStateException("囚禁附属缺少必需的身体宿主");
        }
    }

    static void clear() {
        MEMORY.clear();
        SPENT.clear();
        METRICS.reset();
    }

    static void forget(UUID mob) {
        MEMORY.remove(mob);
        SPENT.remove(mob);
    }

    /** 这只生物今天已经真正出力挣扎了多少秒。 */
    public static double spentToday(Mob mob) {
        Spent spent = SPENT.get(mob.getUUID());
        return spent == null ? 0 : spent.on(today(mob));
    }

    /** GameTest 用：直接记这只生物在「今天往前 daysAgo 天」挣扎了多少秒。 */
    static void recordSpent(Mob mob, long daysAgo, double seconds) {
        SPENT.put(mob.getUUID(), new Spent(today(mob) - daysAgo, seconds));
    }

    private static long today(Mob mob) {
        return ((ServerLevel) mob.level()).getOverworldClockTime() / TICKS_PER_DAY;
    }

    public static RestraintMetrics metrics() {
        return METRICS;
    }

    /** 这一 tick 轮到的都挣扎一次，返回挣扎了几只。 */
    static int tick(MinecraftServer server) {
        // 只扫名单；挣开会改名单，所以先拷一份。
        int attempts = 0;
        var config = RestraintMod.config().struggle();
        long tick = server.getTickCount();
        for (Mob mob : List.copyOf(Restraints.loaded())) {
            if (!Restraints.state(mob).cuffed() || !mob.isAlive()) {
                continue;
            }
            Memory memory = MEMORY.get(mob.getUUID());
            int interval = config.intervalTicks();
            if (memory != null && memory.slow()) {
                interval = config.hopelessIntervalTicks();
            }
            if (!Cadence.due(tick, mob, interval)) {
                continue;
            }
            attempts++;
            struggle(mob);
        }
        return attempts;
    }

    /** 立刻挣扎一次，上限照配置。 */
    public static Outcome struggle(Mob mob) {
        return struggle(mob, RestraintMod.config()::tier);
    }

    /** 立刻挣扎一次，各档上限由调用方给（GameTest 按这只生物实测的爆发定上限）。 */
    public static Outcome struggle(Mob mob, Function<String, CuffTier> tiers) {
        Restraint state = Restraints.state(mob);
        if (!state.cuffed()) {
            return Outcome.SKIPPED;
        }
        var config = RestraintMod.config().struggle();
        double spent = spentToday(mob);
        if (spent + config.effortSeconds() > config.dailyEffortSeconds() + WEAR_EPSILON) {
            // 今天挣够了，歇着；照慢节拍再看，过了这一天再挣。
            remember(mob, true /* hopeless */, true /* resting */);
            return counted(Outcome.SPENT);
        }
        long started = System.nanoTime();
        Optional<BodySnapshot> found = VanillaDamageFabric.inspectBody(mob);
        if (found.isEmpty()) {
            return counted(Outcome.NO_BODY);
        }
        BodySnapshot body = found.get();
        Map<CuffKind, MuscleBurst.Reading> readings = MuscleBurst.readAll(body, cuffedKinds(state));
        boolean hopeless = hopeless(state, readings, tiers);
        long read = System.nanoTime();
        METRICS.stage(RestraintMetrics.Stage.READ, read - started);
        Exertion exertion = exert(mob, body, readings);
        long exerted = System.nanoTime();
        METRICS.stage(RestraintMetrics.Stage.EXERT, exerted - read);
        if (exertion.body().isEmpty()) {
            return counted(refused(mob, hopeless, exertion.failure()));
        }
        SPENT.put(mob.getUUID(), new Spent(today(mob), spent + config.effortSeconds()));
        remember(mob, hopeless, false /* resting */);
        shake(mob, state);
        CuffKind shown = state.hands().isPresent() ? CuffKind.HANDS : CuffKind.LEGS;
        RestraintAnimations.struggled(mob, state, ratio(state, shown, readings.get(shown), tiers));
        Outcome outcome = wear(mob, state, readings, tiers);
        METRICS.stage(RestraintMetrics.Stage.EFFECTS, System.nanoTime() - exerted);
        return counted(outcome);
    }

    private static Outcome counted(Outcome outcome) {
        METRICS.outcome(outcome);
        return outcome;
    }

    /** 这只生物某组肌肉不算疲劳的爆发（瓦）；没身体时为空。GameTest 和交付表格用。 */
    public static Optional<Double> peakWatts(Mob mob, CuffKind kind) {
        return VanillaDamageFabric.existingMobBody(mob).map(body -> MuscleBurst.read(body, kind).peakWatts());
    }

    /** 这只生物的某组肌肉和它身上那副铐的比值；没铐或没身体时为空。 */
    public static Optional<Double> ratio(Mob mob, CuffKind kind) {
        Restraint state = Restraints.state(mob);
        var cuff = state.cuff(kind);
        var body = VanillaDamageFabric.existingMobBody(mob);
        if (cuff.isEmpty() || body.isEmpty()) {
            return Optional.empty();
        }
        double peak = MuscleBurst.read(body.get(), kind).peakWatts();
        return Optional.of(peak / RestraintMod.config().tier(cuff.get().tier()).limitWatts(kind));
    }

    private static java.util.Set<CuffKind> cuffedKinds(Restraint state) {
        var kinds = java.util.EnumSet.noneOf(CuffKind.class);
        for (CuffKind kind : CuffKind.values()) {
            if (state.cuff(kind).isPresent()) {
                kinds.add(kind);
            }
        }
        return kinds;
    }

    private static boolean hopeless(Restraint state, Map<CuffKind, MuscleBurst.Reading> readings,
                                    Function<String, CuffTier> tiers) {
        // 每副铐都比不过，才放慢节拍。
        for (var entry : readings.entrySet()) {
            if (ratio(state, entry.getKey(), entry.getValue(), tiers) >= 1) {
                return false;
            }
        }
        return true;
    }

    private static double ratio(Restraint state, CuffKind kind, MuscleBurst.Reading reading,
                                Function<String, CuffTier> tiers) {
        double limit = tiers.apply(state.cuff(kind).orElseThrow().tier()).limitWatts(kind);
        return reading.peakWatts() / limit;
    }

    private static Outcome refused(Mob mob, boolean hopeless, FailureCode failure) {
        // 撞版本（这一 tick 里别的东西先改了身体）不算累，下个正常节拍再试；累得出不了力的歇一个慢节拍。
        if (failure == FailureCode.REVISION_CONFLICT) {
            remember(mob, hopeless, false /* resting */);
            return Outcome.CONFLICT;
        }
        remember(mob, hopeless, true /* resting */);
        return Outcome.EXHAUSTED;
    }

    private static void remember(Mob mob, boolean hopeless, boolean resting) {
        MEMORY.put(mob.getUUID(), new Memory(hopeless, resting));
    }

    private static Exertion exert(Mob mob, BodySnapshot body,
                                                Map<CuffKind, MuscleBurst.Reading> readings) {
        // 一次挣扎把戴铐那几组肌肉一起做功，按身体当前版本原子提交；付不起就整笔不提交。
        double seconds = RestraintMod.config().struggle().effortSeconds();
        var loads = ExertTissues.newBuilder();
        for (var reading : readings.values()) {
            for (var load : reading.loads()) {
                if (load.availableWatts() > 0) {
                    loads.addLoads(ExertTissue.newBuilder()
                            .setTissueId(load.tissueId())
                            .setForceNewtons(0)
                            .setPowerWatts(load.availableWatts() * EFFORT_SHARE)
                            .setDurationSeconds(seconds));
                }
            }
        }
        if (loads.getLoadsCount() == 0) {
            return Exertion.refused(FailureCode.TISSUE_LOAD_EXCEEDED);
        }
        String requestId = UUID.randomUUID().toString();
        var envelope = RequestEnvelope.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(requestId)
                .setBodyCommand(BodyCommand.newBuilder()
                        .setBodyId(body.getId())
                        .setExpectedRevision(body.getRevision())
                        .setExertTissues(loads));
        byte[] payload = HealthHostProtobuf.encodeRequest(HealthHostRequest.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(requestId)
                .setSubjectId(mob.getStringUUID())
                .setExertion(envelope)
                .build());
        for (BodyHealthHost host : hosts) {
            HealthHostResponse response = HealthHostProtobuf.decodeResponse(host.exchange(payload));
            if (response.hasUnbound()) {
                continue;
            }
            if (response.hasBody()) {
                return new Exertion(Optional.of(response.getBody()), FailureCode.FAILURE_CODE_UNSPECIFIED);
            }
            FailureCode code = response.getFailure().getCode();
            if (code != FailureCode.TISSUE_LOAD_EXCEEDED && code != FailureCode.MODULE_UNAVAILABLE
                    && code != FailureCode.REVISION_CONFLICT) {
                LOGGER.warn("挣扎做功被身体宿主拒绝：{} {}", mob.getStringUUID(), code);
            }
            return Exertion.refused(code);
        }
        return Exertion.refused(FailureCode.MODULE_UNAVAILABLE);
    }

    private static Outcome wear(Mob mob, Restraint state, Map<CuffKind, MuscleBurst.Reading> readings,
                                Function<String, CuffTier> tiers) {
        // 各副铐各算各的：比值到崩断线当场断；超出上限的按超出量磨损，磨满断。
        var config = RestraintMod.config().struggle();
        Restraint updated = state;
        Outcome outcome = Outcome.HELD;
        List<CuffKind> broken = new ArrayList<>();
        for (var entry : readings.entrySet()) {
            CuffKind kind = entry.getKey();
            double ratio = ratio(state, kind, entry.getValue(), tiers);
            if (ratio < 1) {
                continue;
            }
            Restraint.Cuff cuff = state.cuff(kind).orElseThrow();
            Restraint.Cuff worn = cuff.worn(config.wearPerExcess() * (ratio - 1));
            if (ratio >= config.snapRatio() || worn.wear() >= 1 - WEAR_EPSILON) {
                updated = updated.withCuff(kind, Optional.empty());
                broken.add(kind);
            } else {
                updated = updated.withCuff(kind, Optional.of(worn));
                outcome = Outcome.WORN;
            }
        }
        if (!broken.isEmpty()) {
            outcome = Outcome.BROKE;
            dropReleasedTether(mob, state, updated);
            breakEffects(mob, broken);
        }
        if (!updated.equals(state)) {
            Restraints.put(mob, updated);
        }
        return outcome;
    }

    private static void dropReleasedTether(Mob mob, Restraint before, Restraint after) {
        // 两副铐都断了，锁链跟着脱落，掉在原地。
        if (before.tether().isPresent() && after.tether().isEmpty()) {
            Tethers.dropChain(mob);
        }
    }

    private static void shake(Mob mob, Restraint state) {
        // 挣一下：身子拧一下，铁链哗啦一声。
        if (!(mob.level() instanceof ServerLevel level)) {
            return;
        }
        float jitter = (mob.getRandom().nextFloat() * 2 - 1) * JITTER_DEGREES;
        mob.setYBodyRot(mob.yBodyRot + jitter);
        level.playSound(null, mob.getX(), mob.getY(), mob.getZ(), SoundEvents.CHAIN_HIT, SoundSource.NEUTRAL,
                STRUGGLE_VOLUME, 1.0F + mob.getRandom().nextFloat() * 0.2F);
        double height = state.hands().isPresent() ? TORSO_HEIGHT : FEET_HEIGHT;
        level.sendParticles(ParticleTypes.CRIT, mob.getX(), mob.getY() + mob.getBbHeight() * height, mob.getZ(),
                STRUGGLE_PARTICLES, PARTICLE_SPREAD, PARTICLE_SPREAD, PARTICLE_SPREAD, PARTICLE_SPEED);
    }

    private static void breakEffects(Mob mob, List<CuffKind> broken) {
        if (!(mob.level() instanceof ServerLevel level)) {
            return;
        }
        level.playSound(null, mob.getX(), mob.getY(), mob.getZ(), SoundEvents.CHAIN_BREAK, SoundSource.NEUTRAL,
                BREAK_VOLUME, BREAK_PITCH);
        var chain = new ItemParticleOption(ParticleTypes.ITEM, Items.IRON_CHAIN);
        for (CuffKind kind : broken) {
            double height = kind == CuffKind.HANDS ? TORSO_HEIGHT : FEET_HEIGHT;
            level.sendParticles(chain, mob.getX(), mob.getY() + mob.getBbHeight() * height, mob.getZ(),
                    BREAK_PARTICLES, PARTICLE_SPREAD, PARTICLE_SPREAD, PARTICLE_SPREAD, PARTICLE_SPEED);
        }
    }
}
