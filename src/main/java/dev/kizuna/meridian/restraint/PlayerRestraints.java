package dev.kizuna.meridian.restraint;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 玩家被铐（用户 12-10 定）。和生物共用状态、铐、档位和挣扎规则，这里只管玩家特有的几件事：
 * <ul>
 *     <li>戴手铐：打不了人、挖不了也放不了方块、用不了手里的东西、对生物用不了东西；空手开门、按按钮照样行，
 *     吃喝服药照样行（待定 A、B 按推荐）。创造、旁观模式不受限；</li>
 *     <li>挣扎：客户端按「挣扎」键发一个空包，服务端限速（两次之间至少 interval_ticks），按生物同一套规则挣一次；</li>
 *     <li>死了：铐和锁链掉在原地，重生不戴（待定 E 按推荐）；下线重登照旧戴着；</li>
 *     <li>调试命令 {@code /restraint cuff|release|status}，权限 2。</li>
 * </ul>
 */
public final class PlayerRestraints {
    public static final CustomPacketPayload.Type<Struggle> STRUGGLE = new CustomPacketPayload.Type<>(
            RestraintMod.id("struggle"));
    private static final Map<UUID, Long> LAST_STRUGGLE = new HashMap<>();

    /** 客户端按了挣扎键。没有内容：能不能挣、挣得怎样全由服务端算。 */
    public record Struggle() implements CustomPacketPayload {
        static final StreamCodec<ByteBuf, Struggle> CODEC = StreamCodec.unit(new Struggle());

        @Override
        public Type<Struggle> type() {
            return STRUGGLE;
        }
    }

    private PlayerRestraints() {
        // 只有静态入口。
    }

    /** 要在 {@link Tethers#register()} 之前登记：戴手铐的玩家对生物用东西，先在这里拦下。 */
    static void register() {
        PayloadTypeRegistry.serverboundPlay().register(STRUGGLE, Struggle.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(STRUGGLE, (payload, context) -> struggle(context.player()));
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) -> handsFree(player));
        AttackBlockCallback.EVENT.register((player, level, hand, pos, direction) -> handsFree(player));
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) ->
                !Restraints.binds(player, CuffKind.HANDS));
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> handsFree(player));
        UseItemCallback.EVENT.register((player, level, hand) -> {
            ItemStack held = player.getItemInHand(hand);
            return held.has(DataComponents.CONSUMABLE) ? InteractionResult.PASS : handsFree(player);
        });
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            // 空手对方块（开门、按按钮、拉拉杆）放行；手里拿着东西就是要放方块或拿东西对方块用，拦下。
            ItemStack held = player.getItemInHand(hand);
            if (held.isEmpty() || held.has(DataComponents.CONSUMABLE)) {
                return InteractionResult.PASS;
            }
            return handsFree(player);
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) {
                died(player);
            }
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((old, fresh, alive) -> {
            Restraints.unloaded(old);
            Restraints.loaded(fresh);
        });
        ServerPlayerEvents.LEAVE.register(player -> {
            Restraints.unloaded(player);
            LAST_STRUGGLE.remove(player.getUUID());
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> dispatcher.register(
                Commands.literal("restraint").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.literal("cuff").then(Commands.argument("target", EntityArgument.player())
                                .then(Commands.argument("kind", StringArgumentType.word())
                                        .then(Commands.argument("tier", StringArgumentType.word())
                                                .executes(PlayerRestraints::cuffCommand)))))
                        .then(Commands.literal("release").then(Commands.argument("target", EntityArgument.player())
                                .executes(PlayerRestraints::releaseCommand)))
                        .then(Commands.literal("status").then(Commands.argument("target", EntityArgument.player())
                                .executes(PlayerRestraints::statusCommand)))));
    }

    static void clear() {
        LAST_STRUGGLE.clear();
    }

    private static InteractionResult handsFree(Player player) {
        return Restraints.binds(player, CuffKind.HANDS) ? InteractionResult.FAIL : InteractionResult.PASS;
    }

    /**
     * 玩家按了一下挣扎。戴着铐、不在创造旁观、离上一下至少 interval_ticks 才挣；返回这一下的结果，
     * 没挣返回 {@link Struggles.Outcome#SKIPPED}。
     */
    public static Struggles.Outcome struggle(ServerPlayer player) {
        Restraint state = Restraints.state(player);
        if (!state.cuffed() || player.isCreative() || player.isSpectator() || !player.isAlive()) {
            return Struggles.Outcome.SKIPPED;
        }
        long now = player.level().getGameTime();
        Long last = LAST_STRUGGLE.get(player.getUUID());
        if (last != null && now - last < RestraintMod.config().struggle().intervalTicks()) {
            return Struggles.Outcome.SKIPPED;
        }
        LAST_STRUGGLE.put(player.getUUID(), now);
        return Struggles.struggle(player);
    }

    /** GameTest 用：忘掉上一下的时刻（假玩家在同一 tick 里连按时用）。 */
    static void forgetLastStruggle(ServerPlayer player) {
        LAST_STRUGGLE.remove(player.getUUID());
    }

    private static void died(ServerPlayer player) {
        // 铐和锁链掉在死的地方，重生不戴；铐的磨损不保留（掉出来的是整副新铐的物品）。
        Restraint state = Restraints.state(player);
        if (state.empty()) {
            return;
        }
        ServerLevel level = player.level();
        for (CuffKind kind : CuffKind.values()) {
            state.cuff(kind).ifPresent(cuff ->
                    player.spawnAtLocation(level, new ItemStack(RestraintItems.cuff(kind, cuff.tier()))));
        }
        if (state.tether().isPresent()) {
            player.spawnAtLocation(level, new ItemStack(Items.IRON_CHAIN));
        }
        Restraints.put(player, Restraint.NONE);
    }

    private static int cuffCommand(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer target = EntityArgument.getPlayer(context, "target");
        String kindId = StringArgumentType.getString(context, "kind").toLowerCase(Locale.ROOT);
        String tierId = StringArgumentType.getString(context, "tier").toLowerCase(Locale.ROOT);
        CuffKind kind = null;
        for (CuffKind candidate : CuffKind.values()) {
            if (candidate.id().equals(kindId)) {
                kind = candidate;
            }
        }
        if (kind == null || !CuffTier.IDS.contains(tierId)) {
            context.getSource().sendFailure(Component.literal("kind = hands|legs, tier = " + CuffTier.IDS));
            return 0;
        }
        Restraints.cuff(target, kind, RestraintMod.config().tier(tierId));
        context.getSource().sendSuccess(() -> Component.literal(describe(target)), true);
        return 1;
    }

    private static int releaseCommand(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer target = EntityArgument.getPlayer(context, "target");
        Restraints.release(target);
        context.getSource().sendSuccess(() -> Component.literal(describe(target)), true);
        return 1;
    }

    private static int statusCommand(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer target = EntityArgument.getPlayer(context, "target");
        context.getSource().sendSuccess(() -> Component.literal(describe(target)), false);
        return 1;
    }

    private static String describe(ServerPlayer target) {
        // 调试输出，不进语言文件。
        Restraint state = Restraints.state(target);
        StringBuilder text = new StringBuilder(target.getScoreboardName()).append(':');
        for (CuffKind kind : CuffKind.values()) {
            text.append(' ').append(kind.id()).append('=');
            state.cuff(kind).ifPresentOrElse(
                    cuff -> text.append(cuff.tier()).append(String.format(Locale.ROOT, "(wear %.2f)", cuff.wear())),
                    () -> text.append('-'));
        }
        text.append(" tether=").append(state.tether().isPresent() ? "yes" : "-");
        return text.toString();
    }
}
