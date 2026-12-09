package dev.kizuna.meridian.restraint;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.monster.illager.Pillager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 50 只被铐的生物挣扎时每 tick 的耗时。只在 -PrestraintPerf=1 下跑（平时直接过），结果写到运行目录 perf-restraint.txt。
 * 同一批 50 只带类人身体的掠夺者（AI 关掉，排除寻路和打斗的干扰）依次测三段，每段先热身再取样：
 * <ol>
 *     <li>不开：没戴铐；</li>
 *     <li>开·挣得动：手脚都铐、上限压到实测爆发略下（比值约 1.001，只磨不断），每 20 tick 挣一次——最贵的情形；</li>
 *     <li>开·挣不动：照随包配置的锁链档，比值低于 1，每 100 tick 才试一次——平常的情形。</li>
 * </ol>
 * 每段记整个服务端 tick 的耗时（中位、p95、平均）和囚禁处理本身的耗时。
 */
public final class RestraintPerfGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_restraint_perf");
    private static final String PROPERTY = "meridian.restraint.perf";
    private static final String OUTPUT = "perf-restraint.txt";
    private static final int PRISONERS = 50;
    private static final int ROW = 7;
    private static final int WARMUP_TICKS = 60;
    private static final int SAMPLE_TICKS = 400;
    private static final double ACTIVE_SHARE = 0.999;
    private static final double NANOS_PER_MICRO = 1_000;
    private static final double NANOS_PER_MILLI = 1_000_000;
    private static final double P95 = 0.95;
    private static final double MEDIAN = 0.5;
    private static long tickStartedNanos;
    private static long lastTickNanos;

    static {
        ServerTickEvents.START_SERVER_TICK.register(server -> tickStartedNanos = System.nanoTime());
        ServerTickEvents.END_SERVER_TICK.register(server -> lastTickNanos = System.nanoTime() - tickStartedNanos);
    }

    private enum Phase { OFF, ACTIVE, HOPELESS }

    @GameTest(maxTicks = 2400)
    public void fiftyPrisonersStruggle(GameTestHelper test) {
        if (System.getProperty(PROPERTY) == null) {
            test.succeed();
            return;
        }
        RestraintConfig bundled = RestraintMod.config();
        List<Pillager> prisoners = new ArrayList<>();
        for (int index = 0; index < PRISONERS; index++) {
            var spot = new BlockPos(index % ROW, 1, index / ROW);
            prisoners.add(RestraintFixtures.prisoner(test, spot, "mortal"));
        }
        var lines = new ArrayList<String>();
        var window = new long[SAMPLE_TICKS];
        var state = new int[] {0, 0};
        test.onEachTick(() -> {
            // state[0] 是第几段，state[1] 是这一段走了几 tick；热身期不取样。
            Phase phase = Phase.values()[state[0]];
            int tick = state[1]++;
            if (tick == 0) {
                enter(phase, prisoners, bundled);
            }
            if (tick == WARMUP_TICKS) {
                Struggles.metrics().reset();
            }
            if (tick >= WARMUP_TICKS) {
                window[tick - WARMUP_TICKS] = lastTickNanos;
            }
            if (tick == WARMUP_TICKS + SAMPLE_TICKS - 1) {
                lines.add(report(phase, window));
                state[0]++;
                state[1] = 0;
                if (state[0] == Phase.values().length) {
                    RestraintMod.useConfig(bundled);
                    write(test, lines);
                    test.succeed();
                }
            }
        });
    }

    private static void enter(Phase phase, List<Pillager> prisoners, RestraintConfig bundled) {
        switch (phase) {
            case OFF -> prisoners.forEach(mob -> Restraints.put(mob, Restraint.NONE));
            case ACTIVE -> {
                // 上限压到 50 只里最弱那只的爆发略下，保证每只都「挣得动」但磨得极慢，整段不会挣开。
                double arms = Double.MAX_VALUE;
                double legs = Double.MAX_VALUE;
                for (Pillager mob : prisoners) {
                    arms = Math.min(arms, Struggles.peakWatts(mob, CuffKind.HANDS).orElseThrow());
                    legs = Math.min(legs, Struggles.peakWatts(mob, CuffKind.LEGS).orElseThrow());
                }
                var tier = new CuffTier(CuffTier.CHAIN, arms * ACTIVE_SHARE, legs * ACTIVE_SHARE);
                var reinforced = new CuffTier(CuffTier.REINFORCED, arms * ACTIVE_SHARE, legs * ACTIVE_SHARE);
                RestraintMod.useConfig(new RestraintConfig(bundled.cuffing(), bundled.struggle(),
                        bundled.shackledSpeedMultiplier(), bundled.tether(),
                        Map.of(CuffTier.CHAIN, tier, CuffTier.REINFORCED, reinforced)));
                for (Pillager mob : prisoners) {
                    Restraints.cuff(mob, CuffKind.HANDS, tier);
                    Restraints.cuff(mob, CuffKind.LEGS, tier);
                }
            }
            case HOPELESS -> {
                RestraintMod.useConfig(bundled);
                for (Pillager mob : prisoners) {
                    Restraints.put(mob, Restraint.NONE);
                    Restraints.cuff(mob, CuffKind.HANDS, bundled.tier(CuffTier.CHAIN));
                    Restraints.cuff(mob, CuffKind.LEGS, bundled.tier(CuffTier.CHAIN));
                }
            }
        }
    }

    private static String report(Phase phase, long[] window) {
        long[] sorted = Arrays.copyOf(window, window.length);
        Arrays.sort(sorted);
        double mean = Arrays.stream(window).average().orElse(0);
        var metrics = Struggles.metrics();
        double ownMean = (double) metrics.totalNanos() / Math.max(1, metrics.ticks());
        var line = new StringBuilder(String.format(java.util.Locale.ROOT,
                "phase=%s prisoners=%d ticks=%d tick_ms_median=%.3f tick_ms_p95=%.3f tick_ms_mean=%.3f "
                        + "restraint_us_mean=%.1f restraint_us_max=%.1f struggles_per_tick=%.2f",
                phase.name().toLowerCase(java.util.Locale.ROOT), PRISONERS, window.length,
                sorted[sorted.length / 2] / NANOS_PER_MILLI, sorted[(int) (sorted.length * P95)] / NANOS_PER_MILLI,
                mean / NANOS_PER_MILLI, ownMean / NANOS_PER_MICRO, metrics.maxNanos() / NANOS_PER_MICRO,
                (double) metrics.attempts() / Math.max(1, metrics.ticks())));
        // 每次挣扎各阶段的平均耗时和各结果的次数，看时间花在哪、多少次是白挣。
        for (var stage : RestraintMetrics.Stage.values()) {
            String name = stage.name().toLowerCase(java.util.Locale.ROOT);
            line.append(String.format(java.util.Locale.ROOT, " %s_us=%.1f %s_us_median=%.1f %s_us_p95=%.1f",
                    name, metrics.meanStageNanos(stage) / NANOS_PER_MICRO,
                    name, metrics.stageQuantileNanos(stage, MEDIAN) / NANOS_PER_MICRO,
                    name, metrics.stageQuantileNanos(stage, P95) / NANOS_PER_MICRO));
        }
        for (var outcome : Struggles.Outcome.values()) {
            line.append(' ').append(outcome.name().toLowerCase(java.util.Locale.ROOT)).append('=')
                    .append(metrics.outcomes(outcome));
        }
        return line.toString();
    }

    private static void write(GameTestHelper test, List<String> lines) {
        lines.forEach(line -> LOGGER.info("restraint-perf {}", line));
        Path output = test.getLevel().getServer().getServerDirectory().resolve(OUTPUT);
        try {
            Files.write(output, lines, StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
