package dev.kizuna.meridian.restraint;

import com.mojang.authlib.GameProfile;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** 囚禁 GameTest 的公用摆法：带类人身体的掠夺者、假玩家、按实测爆发定上限的铐、存档再读回。 */
final class RestraintFixtures {
    /** 生人附属按这个标签指定出生境界。 */
    static final String TIER_TAG = "meridian_humanoid.tier.";
    private static final int NAME_ID_LENGTH = 8;
    /** 写伤势时比打伤线再低这么多，免得生命折算的舍入正好压在线上。 */
    private static final double BELOW_LINE = 0.75;
    private static final double CRIPPLED_PART_SHARE = 0.2;
    /** 生人附属存身体的存档键。 */
    private static final String HUMANOID_KEY = "meridian_humanoid";
    private static final String BODY_KEY = "body";
    /** 原版血条的存档键：血条只在挨打时跟身体结算，读回存档不会重算，所以一起写。 */
    private static final String HEALTH_KEY = "Health";

    private RestraintFixtures() {
    }

    /** 一只指定境界、已经建好身体的掠夺者，AI 关掉，免得测试中途乱跑乱打。 */
    static Pillager prisoner(GameTestHelper test, BlockPos spot, String tier) {
        return prisoner(test, spot, EntityTypes.PILLAGER, tier);
    }

    /** 指定种类（要是生人附属认的类人）和境界。 */
    static <T extends Mob> T prisoner(GameTestHelper test, BlockPos spot, EntityType<T> type, String tier) {
        ServerLevel level = test.getLevel();
        T mob = type.create(level, EntitySpawnReason.MOB_SUMMONED);
        mob.addTag(TIER_TAG + tier);
        Vec3 position = Vec3.atBottomCenterOf(test.absolutePos(spot));
        mob.snapTo(position.x, position.y, position.z, 0, 0);
        mob.setNoAi(true /* noAi */);
        test.assertTrue(level.addFreshEntity(mob), "生物没有进世界");
        test.assertTrue(VanillaDamageFabric.inspectBody(mob).isPresent(), "生物没有类人身体");
        return mob;
    }

    /**
     * 把它的伤势写到「打伤了」那条线以下，返回读回后的同一只（同 UUID）。
     * 生命按全身各部位折算；连着打同一处会先打死要害，血条还在六成上下，所以照各附属的做法直接写部位存档。
     */
    static Mob weaken(GameTestHelper test, Mob mob) {
        double line = mob.getMaxHealth() * RestraintMod.config().cuffing().weakenedHealthRatio();
        Mob hurt = reload(test.getLevel(), mob, weakenedBody(mob));
        test.assertTrue(hurt.isAlive() && hurt.getHealth() <= line,
                "没写到打伤线以下：" + hurt.getHealth() + " / " + line);
        return hurt;
    }

    /** 全身各部位都按「打伤线乘余量」的比例写回存档，生命折算下来落在线下。 */
    static CompoundTag weakenedBody(Mob mob) {
        double ratio = RestraintMod.config().cuffing().weakenedHealthRatio() * BELOW_LINE;
        var snapshot = VanillaDamageFabric.inspectBody(mob).orElseThrow().toBuilder();
        var parts = snapshot.getStructure().getPartsList();
        for (var part : snapshot.getPartStatesBuilderList()) {
            var definition = parts.stream().filter(entry -> entry.getId().equals(part.getId()))
                    .findFirst().orElseThrow();
            part.setHp(definition.getMaxHp() * ratio);
        }
        CompoundTag data = save(mob);
        data.getCompound(HUMANOID_KEY).orElseThrow().putByteArray(BODY_KEY, snapshot.build().toByteArray());
        data.putFloat(HEALTH_KEY, (float) (mob.getMaxHealth() * ratio));
        return data;
    }

    /**
     * 只把一条胳膊（带手臂肌标签的组织所在的部位）打到只剩两成，其余部位和血条照旧，返回读回后的同一只。
     * 验「只看血条」：胳膊残了、血条还在门槛以上，照样铐不上。
     */
    static Mob crippleArm(GameTestHelper test, Mob mob) {
        double ratio = CRIPPLED_PART_SHARE;
        var snapshot = VanillaDamageFabric.inspectBody(mob).orElseThrow().toBuilder();
        var structure = snapshot.getStructure();
        String arm = structure.getTissuesList().stream()
                .filter(tissue -> tissue.getTagsList().contains(CuffKind.HANDS.muscleTag()))
                .map(tissue -> tissue.getPartId())
                .findFirst().orElseThrow(() -> new AssertionError("身体没有手臂肌"));
        double maxHp = structure.getPartsList().stream().filter(part -> part.getId().equals(arm))
                .findFirst().orElseThrow().getMaxHp();
        for (var part : snapshot.getPartStatesBuilderList()) {
            if (part.getId().equals(arm)) {
                part.setHp(maxHp * ratio);
            }
        }
        CompoundTag data = save(mob);
        data.getCompound(HUMANOID_KEY).orElseThrow().putByteArray(BODY_KEY, snapshot.build().toByteArray());
        return reload(test.getLevel(), mob, data);
    }

    /** 每个用例一个自己的假玩家（同时跑的用例不共用一个位置）。 */
    static FakePlayer applier(GameTestHelper test, BlockPos spot) {
        UUID id = UUID.randomUUID();
        var profile = new GameProfile(id, "cuff_" + id.toString().substring(0, NAME_ID_LENGTH));
        FakePlayer player = FakePlayer.get(test.getLevel(), profile);
        Vec3 position = Vec3.atBottomCenterOf(test.absolutePos(spot));
        player.snapTo(position.x, position.y, position.z, 0, 0);
        return player;
    }

    /** 两档上限都按这只生物实测的爆发乘 {@code limitShare}：比值正好是 1 / limitShare。 */
    static Function<String, CuffTier> tiersAt(net.minecraft.world.entity.LivingEntity mob, double limitShare) {
        double arms = Struggles.peakWatts(mob, CuffKind.HANDS).orElseThrow() * limitShare;
        double legs = Struggles.peakWatts(mob, CuffKind.LEGS).orElseThrow() * limitShare;
        Map<String, CuffTier> tiers = Map.of(
                CuffTier.CHAIN, new CuffTier(CuffTier.CHAIN, arms, legs),
                CuffTier.REINFORCED, new CuffTier(CuffTier.REINFORCED, arms, legs));
        return tiers::get;
    }

    static CompoundTag save(Mob mob) {
        var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, mob.registryAccess());
        mob.saveWithoutId(output);
        return output.buildResult();
    }

    /** 模拟区块卸载再加载：原实体按卸载移除，从存档数据新建一只同 UUID 的放回世界。 */
    static Mob reload(ServerLevel level, Mob previous) {
        return reload(level, previous, save(previous));
    }

    /** 同上，但读回的是给定的存档数据。 */
    static Mob reload(ServerLevel level, Mob previous, CompoundTag data) {
        var type = previous.getType();
        previous.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
        Mob mob = (Mob) type.create(level, EntitySpawnReason.LOAD);
        mob.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data));
        if (!level.addFreshEntity(mob)) {
            throw new AssertionError("重载的实体没有进世界");
        }
        return mob;
    }
}
