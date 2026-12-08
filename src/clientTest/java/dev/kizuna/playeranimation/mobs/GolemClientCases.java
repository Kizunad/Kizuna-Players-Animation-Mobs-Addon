package dev.kizuna.playeranimation.mobs;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;

/** 傀儡的式、格挡、踉跄在原版铁傀儡、铜傀儡渲染器上逐帧拍，拼 GIF 验收傀儡几何（Kizuna-Meridian-Golem）。 */
final class GolemClientCases {
    private static final String PREFIX = "golem_";
    private static final List<String> TYPES = List.of("iron", "copper");
    // 剪辑时长（秒），和 PA 索引一致；短剪辑按 20 帧每秒拍，其余 10 帧每秒。
    private static final Map<String, Double> CLIPS = Map.of(
            "golem_heave", 3.0, "golem_flood", 2.7, "golem_guard", 2.5, "golem_guard_hit", 0.45,
            "golem_guard_lower", 0.6, "golem_stagger", 1.6);
    private static final List<String> ORDER = List.of("golem_heave", "golem_flood", "golem_guard",
            "golem_guard_hit", "golem_guard_lower", "golem_stagger");
    private static final double SHORT_CLIP = 1.0;
    // 铜傀儡按自己比例另做的几段（PA docs/animation-specs/golem_copper.md）；踉跄两种傀儡共用。
    private static final List<String> COPPER_VARIANTS = List.of("golem_heave", "golem_flood", "golem_guard",
            "golem_guard_hit", "golem_guard_lower");
    private static final List<String> CASES;

    static {
        List<String> cases = new ArrayList<>();
        for (String type : TYPES) {
            for (String clip : ORDER) {
                cases.add(PREFIX + type + "_" + clip.substring(PREFIX.length()));
            }
        }
        CASES = List.copyOf(cases);
    }

    static final FramedClientCases FRAMED = new FramedClientCases() {
        @Override
        public boolean matches(String name) {
            return GolemClientCases.matches(name);
        }

        @Override
        public String animation(String name) {
            return GolemClientCases.animation(name);
        }

        @Override
        public int frames(String name) {
            return GolemClientCases.frames(name);
        }

        @Override
        public double distance(String name) {
            return GolemClientCases.distance(name);
        }

        @Override
        public boolean sideView() {
            return false;
        }

        @Override
        public LivingEntity create(Minecraft client, String name) {
            return GolemClientCases.create(client, name);
        }
    };

    private GolemClientCases() { }

    static List<String> names() {
        return CASES;
    }

    static boolean matches(String name) {
        return name.startsWith(PREFIX);
    }

    private static String type(String name) {
        return name.substring(PREFIX.length(), name.indexOf('_', PREFIX.length()));
    }

    private static String clip(String name) {
        return PREFIX + name.substring(PREFIX.length() + type(name).length() + 1);
    }

    static String animation(String name) {
        String clip = clip(name);
        if (type(name).equals("copper") && COPPER_VARIANTS.contains(clip)) {
            return "golem_copper_" + clip.substring(PREFIX.length());
        }
        return clip;
    }

    static int frames(String name) {
        double duration = CLIPS.get(clip(name));
        int fps = duration < SHORT_CLIP ? 20 : 10;
        return (int) Math.round(duration * fps) + 1;
    }

    static float progress(String name, int frame) {
        return (float) frame / (frames(name) - 1);
    }

    /** 机位距离倍率：铁傀儡比玩家高一倍多，拉远；铜傀儡矮，拉近。 */
    static double distance(String name) {
        return type(name).equals("iron") ? 1.8 : 0.9;
    }

    static LivingEntity create(Minecraft client, String name) {
        var entityType = BuiltInRegistries.ENTITY_TYPE
                .getOptional(Identifier.parse("minecraft:" + type(name) + "_golem")).orElseThrow();
        return (LivingEntity) entityType.create(client.level, MobAnimationClientTest.FIXTURE);
    }
}
