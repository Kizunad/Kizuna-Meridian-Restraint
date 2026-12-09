package dev.kizuna.meridian.restraint;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** 拴桩：一根立在地上的木桩，顶上箍一圈铁环。只是拴点，本身没有别的行为。 */
public final class TetherPostBlock extends Block {
    public static final MapCodec<TetherPostBlock> CODEC = simpleCodec(TetherPostBlock::new);
    private static final VoxelShape SHAPE = Block.box(5, 0, 5, 11, 16, 11);

    public TetherPostBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends Block> codec() {
        return CODEC;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }
}
