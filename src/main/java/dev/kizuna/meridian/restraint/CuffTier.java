package dev.kizuna.meridian.restraint;

import java.util.Set;

/** 一档铐的承受上限：手铐比双臂肌肉的爆发功率合计，脚铐比双腿。单位瓦。 */
public record CuffTier(String id, double armWatts, double legWatts) {
    public static final String CHAIN = "chain";
    public static final String REINFORCED = "reinforced";
    public static final Set<String> IDS = Set.of(CHAIN, REINFORCED);

    public double limitWatts(CuffKind kind) {
        if (kind == CuffKind.HANDS) {
            return armWatts;
        }
        return legWatts;
    }
}
