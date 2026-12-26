package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.sounds.MeridianSounds;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Optional;

/**
 * 拴。拿锁链对戴铐的生物用：牵在手上；牵着它对栅栏、墙或拴桩用：拴在那里，生物只能在半径内活动。
 * 蹲下空手对它用：先解下锁链，再一副副取下铐（东西还给你）。
 *
 * <p>拴在桩上时用原版的「家」限制它闲逛的范围，再每 tick 把跑出半径的往回拉，和拴绳的手感一样；
 * 拴不会被挣断，铐断了锁链跟着脱落。每 tick 只处理名单里拴着的生物。
 */
public final class Tethers {
    public static final TagKey<Block> ANCHORS = TagKey.create(Registries.BLOCK, RestraintMod.id("tether_anchors"));
    private static final double LEAD_SEARCH_RADIUS = 12;
    private static final double PULL_STIFFNESS = 0.08;
    private static final double MAX_PULL = 0.6;
    private static final double SNAP_DISTANCE_FACTOR = 3;
    private static final double SNAP_DISTANCE_MARGIN = 10;
    private static final int FOLLOW_INTERVAL_TICKS = 10;
    private static final int ANCHOR_CHECK_INTERVAL_TICKS = 20;
    private static final double FOLLOW_SPEED = 1.0;
    private static final double PLAYER_SNAP_MARGIN = 2;
    private static final double ANCHOR_HEIGHT = 0.75;
    private static final float SOUND_VOLUME = 1.0F;
    private static final float SOUND_PITCH = 1.0F;

    private Tethers() {
        // 只有静态入口。
    }

    static void register() {
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> useOnEntity(player, hand, entity));
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> useOnBlock(player, hand, hit.getBlockPos()));
    }

    private static InteractionResult useOnEntity(Player player, InteractionHand hand, Entity entity) {
        if (!(entity instanceof LivingEntity mob) || hand != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS;
        }
        Restraint state = Restraints.state(mob);
        if (!state.cuffed()) {
            return InteractionResult.PASS;
        }
        ItemStack held = player.getItemInHand(hand);
        boolean lead = held.is(Items.IRON_CHAIN) && state.tether().isEmpty();
        boolean release = held.isEmpty() && player.isCrouching();
        if (!lead && !release) {
            return InteractionResult.PASS;
        }
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.SUCCESS;
        }
        if (lead) {
            lead(mob, serverPlayer);
            held.consume(1, player);
        } else {
            release(mob, serverPlayer);
        }
        return InteractionResult.SUCCESS_SERVER;
    }

    private static InteractionResult useOnBlock(Player player, InteractionHand hand, BlockPos pos) {
        // 牵着的都拴到这块上；没牵着的不拦，原版照常处理。
        if (hand != InteractionHand.MAIN_HAND || !player.level().getBlockState(pos).is(ANCHORS)) {
            return InteractionResult.PASS;
        }
        List<LivingEntity> led = ledBy(player);
        if (led.isEmpty()) {
            return InteractionResult.PASS;
        }
        if (!(player.level() instanceof ServerLevel level)) {
            return InteractionResult.SUCCESS;
        }
        for (LivingEntity mob : led) {
            anchor(mob, pos);
        }
        level.playSound(null, pos,
                MeridianSounds.get("restraint.chain.fasten"), SoundSource.BLOCKS, SOUND_VOLUME, SOUND_PITCH);
        return InteractionResult.SUCCESS_SERVER;
    }

    /** 牵在这个玩家手上。 */
    public static void lead(LivingEntity mob, Player player) {
        var tether = Restraint.Tether.led(player.getUUID(), RestraintMod.config().tether().leadRadius());
        Restraints.put(mob, Restraints.state(mob).withTether(Optional.of(tether)));
        clearHome(mob);
        // 锁链套上牵在手里，勒紧的一声。
        player.level().playSound(null, mob.getX(), mob.getY(), mob.getZ(), MeridianSounds.get("restraint.rope.tie"),
                SoundSource.NEUTRAL, SOUND_VOLUME, SOUND_PITCH);
    }

    /** 拴在这个方块上，半径照配置。 */
    public static void anchor(LivingEntity mob, BlockPos pos) {
        anchor(mob, pos, RestraintMod.config().tether().radius());
    }

    /** 拴在这个方块上，指定半径（格）。 */
    public static void anchor(LivingEntity mob, BlockPos pos, int radius) {
        Restraints.put(mob, Restraints.state(mob).withTether(Optional.of(Restraint.Tether.anchored(pos, radius))));
        if (mob instanceof Mob creature) {
            creature.setHomeTo(pos, radius);
            creature.getNavigation().stop();
        }
    }

    private static void clearHome(LivingEntity entity) {
        if (entity instanceof Mob mob) {
            mob.clearHome();
        }
    }

    private static void release(LivingEntity mob, ServerPlayer player) {
        // 先解锁链，再取手铐，最后取脚铐；取下的东西还给动手的人。
        Restraint state = Restraints.state(mob);
        ItemStack returned;
        Restraint updated;
        SoundEvent sound;
        if (state.tether().isPresent()) {
            returned = new ItemStack(Items.IRON_CHAIN);
            updated = state.withTether(Optional.empty());
            clearHome(mob);
            sound = MeridianSounds.get("restraint.rope.untie");
        } else {
            CuffKind kind = state.hands().isPresent() ? CuffKind.HANDS : CuffKind.LEGS;
            returned = new ItemStack(RestraintItems.cuff(kind, state.cuff(kind).orElseThrow().tier()));
            updated = state.withCuff(kind, Optional.empty());
            // 开锁取铐，和上铐那一声成对。
            sound = MeridianSounds.get("restraint.shackle.open");
        }
        Restraints.put(mob, updated);
        if (!player.getInventory().add(returned)) {
            player.drop(returned, false /* dropAround */);
        }
        player.level().playSound(null, mob.getX(), mob.getY(), mob.getZ(), sound, SoundSource.NEUTRAL,
                SOUND_VOLUME, SOUND_PITCH);
    }

    /** 锁链脱落（铐断了、桩没了、牵的人走了）：清拴、清家，锁链掉在生物脚下。 */
    static void dropChain(LivingEntity mob) {
        clearHome(mob);
        if (mob.level() instanceof ServerLevel level) {
            level.playSound(null, mob.getX(), mob.getY(), mob.getZ(),
                    MeridianSounds.get("restraint.chain.drop"), SoundSource.NEUTRAL,
                    SOUND_VOLUME, SOUND_PITCH);
            mob.spawnAtLocation(level, new ItemStack(Items.IRON_CHAIN));
        }
    }

    private static List<LivingEntity> ledBy(Player player) {
        return player.level().getEntitiesOfClass(LivingEntity.class,
                player.getBoundingBox().inflate(LEAD_SEARCH_RADIUS),
                mob -> mob != player && Restraints.state(mob).tether().flatMap(Restraint.Tether::leader)
                        .filter(player.getUUID()::equals).isPresent());
    }

    static void tick(MinecraftServer server) {
        long tick = server.getTickCount();
        var tethered = new java.util.ArrayList<LivingEntity>(Restraints.loaded());
        tethered.addAll(Restraints.players());
        for (LivingEntity mob : tethered) {
            Restraint state = Restraints.state(mob);
            if (state.tether().isEmpty() || !mob.isAlive()) {
                continue;
            }
            Restraint.Tether tether = state.tether().get();
            Optional<Vec3> holder = holder(server, mob, tether, tick);
            if (holder.isEmpty()) {
                Restraints.put(mob, state.withTether(Optional.empty()));
                dropChain(mob);
                continue;
            }
            pull(mob, holder.get(), tether, tick);
        }
    }

    private static Optional<Vec3> holder(MinecraftServer server, LivingEntity mob, Restraint.Tether tether, long tick) {
        // 拴点还在就返回拴点位置；桩被拆了、牵的人不在这个维度或离得太远，返回空，锁链脱落。
        if (tether.anchor().isPresent()) {
            BlockPos anchor = tether.anchor().get();
            boolean checkNow = Cadence.due(tick, mob, ANCHOR_CHECK_INTERVAL_TICKS);
            if (checkNow && mob.level().isLoaded(anchor) && !mob.level().getBlockState(anchor).is(ANCHORS)) {
                return Optional.empty();
            }
            return Optional.of(Vec3.atBottomCenterOf(anchor).add(0, ANCHOR_HEIGHT, 0));
        }
        ServerPlayer leader = server.getPlayerList().getPlayer(tether.leader().orElseThrow());
        if (leader == null || leader.level() != mob.level() || !leader.isAlive()) {
            return Optional.empty();
        }
        double snap = tether.radius() * SNAP_DISTANCE_FACTOR + SNAP_DISTANCE_MARGIN;
        if (leader.distanceToSqr(mob) > snap * snap) {
            return Optional.empty();
        }
        return Optional.of(leader.position());
    }

    private static void pull(LivingEntity mob, Vec3 holder, Restraint.Tether tether, long tick) {
        // 跑出半径就像被拴绳拉住：按超出的长度往回加速度，速度封顶；牵着走时还让它自己往人那边走。
        Vec3 offset = holder.subtract(mob.position());
        double distance = offset.length();
        if (distance <= tether.radius()) {
            return;
        }
        double strength = Math.min(MAX_PULL, (distance - tether.radius()) * PULL_STIFFNESS);
        if (mob instanceof ServerPlayer player && distance > tether.radius() + PLAYER_SNAP_MARGIN) {
            // 玩家的移动由客户端说了算，推速度拉不住硬跑的；跑出半径太多直接拉回半径边上。
            Vec3 back = holder.subtract(offset.scale(tether.radius() / distance));
            player.teleportTo(back.x, player.getY(), back.z);
            return;
        }
        mob.setDeltaMovement(mob.getDeltaMovement().add(offset.scale(strength / distance)));
        mob.hurtMarked = true;
        boolean follow = tether.leader().isPresent() && Cadence.due(tick, mob, FOLLOW_INTERVAL_TICKS);
        if (follow && mob instanceof Mob creature) {
            creature.getNavigation().moveTo(holder.x, holder.y, holder.z, FOLLOW_SPEED);
        }
    }
}
