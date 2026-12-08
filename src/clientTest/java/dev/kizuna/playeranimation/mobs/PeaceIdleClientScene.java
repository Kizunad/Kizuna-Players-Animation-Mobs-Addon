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
 * 生人平和待机实拍：关了 AI 的剧本村民和流浪商人并排站着（都是村民骨架；玩家骨架靠剧情仓的专属皮肤，本仓装配里没有），
 * 由服务端 {@link MobIdlePoses} 自己排段：垂手站 → 进各自的平和姿态 → 说话手势 → 挨打抬拳 → 脱战放拳回垂手站。
 * 测试只打标签、打一下，不直接播剪辑；每两 tick 存一帧，跑完由宿主拼成 mp4，并核对两人播过的剪辑。
 */
final class PeaceIdleClientScene {
    // 没活计的演员先垂手站 3 s 再进自己的姿态；姿态里摆一阵再说话，说完摆一阵再挨打，挨打后 6 s 内放拳回垂手站。
    private static final int GESTURE_AT = 200;
    private static final int HIT_AT = 320;
    private static final int END_AT = 470;
    private static final int FRAME_EVERY = 2;
    private static final int TIMEOUT_TICKS = END_AT + 200;
    private static final float HIT = 1;
    private static final double SPACING = 0.75;
    private static final List<String> ROBED = List.of("calm_hands_down_robed", "calm_akimbo_enter_robed",
            "calm_akimbo_robed", "gesture_talk_wave_robed", "calm_guard_up_robed", "calm_guard_down_robed");
    private static final List<String> TRADER = List.of("calm_hands_down_robed", "calm_hands_behind_enter_robed",
            "calm_hands_behind_robed", "gesture_talk_raise_robed", "calm_guard_up_robed", "calm_guard_down_robed");

    private final CompletableFuture<int[]> spawned = new CompletableFuture<>();
    private final Set<String> robedSeen = ConcurrentHashMap.newKeySet();
    private final Set<String> traderSeen = ConcurrentHashMap.newKeySet();
    private final List<String> timeline = new ArrayList<>();
    private LivingEntity villager;
    private LivingEntity trader;
    private volatile int serverTicks = -1;
    private volatile boolean stopped;
    private int clientTicks;
    private int frames;
    private boolean done;

    PeaceIdleClientScene(Minecraft client, Vec3 position) {
        // 先清掉卫道士场景留下的人和傀儡，再请两个演员；排段全交给服务端。
        MinecraftServer server = client.getSingleplayerServer();
        ServerTickEvents.END_SERVER_TICK.register(this::observe);
        server.execute(() -> spawn(server, position));
    }

    private void spawn(MinecraftServer server, Vec3 position) {
        try {
            MobTechniqueClientScene.cleanWorld(server);
            var world = server.overworld();
            villager = actor(EntityTypes.VILLAGER.create(world, EntitySpawnReason.COMMAND), world,
                    position.add(SPACING, 0, 0));
            villager.addTag(MobIdlePoses.CALM_PREFIX + "akimbo");
            trader = actor(EntityTypes.WANDERING_TRADER.create(world, EntitySpawnReason.COMMAND), world,
                    position.add(-SPACING, 0, 0));
            trader.addTag(MobIdlePoses.CALM_PREFIX + "hands_behind");
            serverTicks = 0;
            spawned.complete(new int[]{villager.getId(), trader.getId()});
        } catch (RuntimeException failure) {
            spawned.completeExceptionally(failure);
        }
    }

    private static LivingEntity actor(Mob mob, ServerLevel world, Vec3 at) {
        // 和剧情仓请人一样：关 AI，面朝镜头那一侧。
        mob.snapTo(at.x, at.y, at.z, 0, 0);
        mob.setYHeadRot(0);
        mob.setYBodyRot(0);
        mob.setNoAi(true /* noAi */);
        world.addFreshEntity(mob);
        return mob;
    }

    private void observe(MinecraftServer server) {
        // 只打标签、打一下；在播什么从服务端同步请求里读。
        if (stopped || serverTicks < 0) {
            return;
        }
        int tick = serverTicks++;
        if (tick == GESTURE_AT) {
            villager.addTag(MobIdlePoses.GESTURE_PREFIX + "talk_wave");
            trader.addTag(MobIdlePoses.GESTURE_PREFIX + "talk_raise");
        }
        if (tick == HIT_AT) {
            var world = server.overworld();
            villager.hurtServer(world, world.damageSources().generic(), HIT);
            trader.hurtServer(world, world.damageSources().generic(), HIT);
        }
        record(tick, "villager", villager, robedSeen);
        record(tick, "trader", trader, traderSeen);
        if (tick >= END_AT) {
            stopped = true;
        }
    }

    private void record(int tick, String who, LivingEntity entity, Set<String> seen) {
        for (var request : MobAnimationServer.snapshot(entity)) {
            if (request.hasPlay() && seen.add(request.getPlay().getAnimationId())) {
                synchronized (timeline) {
                    timeline.add(tick + " " + who + " " + request.getPlay().getAnimationId());
                }
            }
        }
    }

    /** 这一 tick 要不要取一帧。 */
    boolean ready(Minecraft client) {
        if (++clientTicks > TIMEOUT_TICKS) {
            throw new IllegalStateException("平和待机实拍超时：服务端 tick " + serverTicks);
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

    /** 存一帧；拍完返回 true。 */
    boolean capture(NativeImage image, Path screens) throws Exception {
        image.writeToFile(screens.resolve(String.format("peace_idle-%04d.png", frames++)));
        done = stopped;
        return done;
    }

    /** 两人都按顺序走过了该走的段，返回 null；否则返回缺了什么。 */
    String failure() {
        var missing = new LinkedHashSet<String>();
        ROBED.stream().filter(id -> !robedSeen.contains(id)).forEach(missing::add);
        TRADER.stream().filter(id -> !traderSeen.contains(id)).forEach(missing::add);
        if (missing.isEmpty()) {
            return null;
        }
        synchronized (timeline) {
            return "平和待机实拍缺段 " + missing + "；播过 " + timeline;
        }
    }

    String timeline() {
        synchronized (timeline) {
            return String.join("; ", timeline);
        }
    }
}
