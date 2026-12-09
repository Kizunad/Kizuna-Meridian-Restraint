package dev.kizuna.meridian.restraint;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

/**
 * 囚禁每 tick 处理（挣扎、拴）花了多少时间，给性能实测读。只在服务端主线程写。
 * 另按阶段记每次挣扎的耗时（读身体算爆发、经宿主做功、动作音效和磨损），并数各种结果各几次。
 * 每阶段还留最近一批单次耗时，好算中位数和 p95：均值会被偶发的整机卡顿拉高，看不出平常一次要多久。
 */
public final class RestraintMetrics {
    /** 一次挣扎的几个阶段。 */
    public enum Stage { READ, EXERT, EFFECTS }

    private long ticks;
    private long nanos;
    private long maxNanos;
    private long attempts;
    private final Map<Stage, Long> stageNanos = new EnumMap<>(Stage.class);
    private final Map<Stage, Long> stageCounts = new EnumMap<>(Stage.class);
    private final Map<Struggles.Outcome, Long> outcomes = new EnumMap<>(Struggles.Outcome.class);
    /** 每阶段最多留这么多次单次耗时，满了从头覆盖。 */
    private static final int SAMPLES_KEPT = 4096;
    private final Map<Stage, long[]> samples = new EnumMap<>(Stage.class);

    public void record(long elapsedNanos, int attemptCount) {
        ticks++;
        nanos += elapsedNanos;
        maxNanos = Math.max(maxNanos, elapsedNanos);
        attempts += attemptCount;
    }

    public void stage(Stage stage, long elapsedNanos) {
        stageNanos.merge(stage, elapsedNanos, Long::sum);
        long count = stageCounts.merge(stage, 1L, Long::sum);
        long[] kept = samples.computeIfAbsent(stage, ignored -> new long[SAMPLES_KEPT]);
        kept[(int) ((count - 1) % SAMPLES_KEPT)] = elapsedNanos;
    }

    public void outcome(Struggles.Outcome outcome) {
        outcomes.merge(outcome, 1L, Long::sum);
    }

    public void reset() {
        ticks = 0;
        nanos = 0;
        maxNanos = 0;
        attempts = 0;
        stageNanos.clear();
        stageCounts.clear();
        outcomes.clear();
        samples.clear();
    }

    public long ticks() {
        return ticks;
    }

    public long totalNanos() {
        return nanos;
    }

    public long maxNanos() {
        return maxNanos;
    }

    public long attempts() {
        return attempts;
    }

    /** 这一阶段平均每次多少纳秒；没走过这一阶段为 0。 */
    public double meanStageNanos(Stage stage) {
        long count = stageCounts.getOrDefault(stage, 0L);
        if (count == 0) {
            return 0;
        }
        return (double) stageNanos.getOrDefault(stage, 0L) / count;
    }

    /** 这一阶段留下的单次耗时里第 quantile 分位（0 到 1）是多少纳秒；没走过这一阶段为 0。 */
    public long stageQuantileNanos(Stage stage, double quantile) {
        long count = stageCounts.getOrDefault(stage, 0L);
        if (count == 0) {
            return 0;
        }
        long[] kept = Arrays.copyOf(samples.get(stage), (int) Math.min(count, SAMPLES_KEPT));
        Arrays.sort(kept);
        int index = (int) Math.min(kept.length - 1, Math.floor(kept.length * quantile));
        return kept[index];
    }

    public long outcomes(Struggles.Outcome outcome) {
        return outcomes.getOrDefault(outcome, 0L);
    }
}
