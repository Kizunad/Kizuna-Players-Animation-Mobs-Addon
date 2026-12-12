package dev.kizuna.playeranimation.mobs;

import com.google.protobuf.MessageLite;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationRequest;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Play;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Stop;
import dev.kizuna.playeranimation.server.ServerPlayerAnimations;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/** 服务端按追踪关系同步任意 LivingEntity 的 PA 动画。 */
public final class MobAnimationServer implements ModInitializer {
    private static final float FULL_RATE = 1;
    private static final MobAnimationSyncState STATE = new MobAnimationSyncState();
    private static final Set<TrackingPair> PENDING = new HashSet<>();
    private record TrackingPair(UUID target, UUID viewer) { }
    private enum LoopMode { RESOURCE, ONCE, REPEAT }

    @Override
    public void onInitialize() {
        MobAnimationPackets.register();
        EntityTrackingEvents.START_TRACKING.register((entity, viewer) -> {
            if (entity instanceof LivingEntity living) {
                PENDING.add(new TrackingPair(living.getUUID(), viewer.getUUID()));
            }
        });
        EntityTrackingEvents.STOP_TRACKING.register((entity, viewer) ->
                PENDING.remove(new TrackingPair(entity.getUUID(), viewer.getUUID())));
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, world) -> {
            if (entity instanceof LivingEntity living) {
                clearEntity(living.getUUID());
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> server.execute(() -> {
            UUID viewer = handler.player.getUUID();
            PENDING.removeIf(pair -> pair.viewer().equals(viewer));
        }));
        ServerTickEvents.END_SERVER_TICK.register(MobAnimationServer::tick);
        MobIdlePoses.register();
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            STATE.clear();
            PENDING.clear();
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> registerCommands(dispatcher));
    }

    public static String play(LivingEntity entity, String animation) {
        // 默认动作按世界当前 tick 开始。
        return playFrom(entity, animation, entity.level().getGameTime());
    }

    public static String playFrom(LivingEntity entity, String animation, long startTick) {
        // 功法重试及迟到效果保留原始起点，不把已过去的动作重新播一遍。
        return play(entity, animation, LoopMode.RESOURCE, startTick, FULL_RATE);
    }

    public static String playFrom(LivingEntity entity, String animation, long startTick, float rate) {
        // 功法按身体节奏放慢时间轴时，动作用同一个倍率放慢；倍率只能在 (0,1]，和玩家那边的 PA 接口一致。
        if (!Float.isFinite(rate) || rate <= 0 || rate > FULL_RATE) {
            throw new IllegalArgumentException("播放倍率必须在 (0,1]");
        }
        return play(entity, animation, LoopMode.RESOURCE, startTick, rate);
    }

    public static String repeat(LivingEntity entity, String animation) {
        // 持续交互按资源时长循环，由交互结束显式停止。
        return play(entity, animation, LoopMode.REPEAT, entity.level().getGameTime(), FULL_RATE);
    }

    /**
     * 在一条接力道上播：同一实体、同一条道上一次只有一段，新的一段从上一段当时的姿势接过去，不用另外停上一段。
     * 一次性剪辑播完停在末帧等下一段或 {@link #stop}，客户端最多等 2 秒，再没人接就淡回自动层。先播后停的写法两段各自淡入淡出，中间会透出底下的自动层，看着像抽了一下。
     */
    public static String playInLane(LivingEntity entity, String animation, String lane) {
        if (lane == null || lane.isBlank()) {
            throw new IllegalArgumentException("接力道要有名字");
        }
        return play(entity, animation, LoopMode.RESOURCE, entity.level().getGameTime(), FULL_RATE, lane);
    }

    /**
     * PA 内置动画索引里有没有这段动画。客户端加载的是同一份索引，索引里没有的发过去只会回 ANIMATION_NOT_FOUND。
     * 按目录表现起播的宿主先问一句：资源还没交付的动作不发请求，交付进索引后自动开始播。
     */
    public static boolean hasAnimation(String animation) {
        return DeliveredAnimations.IDS.contains(animation);
    }

    private static final class DeliveredAnimations {
        // 索引打在 PA 的 JAR 里，运行期不变，第一次用到时读一次。
        static final Set<String> IDS = Set.copyOf(ServerPlayerAnimations.animationIds());
    }

    public static List<EntityAnimationRequest> snapshot(LivingEntity entity) {
        // 返回不可变的原始同步请求，诊断与宿主验证不会修改活动播放。
        requireServerThread(entity);
        return STATE.snapshot(entity.getUUID());
    }

    private static String play(LivingEntity entity, String animation, LoopMode loopMode) {
        // 命令路径以当前世界时间起播。
        return play(entity, animation, loopMode, entity.level().getGameTime(), FULL_RATE);
    }

    private static String play(LivingEntity entity, String animation, LoopMode loopMode, long startTick,
                               float rate) {
        return play(entity, animation, loopMode, startTick, rate, null /* lane */);
    }

    private static String play(LivingEntity entity, String animation, LoopMode loopMode, long startTick,
                               float rate, String lane) {
        // 先验证再登记，非法起点不能改变追踪补发状态。
        requireServerThread(entity);
        animation = MobClipSubstitutes.resolve(entity.getType(), animation);
        validateAnimation(animation);
        if (startTick < 0 || startTick > entity.level().getGameTime()) {
            throw new IllegalArgumentException("起播 tick 必须位于当前世界时间以内");
        }
        String requestId = UUID.randomUUID().toString();
        Play.Builder play = Play.newBuilder()
                .setEntityId(entity.getId())
                .setAnimationId(animation)
                .setStartTick(startTick);
        if (rate < FULL_RATE) {
            // 原速不带这个字段，和加字段以前发出的请求完全相同。
            play.setPlaybackRate(rate);
        }
        if (loopMode == LoopMode.REPEAT) {
            play.setLoop(true /* loop */);
        } else if (loopMode == LoopMode.ONCE) {
            play.setLoop(false /* loop */);
        }
        if (lane != null) {
            play.setLane(lane);
        }
        Play operation = play.build();
        EntityAnimationRequest request = EntityAnimationRequest.newBuilder()
                .setRequestId(requestId)
                .setPlay(operation)
                .build();
        checkSize(request);
        List<String> replaced = STATE.play(entity.getUUID(), request);
        broadcast(entity, MobAnimationPackets.PLAY, request);
        for (String earlier : replaced) {
            // 不认识接力道的旧客户端要靠停止才收上一段，不然姿势会一直叠着；认识的已经接过去了，这条对它不起作用。
            sendStop(entity, earlier);
        }
        return requestId;
    }

    public static String stopAll(LivingEntity entity) {
        return stop(entity, null);
    }

    public static String stop(LivingEntity entity, String animation) {
        requireServerThread(entity);
        if (animation != null) {
            // 播放时换过的剪辑，停止时也按同一张表换，宿主不用知道。
            animation = MobClipSubstitutes.resolve(entity.getType(), animation);
            validateAnimation(animation);
        }
        STATE.stop(entity.getUUID(), animation);
        return sendStop(entity, animation);
    }

    private static String sendStop(LivingEntity entity, String animation) {
        String requestId = UUID.randomUUID().toString();
        Stop.Builder stop = Stop.newBuilder().setEntityId(entity.getId());
        if (animation == null) {
            stop.setAll(true /* all */);
        } else {
            stop.setAnimationId(animation);
        }
        Stop operation = stop.build();
        EntityAnimationRequest request = EntityAnimationRequest.newBuilder()
                .setRequestId(requestId)
                .setStop(operation)
                .build();
        checkSize(request);
        broadcast(entity, MobAnimationPackets.STOP, request);
        return requestId;
    }

    private static void tick(MinecraftServer server) {
        for (TrackingPair pair : Set.copyOf(PENDING)) {
            LivingEntity target = findEntity(server, pair.target());
            ServerPlayer viewer = server.getPlayerList().getPlayer(pair.viewer());
            if (target == null || viewer == null || !viewer.connection.isAcceptingMessages()
                    || (target != viewer && !PlayerLookup.tracking(target).contains(viewer))) {
                PENDING.remove(pair);
                continue;
            }
            if (!ready(viewer)) {
                continue;
            }
            for (EntityAnimationRequest request : STATE.snapshot(pair.target())) {
                send(viewer, MobAnimationPackets.PLAY, request);
            }
            PENDING.remove(pair);
        }
    }

    private static void broadcast(LivingEntity target, CustomPacketPayload.Type<MobAnimationPackets.Payload> channel,
                                  MessageLite message) {
        Set<ServerPlayer> viewers = new HashSet<>(PlayerLookup.tracking(target));
        if (target instanceof ServerPlayer player) {
            viewers.add(player);
        }
        for (ServerPlayer viewer : viewers) {
            if (!viewer.connection.isAcceptingMessages() || !ready(viewer)) {
                PENDING.add(new TrackingPair(target.getUUID(), viewer.getUUID()));
                continue;
            }
            send(viewer, channel, message);
        }
    }

    private static void send(ServerPlayer viewer, CustomPacketPayload.Type<MobAnimationPackets.Payload> channel,
                             MessageLite message) {
        ServerPlayNetworking.send(viewer, MobAnimationPackets.write(channel, message));
    }

    private static boolean ready(ServerPlayer viewer) {
        return ServerPlayNetworking.canSend(viewer, MobAnimationPackets.PLAY)
                && ServerPlayNetworking.canSend(viewer, MobAnimationPackets.STOP);
    }

    private static LivingEntity findEntity(MinecraftServer server, UUID id) {
        for (ServerLevel world : server.getAllLevels()) {
            Entity entity = world.getEntity(id);
            if (entity instanceof LivingEntity living) {
                return living;
            }
        }
        return null;
    }

    private static void clearEntity(UUID id) {
        STATE.stop(id, null);
        PENDING.removeIf(pair -> pair.target().equals(id));
    }

    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        // 生物与玩家播放同一套 PA 动画，补全直接取 PA 内置索引，不另维护列表。
        List<String> animations = ServerPlayerAnimations.animationIds();
        dispatcher.register(Commands.literal("kizuna_anim_mob")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("play")
                        .then(Commands.argument("targets", EntityArgument.entities())
                                .then(Commands.argument("animation", StringArgumentType.word())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggest(animations, builder))
                                        .executes(context -> playTargets(context, LoopMode.RESOURCE))
                                        .then(Commands.argument("loop", BoolArgumentType.bool())
                                                .executes(context -> {
                                                    boolean loop = BoolArgumentType.getBool(context, "loop");
                                                    LoopMode mode = loop ? LoopMode.REPEAT : LoopMode.ONCE;
                                                    return playTargets(context, mode);
                                                })))))
                .then(Commands.literal("stop")
                        .then(Commands.argument("targets", EntityArgument.entities())
                                .executes(MobAnimationServer::stopTargets))));
    }

    private static int playTargets(CommandContext<CommandSourceStack> context, LoopMode loopMode)
            throws CommandSyntaxException {
        String animation = StringArgumentType.getString(context, "animation");
        Collection<? extends Entity> targets = EntityArgument.getEntities(context, "targets");
        int count = 0;
        for (Entity target : targets) {
            if (!(target instanceof LivingEntity living)) {
                continue;
            }
            play(living, animation, loopMode);
            count++;
        }
        if (count == 0) {
            context.getSource().sendFailure(Component.literal("目标中没有 LivingEntity"));
            return 0;
        }
        int targetCount = count;
        context.getSource().sendSuccess(() -> Component.literal("已播放动画 " + animation + "，目标 " + targetCount + " 个"),
                false /* broadcastToOps */);
        return count;
    }

    private static int stopTargets(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        Collection<? extends Entity> targets = EntityArgument.getEntities(context, "targets");
        int count = 0;
        for (Entity target : targets) {
            if (target instanceof LivingEntity living) {
                stopAll(living);
                count++;
            }
        }
        int targetCount = count;
        context.getSource().sendSuccess(() -> Component.literal("已停止动画，目标 " + targetCount + " 个"),
                false /* broadcastToOps */);
        return count;
    }

    private static void validateAnimation(String animation) {
        if (animation == null || !animation.matches("[a-z0-9_./-]+")) {
            throw new IllegalArgumentException("无效动画 id");
        }
    }

    private static void checkSize(MessageLite message) {
        if (message.getSerializedSize() > MobAnimationPackets.MAX_BYTES) {
            throw new IllegalArgumentException("生物动画包超过 32 KiB");
        }
    }

    private static void requireServerThread(LivingEntity entity) {
        MinecraftServer server = entity.level().getServer();
        if (server == null || !server.isSameThread()) {
            throw new IllegalStateException("生物动画同步必须在服务端主线程调用");
        }
    }
}
