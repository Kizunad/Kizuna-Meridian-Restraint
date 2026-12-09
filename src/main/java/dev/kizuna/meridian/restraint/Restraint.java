package dev.kizuna.meridian.restraint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

import java.util.Optional;
import java.util.UUID;

/**
 * 一只生物身上的囚禁状态，挂在实体上随实体存档、同步给看得见它的客户端（客户端只画锁链）。
 * 手铐、脚铐各至多一副；拴只在戴着铐时存在，要么拴在方块上，要么被某个玩家牵着。
 */
public record Restraint(Optional<Cuff> hands, Optional<Cuff> legs, Optional<Tether> tether) {
    public static final Restraint NONE = new Restraint(Optional.empty(), Optional.empty(), Optional.empty());

    /** 一副铐：哪一档，磨损到多少（0 到 1，满 1 挣开）。 */
    public record Cuff(String tier, double wear) {
        public static final Codec<Cuff> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.fieldOf("tier").forGetter(Cuff::tier),
                Codec.DOUBLE.fieldOf("wear").forGetter(Cuff::wear)
        ).apply(instance, Cuff::new));

        public Cuff worn(double added) {
            return new Cuff(tier, Math.min(1, wear + added));
        }
    }

    /**
     * 拴：拴在 {@code anchor} 方块上，或被 {@code leader} 玩家牵着，二者恰有其一。
     *
     * @param radius 活动半径（格）
     */
    public record Tether(Optional<BlockPos> anchor, Optional<UUID> leader, int radius) {
        public static final Codec<Tether> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.optionalFieldOf("anchor").forGetter(Tether::anchor),
                UUIDUtil.CODEC.optionalFieldOf("leader").forGetter(Tether::leader),
                Codec.INT.fieldOf("radius").forGetter(Tether::radius)
        ).apply(instance, Tether::new));

        public Tether {
            if (anchor.isPresent() == leader.isPresent()) {
                throw new IllegalArgumentException("拴要么在方块上，要么被人牵着");
            }
        }

        public static Tether anchored(BlockPos anchor, int radius) {
            return new Tether(Optional.of(anchor.immutable()), Optional.empty(), radius);
        }

        public static Tether led(UUID leader, int radius) {
            return new Tether(Optional.empty(), Optional.of(leader), radius);
        }
    }

    public static final Codec<Restraint> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Cuff.CODEC.optionalFieldOf("hands").forGetter(Restraint::hands),
            Cuff.CODEC.optionalFieldOf("legs").forGetter(Restraint::legs),
            Tether.CODEC.optionalFieldOf("tether").forGetter(Restraint::tether)
    ).apply(instance, Restraint::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, Restraint> STREAM_CODEC =
            ByteBufCodecs.fromCodecWithRegistries(CODEC);

    public Optional<Cuff> cuff(CuffKind kind) {
        if (kind == CuffKind.HANDS) {
            return hands;
        }
        return legs;
    }

    public Restraint withCuff(CuffKind kind, Optional<Cuff> cuff) {
        // 两副铐都没了，拴也跟着松开（锁链是扣在铐上的）。
        Optional<Cuff> newHands = kind == CuffKind.HANDS ? cuff : hands;
        Optional<Cuff> newLegs = kind == CuffKind.LEGS ? cuff : legs;
        Optional<Tether> newTether = tether;
        if (newHands.isEmpty() && newLegs.isEmpty()) {
            newTether = Optional.empty();
        }
        return new Restraint(newHands, newLegs, newTether);
    }

    public Restraint withTether(Optional<Tether> value) {
        return new Restraint(hands, legs, value);
    }

    public boolean cuffed() {
        return hands.isPresent() || legs.isPresent();
    }

    public boolean empty() {
        return !cuffed() && tether.isEmpty();
    }
}
