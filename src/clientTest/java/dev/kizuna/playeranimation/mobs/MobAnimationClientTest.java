package dev.kizuna.playeranimation.mobs;

import static com.google.common.base.Preconditions.checkState;

import com.google.protobuf.ByteString;
import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.platform.NativeImage;
import dev.kizuna.playeranimation.api.PlayerAnimationHost;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Clear;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationRequest;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationResponse;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Play;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.RegisterGeometry;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Stop;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.monster.zombie.ZombieVillager;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerData;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.entity.npc.villager.VillagerType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/** 在实际世界与原版 renderer 中验收字节入口，并保存同帧近景。 */
public final class MobAnimationClientTest implements ClientModInitializer {
    private static MobAnimationClientTest instance;
    // 1.20.1 的 create(Level) 不做和平难度检查；夹具实体只供绘制，照旧跳过出生检查。
    static final EntitySpawnRequest FIXTURE =
            new EntitySpawnRequest(EntitySpawnReason.COMMAND, true /* ignoreChecks */);
    private static final int WAIT_WORLD_TICKS = 60;
    private static final int SETTLE_TICKS = 12;
    private static final int CONTINUITY_FRAMES = 30;
    private static final int CORRECTION_FRAME = 12;
    private static final long CORRECTION_TICKS = 100;
    private static final int TARGET_ID = 700001;
    private static final int CAMERA_ID = 700002;
    private static final float PROGRESS = 0.45f;
    private static final float CAMERA_YAW = 150;
    private static final float CAMERA_PITCH = 4;
    private static final double CAMERA_X = 2;
    private static final double CAMERA_Z = 3.5;
    private static final float SIDE_CAMERA_YAW = 120;
    private static final double SIDE_CAMERA_X = 3.5;
    private static final double SIDE_CAMERA_Z = 2;
    private static final double CAMERA_EYE_Y = 1.6;
    private static final double BABY_MAX_BB_WIDTH = 0.6;
    private static final double BABY_MAX_BB_HEIGHT = 1.1;
    private static final int FOV = 48;
    private static final double PEACE_DISTANCE = 1.35;
    private static final int VILLAGER_LEVEL = 4;
    private static final Path SCREENS = Path.of("../mob-screens");
    private static final List<String> CASES = Stream.of(List.of(
            "villager_baby", "zombie_baby", "husk_baby", "drowned_baby", "zombified_piglin_baby",
            "zombie_villager_baby", "zombie", "skeleton", "piglin", "villager", "vindicator",
            "wither_skeleton", "bogged", "bogged_sheared", "parched", "player", "drowned", "stray",
            "zombie_villager", "zombie_armor", "villager_idle",
            "vindicator_walk", "vindicator_run", "vindicator_axe_ready", "vindicator_axe_swing",
            "witch_drink", "pillager_charge", "pillager_hold", "evoker_idle", "illusioner_idle",
            "wandering_trader_trade", "vindicator_banner", "continuity_player", "continuity_pillager"),
            DoorBreakerClientCases.names(), WayfarerClientCases.names(), SpearClientCases.names(),
            PlatformClientCases.names(), GolemClientCases.names(), RavagerClientCases.names())
            .flatMap(List::stream).toList();
    private static final float WALK_SPEED = 0.3f;
    private static final float RUN_SPEED = 0.8f;
    // 26.2 的步态推进多了位移倍率（幼体为 3）；夹具都是成年实体，取原版成年值。
    private static final float ADULT_POSITION_SCALE = 1;
    private static final float SWING_PROGRESS = 0.45f;
    private int worldTicks;
    private int caseIndex;
    private int settleTicks;
    private int continuityFrame;
    private int framedFrame;
    // 傀儡、劫掠兽每帧拍两个机位：先斜 3/4（劫掠兽是正侧面），再正面，拍完两张才拨下一格。
    private boolean framedFront;
    private boolean capture;
    private boolean capturing;
    private boolean finished;
    private BabyView babyView;
    private DebugScreenEntryStatus hitboxStatusBefore;
    private LivingEntity target;
    private ArmorStand camera;
    private Placement targetPlacement;
    private Placement cameraPlacement;
    private PlayerAnimationHost host;
    private MobTechniqueClientScene techniqueScene;
    private BundleClientScene bundleScene;
    private PeaceIdleClientScene peaceScene;
    private NpcActsClientScene actsScene;
    private MobRecordingHost recording;
    private CompletableFuture<Void> cleaned;

    private record Placement(double x, double y, double z, float yaw, float pitch) { }

    private enum BabyView { FRONT, SIDE }

    @Override
    public void onInitializeClient() {
        instance = this;
        // 在世界 tick 完成后写入截图状态，正式 END_CLIENT_TICK 观察器随后读取。
        ClientTickEvents.END_LEVEL_TICK.register(world -> {
            if (target != null && caseIndex < CASES.size()) {
                automaticState(Minecraft.getInstance());
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    public static void captureFinishedFrame() {
        // 渲染器初始化阶段入口可能尚未创建；只向有效验收实例转交成帧通知。
        if (instance != null) {
            instance.screenshot();
        }
    }

    private void tick(Minecraft client) {
        // 等待实际世界，再逐个驱动状态并交给同帧截图回调验收。
        if (finished || client.level == null || client.player == null) {
            return;
        }
        try {
            if (++worldTicks < WAIT_WORLD_TICKS) {
                return;
            }
            if (host == null) {
                initialize(client);
                checkErrors();
            }
            if (!cleaned.isDone()) {
                return;
            }
            cleaned.join();
            // 12-14 有一次整场截图全被背包界面盖住却判过；取图前关掉任何界面，并重新等稳。
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
                settleTicks = 0;
                return;
            }
            if (caseIndex == CASES.size()) {
                tickFinalScenes(client);
                return;
            }
            if (target == null) {
                prepareCase(client);
            }
            pinEntity(target, targetPlacement);
            positionRiderCamera();
            pinEntity(camera, cameraPlacement);
            if (++settleTicks >= SETTLE_TICKS) {
                capture = true;
            }
        } catch (Exception failure) {
            finish(failure.toString());
        }
    }

    private void tickFinalScenes(Minecraft client) {
        // 第一人称物品验收完成后恢复固定机位，再观察整合服自然施放。
        if (bundleScene == null) {
            bundleScene = new BundleClientScene(client);
        }
        if (!bundleScene.complete()) {
            // 已请求的截图还没写完时不推进场景，也不覆盖请求（帧率低于每 tick 一帧时请求会跨 tick）；等待只受墙钟上限约束。
            if (capture || capturing) {
                bundleScene.awaitCapture();
                return;
            }
            capture = bundleScene.ready(client);
            return;
        }
        client.setCameraEntity(camera);
        cameraPlacement = new Placement(targetPlacement.x() + CAMERA_X,
                targetPlacement.y() + CAMERA_EYE_Y - camera.getEyeHeight(),
                targetPlacement.z() + CAMERA_Z, CAMERA_YAW, CAMERA_PITCH);
        if (actsScene != null) {
            // 专属手势实拍：第一轮和平和待机同一机位，第二轮从右侧正对两人侧面。
            cameraPlacement = actsScene.side()
                    ? new Placement(targetPlacement.x() + CAMERA_Z * PEACE_DISTANCE,
                            targetPlacement.y() + CAMERA_EYE_Y - camera.getEyeHeight(), targetPlacement.z(), 90, CAMERA_PITCH)
                    : new Placement(targetPlacement.x() + CAMERA_X * PEACE_DISTANCE,
                            targetPlacement.y() + CAMERA_EYE_Y - camera.getEyeHeight(),
                            targetPlacement.z() + CAMERA_Z * PEACE_DISTANCE, CAMERA_YAW, CAMERA_PITCH);
            pinEntity(camera, cameraPlacement);
            boolean due = actsScene.ready(client);
            capture |= due && !capturing;
            return;
        }
        if (peaceScene != null) {
            // 平和待机实拍两人并排，同一方向退远一点把两人都框进来。
            cameraPlacement = new Placement(targetPlacement.x() + CAMERA_X * PEACE_DISTANCE,
                    targetPlacement.y() + CAMERA_EYE_Y - camera.getEyeHeight(),
                    targetPlacement.z() + CAMERA_Z * PEACE_DISTANCE, CAMERA_YAW, CAMERA_PITCH);
            pinEntity(camera, cameraPlacement);
            // 两人的排段由服务端按自己的 tick 走，这里只管取帧：还没截完的请求留着，不被下一 tick 清掉（丢一帧不要紧）。
            boolean due = peaceScene.ready(client);
            capture |= due && !capturing;
            return;
        }
        tickTechnique(client);
    }

    private void initialize(Minecraft client) throws Exception {
        // 装饰公开字节入口，验证截图中自动层和真实网络动作的确进入 PA。
        recording = MobRecordingHost.install();
        host = recording;
        var server = client.getSingleplayerServer();
        cleaned = server.submit(() -> MobTechniqueClientScene.cleanWorld(server));
        Files.createDirectories(SCREENS);
        double originX = Math.floor(client.player.getX()) + 0.5;
        double originY = client.player.getY();
        double originZ = Math.floor(client.player.getZ()) + 0.5;
        targetPlacement = new Placement(originX, originY, originZ, 0, 0);
        // 26.2 的隐藏界面开关挪到 HUD 上，只能切换；已隐藏时不再切回。
        if (!client.gui.hud.isHidden()) {
            client.gui.hud.toggle();
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        client.options.fov().set(FOV);
        // 26.2 的 F3+B 走调试条目表，不再响应模拟按键；直接把碰撞箱条目设为常开，收尾时还原。
        hitboxStatusBefore = client.debugEntries.getStatus(DebugScreenEntries.ENTITY_HITBOXES);
        client.debugEntries.setStatus(DebugScreenEntries.ENTITY_HITBOXES, DebugScreenEntryStatus.ALWAYS_ON);
        camera = new ArmorStand(EntityTypes.ARMOR_STAND, client.level);
        camera.setInvisible(true /* invisible */);
        camera.setNoGravity(true /* noGravity */);
        camera.setId(CAMERA_ID);
        client.level.addEntity(camera);
        client.setCameraEntity(camera);
        cameraPlacement = new Placement(originX + CAMERA_X,
                originY + CAMERA_EYE_Y - camera.getEyeHeight(), originZ + CAMERA_Z, CAMERA_YAW, CAMERA_PITCH);
    }

    private void prepareCase(Minecraft client) throws Exception {
        // 错误契约先验证，自动状态用例由正式 tick 驱动，不手工启动目标片段。
        String name = CASES.get(caseIndex);
        target = createTarget(client, name);
        configureTarget(name);
        target.setId(TARGET_ID);
        client.level.addEntity(target);
        pinEntity(target, targetPlacement);
        cameraPlacement = new Placement(targetPlacement.x() + CAMERA_X,
                targetPlacement.y() + CAMERA_EYE_Y - camera.getEyeHeight(),
                targetPlacement.z() + CAMERA_Z, CAMERA_YAW, CAMERA_PITCH);
        checkTargetContract(name);
        if (FramedClientCases.of(name) != null) {
            // 傀儡、劫掠兽只放显式动作：逐帧把游标拨到下一格，同一实体拍完整段。
            FramedClientCases framed = FramedClientCases.of(name);
            cameraPlacement = framedCamera(name, false);
            framedFrame = 0;
            framedFront = false;
            exchange(play(framed.animation(name), framed.progress(name, 0)), EntityAnimationResponse.Code.OK);
        } else if (PlatformClientCases.matches(name)) {
            PlatformClientCases.mount(client, target, name);
            exchange(play(PlatformClientCases.animation(name), PlatformClientCases.progress(name)),
                    EntityAnimationResponse.Code.OK);
        } else if (continuityCase(name)) {
            startContinuity(client, name);
        } else if (DoorBreakerClientCases.matches(name)) {
            exchange(play(DoorBreakerClientCases.animation(name), DoorBreakerClientCases.progress(name)),
                    EntityAnimationResponse.Code.OK);
        } else if (WayfarerClientCases.matches(name)) {
            exchange(play(WayfarerClientCases.animation(name), WayfarerClientCases.progress(name)),
                    EntityAnimationResponse.Code.OK);
        } else if (!automaticCase(name)) {
            exchange(play("dodge_forward", PROGRESS), EntityAnimationResponse.Code.OK);
        }
        babyView = isBabyCase(name) ? BabyView.FRONT : null;
        settleTicks = 0;
    }

    private void positionRiderCamera() {
        // 由坐骑的真实挂点放置乘客；宽坐骑的镜头后退，保留完整身体和座位。
        Entity vehicle = target.getVehicle();
        if (vehicle == null) {
            return;
        }
        vehicle.positionRider(target);
        pinEntity(target, new Placement(target.getX(), target.getY(), target.getZ(), 0, 0));
        double distance = Math.max(1, vehicle.getBbWidth());
        cameraPlacement = new Placement(target.getX() + CAMERA_X * distance,
                target.getY() + CAMERA_EYE_Y - camera.getEyeHeight(), target.getZ() + CAMERA_Z * distance,
                CAMERA_YAW, CAMERA_PITCH);
    }

    private void startContinuity(Minecraft client, String name) throws Exception {
        // 连续播放不提供 scrub 游标，之后的每帧都由 PA 自己推进。
        continuityFrame = 0;
        Play operation = Play.newBuilder()
                .setEntityId(TARGET_ID)
                .setAnimationId("walk")
                .setStartTick(client.level.getGameTime())
                .build();
        var request = EntityAnimationRequest.newBuilder()
                .setRequestId(name)
                .setPlay(operation)
                .build();
        exchange(request, EntityAnimationResponse.Code.OK);
    }

    private static LivingEntity createTarget(Minecraft client, String name) {
        // 同一实体分别覆盖移动、原版动作和装备状态，不手工播放自动层。
        if (PlatformClientCases.matches(name)) {
            return PlatformClientCases.create(client, name);
        }
        if (FramedClientCases.of(name) != null) {
            return FramedClientCases.of(name).create(client, name);
        }
        if (SpearClientCases.matches(name)) {
            return SpearClientCases.create(client, name);
        }
        if (DoorBreakerClientCases.matches(name)) {
            return DoorBreakerClientCases.create(client, name);
        }
        if (WayfarerClientCases.matches(name)) {
            return WayfarerClientCases.create(client, name);
        }
        if (name.equals("player") || name.equals("continuity_player")) {
            return new RemotePlayer(client.level,
                    new GameProfile(UUID.fromString("00000000-0000-0000-0000-000000000001"), "PA_reference"));
        }
        String type = switch (name) {
            case "zombie_armor" -> "zombie";
            case "zombie_baby", "zombie_villager_baby" -> name.substring(0, name.length() - "_baby".length());
            case "husk_baby" -> "husk";
            case "drowned_baby" -> "drowned";
            case "zombified_piglin_baby" -> "zombified_piglin";
            case "bogged_sheared" -> "bogged";
            case "villager_idle", "villager_baby" -> "villager";
            case "vindicator_walk", "vindicator_run", "vindicator_axe_ready", "vindicator_axe_swing",
                    "vindicator_banner" -> "vindicator";
            case "witch_drink" -> "witch";
            case "pillager_charge", "pillager_hold", "continuity_pillager" -> "pillager";
            case "evoker_idle" -> "evoker";
            case "illusioner_idle" -> "illusioner";
            case "wandering_trader_trade" -> "wandering_trader";
            default -> name;
        };
        EntityType<?> entityType = BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.parse(type)).orElseThrow();
        return (LivingEntity) entityType.create(client.level, FIXTURE);
    }

    private void configureTarget(String name) {
        // 阻止本地 AI 和重力改变截图的固定机位与姿态。
        target.setNoGravity(true /* noGravity */);
        if (target instanceof Mob mob) {
            mob.setNoAi(true /* aiDisabled */);
        }
        if (target instanceof net.minecraft.world.entity.monster.skeleton.Bogged bogged
                && name.equals("bogged_sheared")) {
            bogged.setSheared(true /* sheared */);
        }
        VillagerData data = new VillagerData(BuiltInRegistries.VILLAGER_TYPE.getOrThrow(VillagerType.SNOW),
                BuiltInRegistries.VILLAGER_PROFESSION.getOrThrow(VillagerProfession.LIBRARIAN), VILLAGER_LEVEL);
        if (target instanceof Villager villager) {
            villager.setVillagerData(data);
            if (name.equals("villager_baby")) {
                villager.setBaby(true /* baby */);
            }
        } else if (target instanceof ZombieVillager villager) {
            villager.setVillagerData(data);
        }
        if (isBabyCase(name) && target instanceof Zombie zombie) {
            zombie.setBaby(true /* baby */);
        }
        configureEquipment(name);
    }

    private static boolean isBabyCase(String name) {
        return name.endsWith("_baby");
    }

    private void configureEquipment(String name) {
        // 专属招式单持斧头，其余用例分别检查盔甲、盾牌和头饰遮挡。
        if (PlatformClientCases.matches(name)) {
            PlatformClientCases.equip(target, name);
            return;
        }
        if (SpearClientCases.matches(name)) {
            SpearClientCases.equip(target, name);
            return;
        }
        if (name.equals("zombie_armor")) {
            target.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
            target.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.DIAMOND_LEGGINGS));
            target.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
            target.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
        }
        if (name.startsWith("vindicator_")) {
            target.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_AXE));
            target.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
            target.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
            target.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.DIAMOND_LEGGINGS));
            target.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
            target.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        }
        if (name.equals("vindicator_banner")) {
            target.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.BANNER.white()));
        }
        if (DoorBreakerClientCases.matches(name)) {
            DoorBreakerClientCases.equip(target, name);
        } else if (WayfarerClientCases.matches(name)) {
            WayfarerClientCases.equip(target, name);
        }
    }

    private static boolean automaticCase(String name) {
        // 历史几何用例保持显式 dodge，其余只由客户端实体状态触发 PA。
        if (PlatformClientCases.matches(name)) {
            return false;
        }
        if (SpearClientCases.matches(name)) {
            return true;
        }
        if (DoorBreakerClientCases.matches(name) || WayfarerClientCases.matches(name)
                || FramedClientCases.of(name) != null) {
            return false;
        }
        return name.startsWith("vindicator_") || name.equals("villager_idle") || name.endsWith("_drink")
                || name.startsWith("pillager_") || name.endsWith("_idle") || name.endsWith("_trade");
    }

    private static boolean continuityCase(String name) {
        return name.startsWith("continuity_");
    }

    private void automaticState(Minecraft client) {
        // 固定镜头下推进实际原版字段，确认自动选择器确实观察这些字段。
        String name = CASES.get(caseIndex);
        if (SpearClientCases.matches(name)) {
            SpearClientCases.update(target, name);
            return;
        }
        if (WayfarerClientCases.matches(name) || continuityCase(name)) {
            return;
        }
        if (name.equals("vindicator_walk")) {
            target.walkAnimation.update(WALK_SPEED, 1, ADULT_POSITION_SCALE);
        } else if (name.equals("vindicator_run")) {
            target.walkAnimation.update(RUN_SPEED, 1, ADULT_POSITION_SCALE);
        } else if (name.equals("vindicator_axe_ready")) {
            ((Mob) target).setAggressive(true /* attacking */);
        } else if (name.equals("vindicator_axe_swing")) {
            target.swinging = true;
            target.attackAnim = SWING_PROGRESS;
            target.oAttackAnim = SWING_PROGRESS;
        } else if (target instanceof Witch witch) {
            witch.setUsingItem(true /* drinking */);
            witch.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.POTION));
        } else if (target instanceof Pillager pillager) {
            pillager.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.CROSSBOW));
            pillager.setChargingCrossbow(name.equals("pillager_charge"));
            pillager.setAggressive(true /* attacking */);
        } else if (target instanceof AbstractVillager merchant && name.endsWith("_trade")) {
            merchant.setTradingPlayer(client.player);
        }
    }

    private void tickTechnique(Minecraft client) {
        // 真实整合服生成真炁卫道士，让 AI 经功法宿主下发 PA；镜头继续使用同一机位。
        if (techniqueScene == null) {
            techniqueScene = new MobTechniqueClientScene(client,
                    new Vec3(targetPlacement.x(), targetPlacement.y(), targetPlacement.z()));
        }
        pinEntity(camera, cameraPlacement);
        capture = techniqueScene.ready(client, recording);
    }

    private void checkTargetContract(String name) throws Exception {
        checkBabyCollisionBox();
        // 四足目标用自己骨架的剪辑走通路，人形剪辑放上去必须回 RIG_MISMATCH。
        boolean quadruped = RavagerClientCases.FRAMED.matches(name);
        String own = quadruped ? RavagerClientCases.FRAMED.animation(name) : "dodge_forward";
        exchange(play("missing_animation", PROGRESS), EntityAnimationResponse.Code.ANIMATION_NOT_FOUND);
        exchange(play(own, Float.NaN), EntityAnimationResponse.Code.INVALID_REQUEST);
        exchange(play(own, PROGRESS), EntityAnimationResponse.Code.OK);
        if (quadruped) {
            exchange(play("dodge_forward", PROGRESS), EntityAnimationResponse.Code.RIG_MISMATCH);
        }
        Stop stop = Stop.newBuilder()
                .setEntityId(TARGET_ID)
                .setAll(true /* all */)
                .build();
        exchange(EntityAnimationRequest.newBuilder().setStop(stop).build(), EntityAnimationResponse.Code.OK);
        Clear clear = Clear.newBuilder().setEntityId(TARGET_ID).build();
        exchange(EntityAnimationRequest.newBuilder().setClear(clear).build(), EntityAnimationResponse.Code.OK);
    }

    private void checkBabyCollisionBox() {
        String name = CASES.get(caseIndex);
        if (!isBabyCase(name)) {
            return;
        }
        checkState(target.getBbWidth() <= BABY_MAX_BB_WIDTH,
                "幼年 " + name + " 碰撞箱宽度过大: " + target.getBbWidth());
        checkState(target.getBbHeight() <= BABY_MAX_BB_HEIGHT,
                "幼年 " + name + " 碰撞箱高度过大: " + target.getBbHeight());
    }

    private void checkErrors() throws Exception {
        exchange(EntityAnimationRequest.getDefaultInstance(), EntityAnimationResponse.Code.INVALID_REQUEST);
        EntityAnimationResponse malformed = EntityAnimationResponse.parseFrom(host.exchange(new byte[]{(byte) 0x80}));
        checkState(malformed.getCode() == EntityAnimationResponse.Code.INVALID_REQUEST, "非法 protobuf 必须返回错误码");
        RegisterGeometry invalid = RegisterGeometry.newBuilder()
                .setGeometryId("invalid")
                .setGeometryJson(ByteString.copyFromUtf8("{}"))
                .build();
        exchange(EntityAnimationRequest.newBuilder().setRegisterGeometry(invalid).build(),
                EntityAnimationResponse.Code.GEOMETRY_INVALID);
        exchange(play("dodge_forward", PROGRESS), EntityAnimationResponse.Code.ENTITY_NOT_LOADED);
    }

    private static EntityAnimationRequest play(String animation, float progress) {
        Play operation = Play.newBuilder()
                .setEntityId(TARGET_ID)
                .setAnimationId(animation)
                .setNormalizedProgress(progress)
                .build();
        return EntityAnimationRequest.newBuilder()
                .setRequestId("client-test")
                .setPlay(operation)
                .build();
    }

    private void exchange(EntityAnimationRequest request, EntityAnimationResponse.Code expected) throws Exception {
        EntityAnimationResponse response = EntityAnimationResponse.parseFrom(host.exchange(request.toByteArray()));
        checkState(response.getCode() == expected, expected + " != " + response);
    }

    private static void pinEntity(LivingEntity entity, Placement placement) {
        double x = placement.x();
        double y = placement.y();
        double z = placement.z();
        float yaw = placement.yaw();
        float pitch = placement.pitch();
        entity.snapTo(x, y, z, yaw, pitch);
        entity.xo = x;
        entity.yo = y;
        entity.zo = z;
        entity.yBodyRot = yaw;
        entity.yBodyRotO = yaw;
        entity.yHeadRot = yaw;
        entity.yHeadRotO = yaw;
        entity.yRotO = yaw;
        entity.xRotO = pitch;
    }

    private void screenshot() {
        // 只在世界完成绘制后取图，避免把加载遮罩或上一用例当作通过证据。
        if (!capture || capturing || finished) {
            return;
        }
        capture = false;
        capturing = true;
        Minecraft client = Minecraft.getInstance();
        Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> saveCapture(client, image));
    }

    private void saveCapture(Minecraft client, NativeImage captured) {
        // 26.2 在显存拷贝完成后才回调；回调前不再取图，用例在回调里推进，避免两次取图交错。
        try (var image = captured) {
            if (caseIndex == CASES.size()) {
                if (!bundleScene.complete()) {
                    bundleScene.capture(client, image, SCREENS);
                    return;
                }
                if (peaceScene == null) {
                    image.writeToFile(SCREENS.resolve("vindicator_technique.png"));
                    peaceScene = new PeaceIdleClientScene(client,
                            new Vec3(targetPlacement.x(), targetPlacement.y(), targetPlacement.z()));
                    return;
                }
                if (actsScene != null) {
                    if (actsScene.capture(image, SCREENS)) {
                        Files.writeString(SCREENS.resolve("npc_acts-timeline.txt"), actsScene.timeline() + "\n");
                        finish(actsScene.failure());
                    }
                    return;
                }
                if (peaceScene.capture(image, SCREENS)) {
                    Files.writeString(SCREENS.resolve("peace_idle-timeline.txt"), peaceScene.timeline() + "\n");
                    String failure = peaceScene.failure();
                    if (failure != null) {
                        finish(failure);
                        return;
                    }
                    actsScene = new NpcActsClientScene(client,
                            new Vec3(targetPlacement.x(), targetPlacement.y(), targetPlacement.z()));
                }
                return;
            }
            verifyAutomatic();
            String name = CASES.get(caseIndex);
            if (isBabyCase(name) && babyView == BabyView.FRONT) {
                image.writeToFile(SCREENS.resolve(name + "-front.png"));
                babyView = BabyView.SIDE;
                cameraPlacement = sideCameraPlacement();
                settleTicks = SETTLE_TICKS - 1;
                return;
            }
            if (continuityCase(name)) {
                if (!saveContinuity(client, image, name)) {
                    return;
                }
            } else if (FramedClientCases.of(name) != null) {
                if (!saveFramedFrame(image, name)) {
                    return;
                }
            } else {
                if (isBabyCase(name) && babyView == BabyView.SIDE) {
                    String screenshotName = name + "-side.png";
                    image.writeToFile(SCREENS.resolve(screenshotName));
                } else {
                    String screenshotName = name + ".png";
                    image.writeToFile(SCREENS.resolve(screenshotName));
                }
            }
            Entity vehicle = target.getVehicle();
            target.stopRiding();
            if (vehicle != null) {
                client.level.removeEntity(vehicle.getId(), Entity.RemovalReason.DISCARDED);
            }
            client.level.removeEntity(TARGET_ID, Entity.RemovalReason.DISCARDED);
            target = null;
            caseIndex++;
        } catch (Exception failure) {
            finish(failure.toString());
        } finally {
            if (hitboxStatusBefore != null) {
                Minecraft.getInstance().debugEntries.setStatus(DebugScreenEntries.ENTITY_HITBOXES, hitboxStatusBefore);
                hitboxStatusBefore = null;
            }
            capture = false;
            capturing = false;
        }
    }

    private Placement sideCameraPlacement() {
        return new Placement(targetPlacement.x() + SIDE_CAMERA_X,
                targetPlacement.y() + CAMERA_EYE_Y - camera.getEyeHeight(),
                targetPlacement.z() + SIDE_CAMERA_Z, SIDE_CAMERA_YAW, CAMERA_PITCH);
    }

    private boolean saveContinuity(Minecraft client, NativeImage image, String name) throws Exception {
        // 只起播一次，逐 tick 保存真实渲染帧；中途回拨世界时钟，检验播放不随校时倒退。
        image.writeToFile(SCREENS.resolve(name + "-" + String.format("%02d", continuityFrame) + ".png"));
        continuityFrame++;
        if (continuityFrame == CORRECTION_FRAME) {
            client.level.setTimeFromServer(client.level.getGameTime() - CORRECTION_TICKS);
        }
        if (continuityFrame == CONTINUITY_FRAMES) {
            client.level.setTimeFromServer(client.level.getGameTime() + CORRECTION_TICKS);
            return true;
        }
        settleTicks = SETTLE_TICKS - 1;
        return false;
    }

    /**
     * 逐帧用例的机位：斜 3/4 沿用通用机位方向；正侧面在目标左侧（+X）同样距离、正对着拍；正面在目标正前方。
     * 目标朝向 0（面朝 +Z）。
     */
    private Placement framedCamera(String name, boolean front) {
        FramedClientCases framed = FramedClientCases.of(name);
        double distance = framed.distance(name);
        double reach = Math.hypot(CAMERA_X, CAMERA_Z) * distance;
        double y = targetPlacement.y() + CAMERA_EYE_Y - camera.getEyeHeight();
        if (front) {
            return new Placement(targetPlacement.x(), y, targetPlacement.z() + reach, 180, CAMERA_PITCH);
        }
        if (framed.sideView()) {
            return new Placement(targetPlacement.x() + reach, y, targetPlacement.z(), 90, CAMERA_PITCH);
        }
        return new Placement(targetPlacement.x() + CAMERA_X * distance, y,
                targetPlacement.z() + CAMERA_Z * distance, CAMERA_YAW, CAMERA_PITCH);
    }

    private boolean saveFramedFrame(NativeImage image, String name) throws Exception {
        // 每格先拍第一个机位（<名>-NN.png），换正面再拍同一格（<名>-front-NN.png），然后拨到下一格；拍完整段才换用例。
        FramedClientCases framed = FramedClientCases.of(name);
        String frame = String.format("%02d", framedFrame);
        if (!framedFront) {
            image.writeToFile(SCREENS.resolve(name + "-" + frame + ".png"));
            framedFront = true;
            cameraPlacement = framedCamera(name, true);
            settleTicks = SETTLE_TICKS - 1;
            return false;
        }
        image.writeToFile(SCREENS.resolve(name + "-front-" + frame + ".png"));
        framedFront = false;
        cameraPlacement = framedCamera(name, false);
        framedFrame++;
        if (framedFrame == framed.frames(name)) {
            return true;
        }
        exchange(play(framed.animation(name), framed.progress(name, framedFrame)), EntityAnimationResponse.Code.OK);
        settleTicks = SETTLE_TICKS - 1;
        return false;
    }

    private void verifyAutomatic() {
        // 走跑截图必须对应实际下发给 PA 的底层，不能只检查夹具设置过速度。
        String name = CASES.get(caseIndex);
        if (SpearClientCases.matches(name)) {
            SpearClientCases.verify(target, name);
        }
        if (DoorBreakerClientCases.matches(name)) {
            var play = recording.explicit(TARGET_ID);
            checkState(play != null && play.getAnimationId().equals(DoorBreakerClientCases.animation(name)),
                    "击中截图未播放对应片段：" + name);
            checkState(play.hasNormalizedProgress()
                    && play.getNormalizedProgress() == DoorBreakerClientCases.progress(name),
                    "击中截图游标不符：" + name);
        }
        if (FramedClientCases.of(name) != null) {
            var play = recording.explicit(TARGET_ID);
            checkState(play != null && play.getAnimationId().equals(FramedClientCases.of(name).animation(name)),
                    "逐帧截图未播放对应片段：" + name);
        }
        if (!automaticCase(name)) {
            return;
        }
        if (target instanceof RemotePlayer && SpearClientCases.matches(name)) {
            // 玩家矛直接从 AvatarRenderState 采样，不经过生物自动层字节请求。
            return;
        }
        var request = recording.automatic(TARGET_ID);
        checkState(request != null, "未收到自动层请求：" + name);
        if (name.equals("vindicator_walk")) {
            checkState(request.getBaseAnimationId().equals("walk"), "走路未选择 walk");
        } else if (name.equals("vindicator_run")) {
            checkState(request.getBaseAnimationId().equals("run"), "奔跑未选择 run");
        } else if (name.equals("vindicator_axe_swing")) {
            checkState(request.getActionAnimationId().equals("attack_main"), "挥斧未选择 attack_main");
        }
    }

    private void finish(String failure) {
        // 结果写入独立报告，Gradle 会把客户端断言失败转换为任务失败。
        finished = true;
        try {
            Path report = Path.of(System.getProperty("kpa.mobs.clientTest.report"));
            Files.writeString(report, "success=" + (failure == null) + "\ncaptures=" + caseIndex + "\n"
                    + "technique=" + (techniqueScene != null && techniqueScene.observed())
                    + "\nerror=" + failure + "\n");
        } catch (Exception reportFailure) {
            throw new IllegalStateException(reportFailure);
        }
        Minecraft.getInstance().stop();
    }

}
