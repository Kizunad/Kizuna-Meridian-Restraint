package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.AnatomyState;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 从已提交的身体读一组肌肉的爆发功率，能力规则全交给 Framework 的 {@link TissueCapabilities}：
 * 伤势、训练成长（年少训练合并后爆发也随成长放大）、功法和体质的爆发倍率都已算在里面。
 *
 * <p>和铐比的是「不算疲劳的爆发」：Framework 的当前可用爆发 = 基础 × 伤势完好率 × (1 − 疲劳比) × 各项倍率，
 * 这里除掉 (1 − 疲劳比)。挣扎本身只耗体力，累了不会让铐变结实；累到某块肌肉疲劳满了，那一次就付不起，挣扎落空。
 */
public final class MuscleBurst {
    private MuscleBurst() {
        // 纯计算。
    }

    /** 一块肌肉此刻能拿来挣扎的功率（瓦），以及它有没有声明训练参数。 */
    public record Load(String tissueId, double availableWatts, boolean trainable) {
    }

    /**
     * @param peakWatts 不算疲劳的爆发合计，用来和铐的上限比
     * @param loads     每块肌肉此刻能出的功率，挣扎做功照这个付
     */
    public record Reading(double peakWatts, List<Load> loads) {
        public static final Reading NONE = new Reading(0, List.of());

        public boolean empty() {
            return loads.isEmpty();
        }
    }

    public static Reading read(BodyMessages.BodySnapshot message, CuffKind kind) {
        return readAll(message, EnumSet.of(kind)).getOrDefault(kind, Reading.NONE);
    }

    /** 几组肌肉一起读：身体只从消息转换一次。死了的身体每组都读出空。 */
    public static Map<CuffKind, Reading> readAll(BodyMessages.BodySnapshot message, Set<CuffKind> kinds) {
        Map<CuffKind, Reading> readings = new EnumMap<>(CuffKind.class);
        if (message.getVitality().getDead()) {
            kinds.forEach(kind -> readings.put(kind, Reading.NONE));
            return readings;
        }
        BodySnapshot body = BodyProtobuf.fromMessage(message);
        Map<Anatomy.TissueId, AnatomyState.Tissue> states = new HashMap<>();
        for (var state : body.tissueStates()) {
            states.put(state.id(), state);
        }
        for (CuffKind kind : kinds) {
            readings.put(kind, read(body, states, kind));
        }
        return readings;
    }

    private static Reading read(BodySnapshot body, Map<Anatomy.TissueId, AnatomyState.Tissue> states,
                                CuffKind kind) {
        // 没有这组标签的身体（没有手臂或腿肌的生物）读出空。
        double peak = 0;
        var loads = new ArrayList<Load>();
        for (var tissue : body.structure().tissues()) {
            if (!tagged(tissue, kind.muscleTag())) {
                continue;
            }
            double available = TissueCapabilities.available(body, tissue.id()).burstWatts();
            double remaining = 1 - states.get(tissue.id()).fatigue() / tissue.fatigueCapacity();
            if (remaining > 0) {
                peak += available / remaining;
            }
            loads.add(new Load(tissue.id().value(), available, tissue.training() != null));
        }
        return new Reading(peak, List.copyOf(loads));
    }

    private static boolean tagged(Anatomy.TissueDefinition tissue, String tag) {
        return tissue.tags().stream().anyMatch(value -> value.value().equals(tag));
    }
}
