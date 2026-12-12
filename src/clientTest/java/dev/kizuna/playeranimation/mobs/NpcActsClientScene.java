package dev.kizuna.playeranimation.mobs;

import com.mojang.blaze3d.platform.NativeImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

/**
 * 剧情、拳师专属手势实拍（12-12 缺剪辑普查里没人认领的五段）：关了 AI 的掠夺者和村民并排站着，
 * 掠夺者按 Story 拦路那一刻打 {@code road_scout_block}、{@code baleful_stray_knuckle}，村民按 Villager-Fist 拳师买卖
 * 打 {@code fist_master_greet}、{@code fist_master_hand_outer}、{@code fist_master_pass_inner}。测试只打标签，播哪段由
 * {@link MobIdlePoses} 按骨架挑（两人都是村民骨架，播 {@code _robed}）。整套打两轮：第一轮四分之三正面，第二轮侧面。
 * 每两 tick 存一帧，跑完核对五段都播过。
 */
final class NpcActsClientScene {
    private static final int ROUND = 330;
    private static final int[] PILLAGER_AT = {40, 150};
    private static final String[] PILLAGER = {"road_scout_block", "baleful_stray_knuckle"};
    private static final int[] VILLAGER_AT = {40, 120, 215};
    private static final String[] VILLAGER = {"fist_master_greet", "fist_master_hand_outer", "fist_master_pass_inner"};
    private static final int END_AT = ROUND * 2;
    private static final int FRAME_EVERY = 2;
    private static final int TIMEOUT_TICKS = END_AT + 200;
    private static final double SPACING = 0.75;
    private static final List<String> EXPECTED = List.of("gesture_road_scout_block_robed",
            "gesture_baleful_stray_knuckle_robed", "gesture_fist_master_greet_robed",
            "gesture_fist_master_hand_outer_robed", "gesture_fist_master_pass_inner_robed");

    private final CompletableFuture<int[]> spawned = new CompletableFuture<>();
    private final Set<String> seen = ConcurrentHashMap.newKeySet();
    private final List<String> timeline = new ArrayList<>();
    private final String[] playing = new String[2];
    private LivingEntity pillager;
    private LivingEntity villager;
    private volatile int serverTicks = -1;
    private volatile boolean stopped;
    private int clientTicks;
    private int frames;

    NpcActsClientScene(Minecraft client, Vec3 position) {
        MinecraftServer server = client.getSingleplayerServer();
        ServerTickEvents.END_SERVER_TICK.register(this::observe);
        server.execute(() -> spawn(server, position));
    }

    private void spawn(MinecraftServer server, Vec3 position) {
        try {
            MobTechniqueClientScene.cleanWorld(server);
            var world = server.overworld();
            pillager = actor(EntityTypes.PILLAGER.create(world, EntitySpawnReason.COMMAND), world,
                    position.add(SPACING, 0, 0));
            villager = actor(EntityTypes.VILLAGER.create(world, EntitySpawnReason.COMMAND), world,
                    position.add(-SPACING, 0, 0));
            serverTicks = 0;
            spawned.complete(new int[]{pillager.getId(), villager.getId()});
        } catch (RuntimeException failure) {
            spawned.completeExceptionally(failure);
        }
    }

    private static LivingEntity actor(Mob mob, ServerLevel world, Vec3 at) {
        // 关 AI、面朝南；掠夺者空手（拦路头目到场时用的是拳）。
        mob.snapTo(at.x, at.y, at.z, 0, 0);
        mob.setYHeadRot(0);
        mob.setYBodyRot(0);
        mob.setNoAi(true /* noAi */);
        world.addFreshEntity(mob);
        return mob;
    }

    private void observe(MinecraftServer server) {
        if (stopped || serverTicks < 0) {
            return;
        }
        int tick = serverTicks++;
        int inRound = tick % ROUND;
        for (int i = 0; i < PILLAGER_AT.length; i++) {
            if (inRound == PILLAGER_AT[i]) {
                pillager.addTag(MobIdlePoses.GESTURE_PREFIX + PILLAGER[i]);
            }
        }
        for (int i = 0; i < VILLAGER_AT.length; i++) {
            if (inRound == VILLAGER_AT[i]) {
                villager.addTag(MobIdlePoses.GESTURE_PREFIX + VILLAGER[i]);
            }
        }
        record(tick, 0, "pillager", pillager);
        record(tick, 1, "villager", villager);
        if (tick >= END_AT) {
            stopped = true;
        }
    }

    private void record(int tick, int slot, String who, LivingEntity entity) {
        for (var request : MobAnimationServer.snapshot(entity)) {
            if (request.hasPlay()) {
                String id = request.getPlay().getAnimationId();
                seen.add(id);
                if (!id.equals(playing[slot])) {
                    playing[slot] = id;
                    synchronized (timeline) {
                        timeline.add(tick + " " + who + " " + id);
                    }
                }
            }
        }
    }

    /** 第二轮换侧面机位。 */
    boolean side() {
        return serverTicks >= ROUND;
    }

    boolean ready(Minecraft client) {
        if (++clientTicks > TIMEOUT_TICKS * 3) {
            throw new IllegalStateException("专属手势实拍超时：服务端 tick " + serverTicks);
        }
        if (!spawned.isDone() || serverTicks < 0) {
            return false;
        }
        int[] ids = spawned.join();
        if (client.level.getEntity(ids[0]) == null || client.level.getEntity(ids[1]) == null) {
            return false;
        }
        return clientTicks % FRAME_EVERY == 0;
    }

    /** 存一帧（文件名带服务端 tick，拼片时按它对时间）；拍完返回 true。 */
    boolean capture(NativeImage image, Path screens) throws Exception {
        image.writeToFile(screens.resolve(String.format("npc_acts-%04d-t%04d.png", frames++, serverTicks)));
        return stopped;
    }

    String failure() {
        var missing = new LinkedHashSet<String>();
        EXPECTED.stream().filter(id -> !seen.contains(id)).forEach(missing::add);
        if (missing.isEmpty()) {
            return null;
        }
        synchronized (timeline) {
            return "专属手势实拍缺段 " + missing + "；播过 " + timeline;
        }
    }

    String timeline() {
        synchronized (timeline) {
            return String.join("\n", timeline);
        }
    }
}
