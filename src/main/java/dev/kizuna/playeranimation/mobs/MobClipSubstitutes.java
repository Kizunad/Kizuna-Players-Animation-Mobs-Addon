package dev.kizuna.playeranimation.mobs;

import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityType;

/**
 * 某些生物对通用剪辑有自己的版本：宿主照常按通用 ID 播放和停止，这里按实体类型换成那种生物自己的剪辑。
 * 傀儡是铁铸的，格挡和踉跄不能用类人共用的那几段（举臂硬挡护炉心、重物失衡滑半步），别的类人照旧。
 */
final class MobClipSubstitutes {
    private static final Map<String, String> GOLEM = Map.of(
            "guard_arms", "golem_guard",
            "guard_arms_hit", "golem_guard_hit",
            "guard_arms_lower", "golem_guard_lower",
            // 铜傀儡会搬东西，手里可能正好拿着能格挡的兵器；傀儡不会用兵器格挡，一律按自己的硬挡。
            "guard_weapon", "golem_guard",
            "guard_weapon_hit", "golem_guard_hit",
            "guard_weapon_lower", "golem_guard_lower",
            "status_stagger", "golem_stagger");
    // 铜傀儡躯干窄、手臂粗，两臂过身前交叉的几段按自己的比例另做（PA docs/animation-specs/golem_copper.md）；
    // 傀儡的两式也在这里换，宿主照旧按 golem_heave、golem_flood 请求。踉跄两臂甩开不交叉，和铁傀儡共用。
    private static final Map<String, String> COPPER_GOLEM = Map.ofEntries(
            Map.entry("guard_arms", "golem_copper_guard"),
            Map.entry("guard_arms_hit", "golem_copper_guard_hit"),
            Map.entry("guard_arms_lower", "golem_copper_guard_lower"),
            Map.entry("guard_weapon", "golem_copper_guard"),
            Map.entry("guard_weapon_hit", "golem_copper_guard_hit"),
            Map.entry("guard_weapon_lower", "golem_copper_guard_lower"),
            Map.entry("status_stagger", "golem_stagger"),
            Map.entry("golem_heave", "golem_copper_heave"),
            Map.entry("golem_flood", "golem_copper_flood"));
    private static final Map<String, Map<String, String>> BY_TYPE = Map.of(
            "minecraft:iron_golem", GOLEM,
            "minecraft:copper_golem", COPPER_GOLEM);

    private MobClipSubstitutes() {
    }

    static String resolve(EntityType<?> type, String animation) {
        Map<String, String> table = BY_TYPE.get(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
        // 空 ID 原样交给调用方的校验去拒。
        return table == null || animation == null ? animation : table.getOrDefault(animation, animation);
    }

    /** 测试用：某类生物的全部替换。 */
    static Map<String, String> table(String entityType) {
        return BY_TYPE.getOrDefault(entityType, Map.of());
    }
}
