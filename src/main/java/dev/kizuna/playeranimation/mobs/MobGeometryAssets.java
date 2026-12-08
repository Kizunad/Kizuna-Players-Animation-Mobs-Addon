package dev.kizuna.playeranimation.mobs;

import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.EntityType;

/** 读取附属几何并在资源重载边界重新注册到 PA。 */
final class MobGeometryAssets implements ResourceManagerReloadListener {
    private static final String NAMESPACE = MobAnimationPackets.MOD_ID;
    /** PA 的骨架名（RegisterGeometry.rig）；空串是人形。 */
    private static final String HUMANOID = "";
    private static final String QUADRUPED = "quadruped";
    private static final List<Registration> REGISTRATIONS = List.of(
            new Registration("geometry.mob.zombie", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:zombie", "minecraft:husk"), ""),
            new Registration("geometry.mob.skeleton", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:skeleton"), ""),
            new Registration("geometry.mob.skeleton", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:stray"), "geometry.mob.stray_overlay"),
            new Registration("geometry.mob.bogged", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:bogged"), "geometry.mob.bogged_overlay"),
            new Registration("geometry.mob.parched", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:parched"), ""),
            new Registration("geometry.mob.drowned", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:drowned"), "geometry.mob.drowned_overlay"),
            new Registration("geometry.mob.zombie_villager", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:zombie_villager"), ""),
            new Registration("geometry.mob.wither_skeleton", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:wither_skeleton"), ""),
            new Registration("geometry.mob.piglin", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:piglin", "minecraft:piglin_brute", "minecraft:zombified_piglin"), ""),
            new Registration("geometry.mob.villager", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:villager", "minecraft:wandering_trader"), ""),
            new Registration("geometry.mob.witch", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:witch"), ""),
            new Registration("geometry.mob.illager", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:vindicator", "minecraft:pillager", "minecraft:evoker", "minecraft:illusioner"),
                    ""),
            // 傀儡平时走原版模型和原版走路、攻击；只有服务端显式播放的式和格挡由 PA 接管，播完回原版。
            Registration.explicitOnly("geometry.mob.iron_golem", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:iron_golem")),
            Registration.explicitOnly("geometry.mob.copper_golem", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:copper_golem")),
            // 劫掠兽同傀儡：平时原版，放式时 PA 按四足骨架接管（附属 Kizuna-Meridian-Vanilla-Beast）。
            Registration.explicitOnly("geometry.mob.ravager", "geo/mob_skeletons.geo.json",
                    List.of("minecraft:ravager"), QUADRUPED)
    );
    private static final Set<String> ENTITY_TYPES = REGISTRATIONS.stream()
            .filter(Registration::automatic)
            .flatMap(registration -> registration.entityTypes().stream())
            .collect(Collectors.toUnmodifiableSet());

    private static final Map<EntityType<?>, Boolean> SUPPORTED = new IdentityHashMap<>();

    static boolean supports(EntityType<?> type) {
        // 自动驱动只用登记了自动层的几何（只放显式动作的傀儡不在内）；每 tick 对每个实体都问，按类型记住结果，不反复拼注册名。
        return SUPPORTED.computeIfAbsent(type,
                key -> ENTITY_TYPES.contains(BuiltInRegistries.ENTITY_TYPE.getKey(key).toString()));
    }

    @Override
    public void onResourceManagerReload(ResourceManager manager) {
        // 重载注册先完成几何，再让客户端自动层重新读取实体状态。
        for (Registration registration : REGISTRATIONS) {
            Identifier resourceId = Identifier.fromNamespaceAndPath(NAMESPACE, registration.path());
            try (var stream = manager.getResourceOrThrow(resourceId).open()) {
                byte[] geometry = stream.readAllBytes();
                MobAnimationClient.registerGeometry(registration.geometryId(), geometry, registration.entityTypes(),
                        registration.overlayGeometryId(), registration.rig());
            } catch (IOException exception) {
                throw new IllegalStateException("无法读取生物几何: " + resourceId, exception);
            }
        }
        MobAnimationClient.resetAutomatic();
    }

    private record Registration(String geometryId, String path, List<String> entityTypes, String overlayGeometryId,
                                boolean automatic, String rig) {
        Registration(String geometryId, String path, List<String> entityTypes, String overlayGeometryId) {
            this(geometryId, path, entityTypes, overlayGeometryId, true, HUMANOID);
        }

        static Registration explicitOnly(String geometryId, String path, List<String> entityTypes) {
            return explicitOnly(geometryId, path, entityTypes, HUMANOID);
        }

        static Registration explicitOnly(String geometryId, String path, List<String> entityTypes, String rig) {
            return new Registration(geometryId, path, entityTypes, "", false, rig);
        }
    }
}
