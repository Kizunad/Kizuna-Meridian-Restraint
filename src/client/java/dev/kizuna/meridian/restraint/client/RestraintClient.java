package dev.kizuna.meridian.restraint.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.kizuna.meridian.restraint.PlayerRestraints;
import dev.kizuna.meridian.restraint.RestraintMod;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import org.lwjgl.glfw.GLFW;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.kizuna.meridian.restraint.Restraint;
import dev.kizuna.meridian.restraint.Restraints;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;

/**
 * 画锁链：拴着的从生物腰间连到拴点（或牵着它的人手上），手铐在胸前横一小段，脚铐在脚踝横一小段。
 * 用原版铁链方块的贴图画两片十字交叉的面，和原版铁链方块同一画法；拴的长链按距离分段，中间往下垂一点。
 * 状态来自服务端同步的实体附件，客户端不判断任何规则。
 */
public final class RestraintClient implements ClientModInitializer {
    private static final Identifier CHAIN_TEXTURE = Identifier.withDefaultNamespace("textures/block/iron_chain.png");
    private static final float CHAIN_HALF_WIDTH = 0.09F;
    private static final float CUFF_HALF_WIDTH = 0.06F;
    /** 铁链贴图里两列链环：u 0–3 和 3–6（共 16 格宽）。 */
    private static final float FIRST_U0 = 0F;
    private static final float FIRST_U1 = 3F / 16F;
    private static final float SECOND_U1 = 6F / 16F;
    /** 一格贴图竖向铺多长（方块）。 */
    private static final float TEXTURE_LENGTH = 1.0F;
    private static final double SEGMENT_LENGTH = 0.5;
    private static final double SAG_PER_BLOCK = 0.08;
    private static final double WAIST_HEIGHT = 0.55;
    private static final double WRIST_HEIGHT = 0.5;
    private static final double ANKLE_HEIGHT = 0.08;
    private static final double CUFF_FORWARD = 0.3;
    private static final double CUFF_SPAN = 0.22;
    private static final double LEADER_HAND_HEIGHT = 0.6;
    private static final double ANCHOR_HEIGHT = 0.75;
    private static final int MAX_SEGMENTS = 64;
    private static final int HINT_INTERVAL_TICKS = 60;
    private static KeyMapping struggleKey;

    @Override
    public void onInitializeClient() {
        LevelRenderEvents.COLLECT_SUBMITS.register(RestraintClient::render);
        // 挣扎键归在「拘押」一类，默认 X，可改（待定 C 按推荐）。
        KeyMapping.Category category = KeyMapping.Category.register(RestraintMod.id("restraint"));
        struggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.meridian_restraint.struggle",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_X, category));
        ClientTickEvents.END_CLIENT_TICK.register(RestraintClient::tick);
    }

    /** 挣扎键（客户端测试按它）。 */
    public static KeyMapping struggleKey() {
        return struggleKey;
    }

    private static void tick(Minecraft client) {
        // 戴着铐：每按一下发一个挣扎包（限速在服务端），隔一会儿在动作栏提示一次怎么挣。
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        boolean bound = Restraints.state(player).cuffed() && !player.isCreative() && !player.isSpectator();
        while (struggleKey.consumeClick()) {
            if (bound) {
                ClientPlayNetworking.send(new PlayerRestraints.Struggle());
            }
        }
        if (bound && player.tickCount % HINT_INTERVAL_TICKS == 0) {
            player.sendOverlayMessage(Component.translatable("message.meridian_restraint.bound_hint",
                    struggleKey.getTranslatedKeyMessage()));
        }
    }

    private static void render(LevelRenderContext context) {
        // 26.2 先收集再统一绘制：只提交几何，坐标相对相机。
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return;
        }
        float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        Vec3 camera = context.levelState().cameraRenderState.pos;
        PoseStack matrices = context.poseStack();
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity mob) || !mob.hasAttached(Restraints.STATE)) {
                continue;
            }
            Restraint state = Restraints.state(mob);
            Vec3 position = mob.getPosition(partial);
            float yaw = Mth.lerp(partial, mob.yBodyRotO, mob.yBodyRot) * Mth.DEG_TO_RAD;
            Vec3 forward = new Vec3(-Mth.sin(yaw), 0, Mth.cos(yaw));
            Vec3 side = new Vec3(forward.z, 0, -forward.x);
            double height = mob.getBbHeight();
            if (state.hands().isPresent()) {
                Vec3 center = position.add(0, height * WRIST_HEIGHT, 0).add(forward.scale(CUFF_FORWARD));
                submit(context, matrices, camera, level, center.add(side.scale(-CUFF_SPAN)),
                        center.add(side.scale(CUFF_SPAN)), CUFF_HALF_WIDTH, false);
            }
            if (state.legs().isPresent()) {
                Vec3 center = position.add(0, height * ANKLE_HEIGHT, 0);
                submit(context, matrices, camera, level, center.add(side.scale(-CUFF_SPAN)),
                        center.add(side.scale(CUFF_SPAN)), CUFF_HALF_WIDTH, false);
            }
            Optional<Vec3> holder = state.tether().flatMap(tether -> holder(level, tether, partial));
            if (holder.isPresent()) {
                Vec3 waist = position.add(0, height * WAIST_HEIGHT, 0);
                submit(context, matrices, camera, level, waist, holder.get(), CHAIN_HALF_WIDTH, true);
            }
        }
    }

    private static Optional<Vec3> holder(ClientLevel level, Restraint.Tether tether, float partial) {
        if (tether.anchor().isPresent()) {
            return Optional.of(Vec3.atBottomCenterOf(tether.anchor().get()).add(0, ANCHOR_HEIGHT, 0));
        }
        Player leader = level.getPlayerByUUID(tether.leader().orElseThrow());
        if (leader == null) {
            return Optional.empty();
        }
        return Optional.of(leader.getPosition(partial).add(0, leader.getBbHeight() * LEADER_HAND_HEIGHT, 0));
    }

    private static void submit(LevelRenderContext context, PoseStack matrices, Vec3 camera, ClientLevel level,
                               Vec3 from, Vec3 to, float halfWidth, boolean sag) {
        int light = LightCoordsUtil.getLightCoords(level, BlockPos.containing(from.add(to).scale(0.5)));
        matrices.pushPose();
        matrices.translate(from.x - camera.x, from.y - camera.y, from.z - camera.z);
        Vec3 span = to.subtract(from);
        context.submitNodeCollector().submitCustomGeometry(matrices, RenderTypes.entityCutout(CHAIN_TEXTURE),
                (pose, buffer) -> chain(pose, buffer, span, halfWidth, sag, light));
        matrices.popPose();
    }

    private static void chain(PoseStack.Pose pose, VertexConsumer buffer, Vec3 span, float halfWidth, boolean sag,
                              int light) {
        // 按长度分段，每段画两片互相垂直、都沿链方向的面；长链中点按跨度往下垂。
        double length = span.length();
        if (length < 1.0e-3) {
            return;
        }
        int segments = Mth.clamp((int) Math.ceil(length / SEGMENT_LENGTH), 1, MAX_SEGMENTS);
        double drop = 0;
        if (sag) {
            drop = Math.min(length, Math.sqrt(span.x * span.x + span.z * span.z)) * SAG_PER_BLOCK;
        }
        Vec3 axis = span.normalize();
        Vec3 across = axis.cross(new Vec3(0, 1, 0));
        if (across.lengthSqr() < 1.0e-6) {
            across = new Vec3(1, 0, 0);
        }
        across = across.normalize();
        Vec3 up = across.cross(axis).normalize();
        for (int index = 0; index < segments; index++) {
            double t0 = (double) index / segments;
            double t1 = (double) (index + 1) / segments;
            Vec3 start = point(span, t0, drop);
            Vec3 end = point(span, t1, drop);
            // 每段从贴图顶端起铺，段长不到一格，不依赖贴图重复采样。
            float v0 = 0F;
            float v1 = (float) ((t1 - t0) * length / TEXTURE_LENGTH);
            quad(pose, buffer, start, end, across.scale(halfWidth), up, FIRST_U0, FIRST_U1, v0, v1, light);
            quad(pose, buffer, start, end, up.scale(halfWidth), across, FIRST_U1, SECOND_U1, v0, v1, light);
        }
    }

    private static Vec3 point(Vec3 span, double t, double drop) {
        // 抛物线下垂：两端为零，中点最低。
        double sagAt = 4 * drop * t * (1 - t);
        return span.scale(t).subtract(0, sagAt, 0);
    }

    private static void quad(PoseStack.Pose pose, VertexConsumer buffer, Vec3 start, Vec3 end, Vec3 offset,
                             Vec3 normal, float u0, float u1, float v0, float v1, int light) {
        // 双面：正反各画一遍，免得从背面看不见。
        vertex(pose, buffer, start.subtract(offset), u0, v0, normal, light);
        vertex(pose, buffer, start.add(offset), u1, v0, normal, light);
        vertex(pose, buffer, end.add(offset), u1, v1, normal, light);
        vertex(pose, buffer, end.subtract(offset), u0, v1, normal, light);
        Vec3 back = normal.scale(-1);
        vertex(pose, buffer, end.subtract(offset), u0, v1, back, light);
        vertex(pose, buffer, end.add(offset), u1, v1, back, light);
        vertex(pose, buffer, start.add(offset), u1, v0, back, light);
        vertex(pose, buffer, start.subtract(offset), u0, v0, back, light);
    }

    private static void vertex(PoseStack.Pose pose, VertexConsumer buffer, Vec3 at, float u, float v, Vec3 normal,
                               int light) {
        buffer.addVertex(pose, (float) at.x, (float) at.y, (float) at.z)
                .setColor(1F, 1F, 1F, 1F)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light)
                .setNormal(pose, (float) normal.x, (float) normal.y, (float) normal.z);
    }
}
