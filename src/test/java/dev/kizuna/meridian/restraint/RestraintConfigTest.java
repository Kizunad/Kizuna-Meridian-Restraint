package dev.kizuna.meridian.restraint;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class RestraintConfigTest {
    private static final double EPSILON = 1.0e-9;

    @Test
    public void bundledConfigParses() {
        RestraintConfig config = RestraintConfig.bundled();
        assertEquals(20, config.struggle().intervalTicks());
        assertEquals(1500.0, config.tier(CuffTier.CHAIN).limitWatts(CuffKind.HANDS), EPSILON);
        assertEquals(6000.0, config.tier(CuffTier.REINFORCED).limitWatts(CuffKind.LEGS), EPSILON);
        assertEquals(0.4, config.cuffing().weakenedHealthRatio(), EPSILON);
        assertEquals(60.0, config.struggle().dailyTrainingSeconds(), EPSILON);
    }

    @Test
    public void unknownKeyRefusesToStart() {
        String text = bundledText().replace("snap_ratio = 1.5", "snap_ratio = 1.5\nsnap_ration = 2.0");
        assertThrows(IllegalArgumentException.class, () -> RestraintConfig.parse(text));
    }

    @Test
    public void outOfRangeRefusesToStart() {
        String snapBelowOne = bundledText().replace("snap_ratio = 1.5", "snap_ratio = 0.9");
        assertThrows(IllegalArgumentException.class, () -> RestraintConfig.parse(snapBelowOne));
        String fastSpeed = bundledText().replace("speed_multiplier = 0.3", "speed_multiplier = 1.5");
        assertThrows(IllegalArgumentException.class, () -> RestraintConfig.parse(fastSpeed));
        String fractionalTicks = bundledText().replace("interval_ticks = 20", "interval_ticks = 20.5");
        assertThrows(IllegalArgumentException.class, () -> RestraintConfig.parse(fractionalTicks));
        String healthAboveOne = bundledText().replace("weakened_health_ratio = 0.4", "weakened_health_ratio = 1.2");
        assertThrows(IllegalArgumentException.class, () -> RestraintConfig.parse(healthAboveOne));
        String oldPartKey = bundledText().replace("weakened_health_ratio = 0.4",
                "weakened_health_ratio = 0.4\nweakened_part_ratio = 0.35");
        assertThrows(IllegalArgumentException.class, () -> RestraintConfig.parse(oldPartKey));
        String negativeDaily = bundledText().replace("daily_training_seconds = 60.0", "daily_training_seconds = -1.0");
        assertThrows(IllegalArgumentException.class, () -> RestraintConfig.parse(negativeDaily));
    }

    @Test
    public void tiersMustMatchItems() {
        String missing = bundledText().replaceAll("(?s)\\[tiers\\.reinforced\\].*", "");
        assertThrows(IllegalArgumentException.class, () -> RestraintConfig.parse(missing));
        String extra = bundledText() + "\n[tiers.golden]\narm_watts = 1.0\nleg_watts = 1.0\n";
        assertThrows(IllegalArgumentException.class, () -> RestraintConfig.parse(extra));
    }

    private static String bundledText() {
        try (var stream = RestraintConfig.class.getResourceAsStream("/" + RestraintConfig.FILE_NAME)) {
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }
}
