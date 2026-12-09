package dev.kizuna.meridian.restraint;

import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 四副铐（锁链、加固各一对手脚）和拴桩的物品身份，以及本附属的创造栏页。 */
public final class RestraintItems {
    public static final Identifier TAB = RestraintMod.id("restraint");
    public static final String TETHER_POST = "tether_post";
    private static final int CUFF_STACK_SIZE = 16;
    private static final float POST_STRENGTH = 2.0F;
    private static final Map<String, CuffItem> CUFFS = new LinkedHashMap<>();
    private static final List<Item> ORDER = new ArrayList<>();
    private static Block tetherPost;

    private RestraintItems() {
        // 只通过模组初始化注册。
    }

    static void register() {
        for (String tier : List.of(CuffTier.CHAIN, CuffTier.REINFORCED)) {
            for (CuffKind kind : CuffKind.values()) {
                registerCuff(kind, tier);
            }
        }
        registerPost();
        CreativeModeTab tab = FabricCreativeModeTab.builder()
                .title(Component.translatable("itemGroup.meridian_restraint.restraint"))
                .icon(() -> new ItemStack(cuff(CuffKind.HANDS, CuffTier.CHAIN)))
                .displayItems((context, output) -> ORDER.forEach(output::accept))
                .build();
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, TAB, tab);
    }

    public static String cuffId(CuffKind kind, String tier) {
        if (kind == CuffKind.HANDS) {
            return tier + "_handcuffs";
        }
        return tier + "_shackles";
    }

    public static CuffItem cuff(CuffKind kind, String tier) {
        CuffItem item = CUFFS.get(cuffId(kind, tier));
        if (item == null) {
            throw new IllegalArgumentException("没有这副铐：" + kind + " " + tier);
        }
        return item;
    }

    public static Block tetherPost() {
        return tetherPost;
    }

    private static void registerCuff(CuffKind kind, String tier) {
        String id = cuffId(kind, tier);
        Identifier key = RestraintMod.id(id);
        Item.Properties properties = new Item.Properties().setId(ResourceKey.create(Registries.ITEM, key))
                .stacksTo(CUFF_STACK_SIZE);
        CuffItem item = Registry.register(BuiltInRegistries.ITEM, key, new CuffItem(kind, tier, properties));
        CUFFS.put(id, item);
        ORDER.add(item);
    }

    private static void registerPost() {
        Identifier key = RestraintMod.id(TETHER_POST);
        BlockBehaviour.Properties blockProperties = BlockBehaviour.Properties.of()
                .setId(ResourceKey.create(Registries.BLOCK, key))
                .mapColor(MapColor.WOOD)
                .strength(POST_STRENGTH)
                .sound(SoundType.WOOD)
                .noOcclusion();
        tetherPost = Registry.register(BuiltInRegistries.BLOCK, key, new TetherPostBlock(blockProperties));
        Item.Properties itemProperties = new Item.Properties().setId(ResourceKey.create(Registries.ITEM, key))
                .useBlockDescriptionPrefix();
        Item item = Registry.register(BuiltInRegistries.ITEM, key, new BlockItem(tetherPost, itemProperties));
        ORDER.add(item);
    }
}
