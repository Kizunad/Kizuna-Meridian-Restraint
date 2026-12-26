package dev.kizuna.meridian.restraint;

import dev.kizuna.meridian.sounds.MeridianSounds;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

import java.util.function.Consumer;

/** 一副手铐或脚铐。对着生物或别的玩家用：铐得上就扣一件、挂上状态；铐不上在动作栏说为什么。 */
public final class CuffItem extends Item {
    private static final float SOUND_VOLUME = 1.0F;
    private static final float SOUND_PITCH = 1.0F;
    private final CuffKind kind;
    private final String tierId;

    public CuffItem(CuffKind kind, String tierId, Properties properties) {
        super(properties);
        this.kind = kind;
        this.tierId = tierId;
    }

    public CuffKind kind() {
        return kind;
    }

    public String tierId() {
        return tierId;
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target,
                                                  InteractionHand hand) {
        LivingEntity mob = target;
        if (mob == player) {
            return InteractionResult.PASS;
        }
        if (!(player.level() instanceof ServerLevel level)) {
            return InteractionResult.SUCCESS;
        }
        var verdict = CuffingRules.judge(player, mob, kind);
        if (verdict != CuffingRules.Verdict.ALLOWED) {
            String reason = verdict.name().toLowerCase(java.util.Locale.ROOT);
            player.sendOverlayMessage(Component.translatable("message.meridian_restraint.refused." + reason));
            return InteractionResult.FAIL;
        }
        Restraints.cuff(mob, kind, RestraintMod.config().tier(tierId));
        stack.consume(1, player);
        // 铐圈合上那一声咔嗒。
        level.playSound(null, mob.getX(), mob.getY(), mob.getZ(), MeridianSounds.get("restraint.shackle.close"),
                SoundSource.NEUTRAL, SOUND_VOLUME, SOUND_PITCH);
        if (player instanceof ServerPlayer applier) {
            RestraintAnimations.applied(applier);
        }
        return InteractionResult.SUCCESS_SERVER;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay display,
                                Consumer<Component> tooltip, TooltipFlag flag) {
        tooltip.accept(Component.translatable(getDescriptionId() + ".description").withStyle(ChatFormatting.GRAY));
    }
}
