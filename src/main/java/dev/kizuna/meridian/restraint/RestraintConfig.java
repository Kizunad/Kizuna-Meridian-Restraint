package dev.kizuna.meridian.restraint;

import org.tomlj.Toml;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * meridian-restraint.toml：怎么铐得上、挣扎的节奏和磨损、脚铐减速、拴的半径、各档铐的承受上限。
 * 拼错的键、类型不对、越界的值一律拒绝启动，不悄悄落回初值。
 */
public record RestraintConfig(Cuffing cuffing, Struggle struggle, double shackledSpeedMultiplier, Tether tether,
                              Map<String, CuffTier> tiers) {
    public static final String FILE_NAME = "meridian-restraint.toml";
    private static final String DEFAULT_RESOURCE = "/" + FILE_NAME;
    private static final Set<String> ROOT_KEYS = Set.of("cuffing", "struggle", "shackles", "tether", "tiers");
    private static final Set<String> CUFFING_KEYS = Set.of("weakened_part_ratio", "weakened_health_ratio",
            "front_view_degrees");
    private static final Set<String> STRUGGLE_KEYS = Set.of("interval_ticks", "hopeless_interval_ticks",
            "effort_seconds", "wear_per_excess", "snap_ratio", "daily_effort_seconds");
    private static final Set<String> SHACKLE_KEYS = Set.of("speed_multiplier");
    private static final Set<String> TETHER_KEYS = Set.of("radius", "lead_radius");
    private static final Set<String> TIER_KEYS = Set.of("arm_watts", "leg_watts");
    private static final double FULL_CIRCLE_DEGREES = 360;
    private static final int MAX_INTERVAL_TICKS = 1200;
    private static final double MAX_EFFORT_SECONDS = 5;
    private static final double MAX_WEAR_PER_EXCESS = 100;
    private static final double MAX_SNAP_RATIO = 100;
    private static final double MAX_DAILY_EFFORT_SECONDS = 86_400;
    private static final int MAX_RADIUS = 32;
    private static final double MAX_WATTS = 1.0e7;

    public RestraintConfig {
        tiers = Map.copyOf(tiers);
        if (!tiers.keySet().equals(CuffTier.IDS)) {
            throw new IllegalArgumentException("[tiers] 必须正好写 " + CuffTier.IDS + "：" + tiers.keySet());
        }
    }

    /** 铐得上的条件：最伤部位的生命比例门槛、血量比例门槛；正前方多大的总角度算「看得见」。 */
    public record Cuffing(double weakenedPartRatio, double weakenedHealthRatio, double frontViewDegrees) {
    }

    /** 挣扎：两种间隔（tick）、每次做功秒数、每单位超出磨掉多少、当场崩断的比值、每只每天最多做功几秒。 */
    public record Struggle(int intervalTicks, int hopelessIntervalTicks, double effortSeconds,
                           double wearPerExcess, double snapRatio, double dailyEffortSeconds) {
    }

    /** 拴：拴在桩上的半径、牵着走时离人最远的格数。 */
    public record Tether(int radius, int leadRadius) {
    }

    public CuffTier tier(String id) {
        CuffTier tier = tiers.get(id);
        if (tier == null) {
            throw new IllegalArgumentException("没有这一档铐：" + id);
        }
        return tier;
    }

    public static RestraintConfig load(Path path) {
        // 首次启动复制随包文件；之后只读，不覆盖服主改过的文件。
        try {
            if (!Files.exists(path)) {
                Files.createDirectories(path.getParent());
                try (InputStream bundled = RestraintConfig.class.getResourceAsStream(DEFAULT_RESOURCE)) {
                    Files.copy(bundled, path);
                }
            }
            return parse(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new UncheckedIOException("读不了囚禁配置 " + path, failure);
        }
    }

    public static RestraintConfig bundled() {
        // 测试和没有配置目录的场合直接读随包文件。
        try (InputStream bundled = RestraintConfig.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            return parse(new String(bundled.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new UncheckedIOException("读不了随包的囚禁配置", failure);
        }
    }

    public static RestraintConfig parse(String text) {
        // 读、校验键，再逐项取值；每一项都必须写。
        TomlParseResult toml = Toml.parse(text);
        if (toml.hasErrors()) {
            throw new IllegalArgumentException("囚禁配置写法有错：" + toml.errors());
        }
        onlyKeys("", toml, ROOT_KEYS);

        TomlTable cuffingTable = table(toml, "cuffing");
        onlyKeys("cuffing", cuffingTable, CUFFING_KEYS);
        var cuffing = new Cuffing(
                within("cuffing.weakened_part_ratio", number(cuffingTable, "weakened_part_ratio", "cuffing"), 0, 1),
                within("cuffing.weakened_health_ratio", number(cuffingTable, "weakened_health_ratio", "cuffing"), 0, 1),
                within("cuffing.front_view_degrees", number(cuffingTable, "front_view_degrees", "cuffing"), 0,
                        FULL_CIRCLE_DEGREES));

        TomlTable struggleTable = table(toml, "struggle");
        onlyKeys("struggle", struggleTable, STRUGGLE_KEYS);
        var struggle = new Struggle(
                integer("struggle.interval_ticks", struggleTable, "interval_ticks", 1, MAX_INTERVAL_TICKS),
                integer("struggle.hopeless_interval_ticks", struggleTable, "hopeless_interval_ticks", 1,
                        MAX_INTERVAL_TICKS),
                open("struggle.effort_seconds", number(struggleTable, "effort_seconds", "struggle"), 0,
                        MAX_EFFORT_SECONDS),
                open("struggle.wear_per_excess", number(struggleTable, "wear_per_excess", "struggle"), 0,
                        MAX_WEAR_PER_EXCESS),
                open("struggle.snap_ratio", number(struggleTable, "snap_ratio", "struggle"), 1, MAX_SNAP_RATIO),
                open("struggle.daily_effort_seconds", number(struggleTable, "daily_effort_seconds", "struggle"), 0,
                        MAX_DAILY_EFFORT_SECONDS));

        TomlTable shackleTable = table(toml, "shackles");
        onlyKeys("shackles", shackleTable, SHACKLE_KEYS);
        double speed = within("shackles.speed_multiplier", number(shackleTable, "speed_multiplier", "shackles"), 0, 1);

        TomlTable tetherTable = table(toml, "tether");
        onlyKeys("tether", tetherTable, TETHER_KEYS);
        var tether = new Tether(
                integer("tether.radius", tetherTable, "radius", 1, MAX_RADIUS),
                integer("tether.lead_radius", tetherTable, "lead_radius", 1, MAX_RADIUS));

        TomlTable tierTable = table(toml, "tiers");
        var tiers = new LinkedHashMap<String, CuffTier>();
        for (String id : tierTable.keySet()) {
            String name = "tiers." + id;
            TomlTable entry = table(tierTable, id, name);
            onlyKeys(name, entry, TIER_KEYS);
            tiers.put(id, new CuffTier(id,
                    open(name + ".arm_watts", number(entry, "arm_watts", name), 0, MAX_WATTS),
                    open(name + ".leg_watts", number(entry, "leg_watts", name), 0, MAX_WATTS)));
        }
        return new RestraintConfig(cuffing, struggle, speed, tether, tiers);
    }

    private static TomlTable table(TomlTable parent, String key) {
        return table(parent, key, key);
    }

    private static TomlTable table(TomlTable parent, String key, String name) {
        if (!(parent.get(key) instanceof TomlTable table)) {
            throw new IllegalArgumentException("囚禁配置缺少表 [" + name + "]");
        }
        return table;
    }

    private static void onlyKeys(String name, TomlTable table, Set<String> allowed) {
        for (String key : table.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("囚禁配置 [" + name + "] 不认识的键：" + key);
            }
        }
    }

    private static double number(TomlTable table, String key, String name) {
        if (!(table.get(key) instanceof Number value)) {
            throw new IllegalArgumentException("囚禁配置 [" + name + "] 缺少数值 " + key);
        }
        return value.doubleValue();
    }

    private static int integer(String path, TomlTable table, String key, int minimum, int maximum) {
        if (!(table.get(key) instanceof Long value)) {
            throw new IllegalArgumentException("囚禁配置 " + path + " 必须是整数");
        }
        if (value < minimum || value > maximum) {
            throw new IllegalArgumentException("囚禁配置 " + path + " 要在 " + minimum + " 到 " + maximum + " 之间：" + value);
        }
        return value.intValue();
    }

    private static double within(String path, double value, double minimum, double maximum) {
        // 闭区间。
        if (!Double.isFinite(value) || value < minimum || value > maximum) {
            throw new IllegalArgumentException("囚禁配置 " + path + " 要在 " + minimum + " 到 " + maximum + " 之间：" + value);
        }
        return value;
    }

    private static double open(String path, double value, double exclusiveMinimum, double maximum) {
        // 下界不含。
        if (!Double.isFinite(value) || value <= exclusiveMinimum || value > maximum) {
            throw new IllegalArgumentException("囚禁配置 " + path + " 要大于 " + exclusiveMinimum + "、不超过 " + maximum + "：" + value);
        }
        return value;
    }
}
