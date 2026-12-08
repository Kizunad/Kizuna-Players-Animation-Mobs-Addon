package dev.kizuna.playeranimation.mobs;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.ByteString;
import dev.kizuna.playeranimation.api.PlayerAnimationHost;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationRequest;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationResponse;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.RegisterGeometry;
import java.util.List;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 客户端只负责资源注册和把服务端请求交给 PA。 */
public final class MobAnimationClient implements ClientModInitializer {
    public static final String ID = MobAnimationPackets.MOD_ID;
    public static final Logger LOG = LoggerFactory.getLogger(ID);
    private static PlayerAnimationHost host;
    private static final MobAutomaticAnimations AUTOMATIC = new MobAutomaticAnimations();
    private static final RejectionLog REJECTIONS = new RejectionLog();

    @Override
    public void onInitializeClient() {
        // 只读取客户端已同步的状态，自动移动不增加服务端网络流量。
        host = findHost();
        ClientTickEvents.END_CLIENT_TICK.register(AUTOMATIC::tick);
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                Identifier.fromNamespaceAndPath(ID, "mob_geometry"), new MobGeometryAssets());
        ClientPlayNetworking.registerGlobalReceiver(MobAnimationPackets.PLAY, (payload, context) -> receive(payload));
        ClientPlayNetworking.registerGlobalReceiver(MobAnimationPackets.STOP, (payload, context) -> receive(payload));
        LOG.info("生物动画附属已连接 PA 字节入口");
    }

    static void registerGeometry(String geometryId, byte[] geometryJson, List<String> entityTypes, String overlayId,
                                 String rig) {
        RegisterGeometry geometry = RegisterGeometry.newBuilder()
                .setGeometryId(geometryId)
                .setGeometryJson(ByteString.copyFrom(geometryJson))
                .addAllEntityTypes(entityTypes)
                .setOverlayGeometryId(overlayId)
                .setRig(rig)
                .build();
        EntityAnimationRequest request = EntityAnimationRequest.newBuilder()
                .setRequestId("register:" + geometryId)
                .setRegisterGeometry(geometry)
                .build();
        exchange(request);
    }

    private static void receive(MobAnimationPackets.Payload payload) {
        // 26.2 的收包回调已在客户端主线程、且属于当前连接，解码后直接交给 PA，不再排队。
        try {
            EntityAnimationRequest request = MobAnimationPackets.read(payload, EntityAnimationRequest.parser());
            if (!fromServer(request)) {
                LOG.error("服务端发来不该由它发的生物动画操作，已丢弃: {}", describe(request));
                return;
            }
            AUTOMATIC.observe(request);
            exchange(request);
        } catch (InvalidProtocolBufferException | IllegalArgumentException exception) {
            LOG.error("生物动画包无法解码: {}", exception.getMessage());
        }
    }

    /** 把请求交给 PA；PA 收下返回 true，拒收时记日志并返回 false。几何注册被拒直接抛出。 */
    static boolean exchange(EntityAnimationRequest request) {
        // 自动层与网络显式动作都必须由客户端主线程交给同一 PA 入口。
        EntityAnimationResponse response;
        try {
            response = EntityAnimationResponse.parseFrom(host.exchange(request.toByteArray()));
        } catch (InvalidProtocolBufferException exception) {
            throw new IllegalStateException("PA 返回了无法解码的实体动画回执", exception);
        }
        if (response.getCode() != EntityAnimationResponse.Code.OK) {
            if (REJECTIONS.first(rejectionKey(request, response))) {
                LOG.error("PA 实体动画请求 {} 失败: {} {}（{}）", request.getRequestId(), response.getCode(),
                        response.getDetail(), describe(request));
            }
            if (request.hasRegisterGeometry()) {
                throw new IllegalStateException(response.getDetail());
            }
            return false;
        }
        return true;
    }

    /**
     * 网络上的服务端能让 PA 做哪些事：只有播放和停止。几何注册、单实体绑定、清层、自动层都由本地资源和
     * 客户端状态驱动；服务端发来的注册失败还会在收包回调里抛异常。
     */
    static boolean fromServer(EntityAnimationRequest request) {
        return switch (request.getOperationCase()) {
            case PLAY, STOP -> true;
            default -> false;
        };
    }

    /** 拒收日志按「哪个实体、什么请求、什么原因」去重。 */
    static String rejectionKey(EntityAnimationRequest request, EntityAnimationResponse response) {
        int entityId = switch (request.getOperationCase()) {
            case PLAY -> request.getPlay().getEntityId();
            case STOP -> request.getStop().getEntityId();
            case CLEAR -> request.getClear().getEntityId();
            case AUTOMATIC -> request.getAutomatic().getEntityId();
            case BIND_GEOMETRY -> request.getBindGeometry().getEntityId();
            default -> -1;
        };
        return entityId + "|" + describe(request) + "|" + response.getCode();
    }

    /** 失败日志里带上请求的是哪段动画、给哪个实体；只有请求号的话，排查时对不上是谁发的。 */
    static String describe(EntityAnimationRequest request) {
        if (request.hasPlay()) {
            return "播放 " + request.getPlay().getAnimationId() + "，实体 " + request.getPlay().getEntityId();
        }
        if (request.hasAutomatic()) {
            var automatic = request.getAutomatic();
            return "自动层 " + automatic.getBaseAnimationId() + " / " + automatic.getActionAnimationId();
        }
        if (request.hasRegisterGeometry()) {
            return "注册几何 " + request.getRegisterGeometry().getGeometryId();
        }
        return request.getOperationCase().name();
    }

    private static PlayerAnimationHost findHost() {
        List<PlayerAnimationHost> hosts = FabricLoader.getInstance()
                .getEntrypointContainers(PlayerAnimationHost.ENTRYPOINT, PlayerAnimationHost.class)
                .stream()
                .map(container -> container.getEntrypoint())
                .toList();
        if (hosts.size() != 1) {
            throw new IllegalStateException("必须发现唯一的 PA 字节入口，实际数量: " + hosts.size());
        }
        return hosts.get(0);
    }

    static PlayerAnimationHost host() {
        return host;
    }

    static void resetAutomatic() {
        // 重载后重新采集现存实体；拒收原因可能变了，日志也重新记。
        AUTOMATIC.reset();
        REJECTIONS.clear();
    }
}
