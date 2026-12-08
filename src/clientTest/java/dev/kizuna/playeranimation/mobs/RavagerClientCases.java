package dev.kizuna.playeranimation.mobs;

import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;

/** 劫掠兽六式在原版劫掠兽渲染器上逐帧拍（四足骨架 geometry.mob.ravager），侧面和正面各一张，拼 mp4 验收。 */
final class RavagerClientCases {
    private static final String PREFIX = "ravager_";
    // 剪辑时长（秒），和 PA 索引一致；冲、踏的落地都在一两帧之间，统一 20 帧每秒拍。
    private static final Map<String, Double> CLIPS = Map.of(
            "ravager_surge", 1.8, "ravager_charge", 1.5, "ravager_toss", 1.1, "ravager_roar", 1.8,
            "ravager_gore", 1.5, "ravager_trample", 1.9);
    private static final List<String> ORDER = List.of("ravager_surge", "ravager_charge", "ravager_toss",
            "ravager_roar", "ravager_gore", "ravager_trample");
    private static final int FPS = 20;

    static final FramedClientCases FRAMED = new FramedClientCases() {
        @Override
        public boolean matches(String name) {
            return name.startsWith(PREFIX);
        }

        @Override
        public String animation(String name) {
            return name;
        }

        @Override
        public int frames(String name) {
            return (int) Math.round(CLIPS.get(name) * FPS) + 1;
        }

        @Override
        public double distance(String name) {
            // 劫掠兽身长近两格、高两格多，比铁傀儡再拉远一点，立起和扑出都要在画里。
            return 2.2;
        }

        @Override
        public boolean sideView() {
            return true;
        }

        @Override
        public LivingEntity create(Minecraft client, String name) {
            var type = BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.parse("minecraft:ravager")).orElseThrow();
            return (LivingEntity) type.create(client.level, MobAnimationClientTest.FIXTURE);
        }
    };

    private RavagerClientCases() { }

    static List<String> names() {
        return ORDER;
    }
}
