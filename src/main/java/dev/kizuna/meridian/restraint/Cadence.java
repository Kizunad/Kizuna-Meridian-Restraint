package dev.kizuna.meridian.restraint;

import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.world.entity.Entity;

/**
 * 按实体错开的节拍：每只生物每 interval tick 轮到一次，相位由实体编号打散。
 * 不直接拿编号取模：成批刷出的生物编号常按固定步长递增，步长是 interval 的倍数时会全挤在同一 tick。
 */
final class Cadence {
    private Cadence() {
    }

    static boolean due(long tick, Entity entity, int interval) {
        long phase = Math.floorMod(HashCommon.mix(entity.getId()), interval);
        return Math.floorMod(tick + phase, interval) == 0;
    }
}
