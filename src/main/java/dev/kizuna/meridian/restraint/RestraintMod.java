package dev.kizuna.meridian.restraint;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

/**
 * 囚禁附属入口：读配置、登记物品和拴桩、挂实体加载卸载钩子、起式检查，每 tick 跑挣扎和拴。
 * 状态都在实体附件上，本类只持有配置。
 */
public final class RestraintMod implements ModInitializer {
    public static final String MOD_ID = "meridian_restraint";
    private static RestraintConfig config;

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    public static RestraintConfig config() {
        return config;
    }

    /** GameTest 换数值用；正式运行只在启动时读一次文件。 */
    public static void useConfig(RestraintConfig replacement) {
        config = replacement;
    }

    @Override
    public void onInitialize() {
        // 配置坏了直接拒绝启动，不带着初值跑。
        config = RestraintConfig.load(FabricLoader.getInstance().getConfigDir().resolve(RestraintConfig.FILE_NAME));
        Restraints.register();
        RestraintItems.register();
        PlayerRestraints.register();
        Tethers.register();
        RestraintCasts.register();
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof LivingEntity living) {
                Restraints.loaded(living);
            }
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            if (entity instanceof LivingEntity living) {
                Restraints.unloaded(living);
                if (living instanceof Mob) {
                    // 玩家的当日训练账跟人走，下线重登不清零。
                    Struggles.forget(living.getUUID());
                }
            }
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof Mob mob && Restraints.state(mob).tether().isPresent()) {
                Tethers.dropChain(mob);
            }
        });
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            Struggles.start();
            RestraintCasts.serverStarted(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            Restraints.clear();
            Struggles.clear();
            PlayerRestraints.clear();
            RestraintCasts.serverStopped();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            // 拴和挣扎一起计时，性能实测读这一个数。
            long started = System.nanoTime();
            Tethers.tick(server);
            int attempts = Struggles.tick(server);
            Struggles.metrics().record(System.nanoTime() - started, attempts);
        });
    }
}
