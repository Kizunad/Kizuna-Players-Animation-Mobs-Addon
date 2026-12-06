package dev.kizuna.playeranimation.mobs;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MobClipSubstitutesTest {
    private static final Set<String> SHARED = Set.of("guard_arms", "guard_arms_hit", "guard_arms_lower",
            "guard_weapon", "guard_weapon_hit", "guard_weapon_lower", "status_stagger");
    private static final String INDEX = "assets/kizuna_players_animation/player_anim_index.json";

    @Test
    void golemsReplaceEverySharedGuardAndStaggerClipWithTheirOwn() throws IOException {
        // 两种傀儡都不许落回类人共用的格挡、踉跄剪辑，换上的剪辑都在 PA 随附索引里。
        Set<String> delivered = packagedIds();
        for (String type : Set.of("minecraft:iron_golem", "minecraft:copper_golem")) {
            var table = MobClipSubstitutes.table(type);
            assertTrue(table.keySet().containsAll(SHARED), type);
            table.values().forEach(clip -> {
                assertTrue(clip.startsWith("golem_"), clip);
                assertTrue(delivered.contains(clip), "PA 索引里没有 " + clip);
            });
        }
    }

    @Test
    void copperGolemPlaysItsOwnProportionedVariantsWhereArmsCross() {
        // 铁傀儡的两式不换；铜傀儡两式和格挡三段换成自己的变体，踉跄共用。
        var iron = MobClipSubstitutes.table("minecraft:iron_golem");
        var copper = MobClipSubstitutes.table("minecraft:copper_golem");
        assertEquals(SHARED, iron.keySet());
        assertEquals("golem_copper_heave", copper.get("golem_heave"));
        assertEquals("golem_copper_flood", copper.get("golem_flood"));
        for (String clip : Set.of("guard_arms", "guard_arms_hit", "guard_arms_lower")) {
            assertEquals(iron.get(clip).replace("golem_", "golem_copper_"), copper.get(clip), clip);
        }
        assertEquals("golem_stagger", copper.get("status_stagger"));
    }

    @Test
    void clippingCheckListCoversEverySubstitutedClip() throws IOException {
        // check 任务的穿模清单（scripts/mob_clipping_cases.json）要盖住替换表里每一段，新加替换剪辑漏进清单就报。
        var mobs = JsonParser.parseString(Files.readString(Path.of("scripts/mob_clipping_cases.json")))
                .getAsJsonObject().getAsJsonObject("mobs");
        for (String type : Set.of("minecraft:iron_golem", "minecraft:copper_golem")) {
            String mob = type.substring("minecraft:".length());
            assertTrue(mobs.has(mob), "穿模清单没有 " + mob);
            Set<String> listed = new HashSet<>();
            mobs.getAsJsonObject(mob).getAsJsonArray("clips").forEach(clip -> listed.add(clip.getAsString()));
            MobClipSubstitutes.table(type).values()
                    .forEach(clip -> assertTrue(listed.contains(clip), mob + " 的穿模清单漏了 " + clip));
        }
    }

    @Test
    void otherMobsKeepTheSharedClips() {
        // 别的类人照旧：没有登记的类型一个也不换。
        assertTrue(MobClipSubstitutes.table("minecraft:zombie").isEmpty());
        assertTrue(MobClipSubstitutes.table("minecraft:villager").isEmpty());
    }

    /** 单测里没有 Fabric 加载器，直接从类路径读 PA 打包的动画索引。 */
    private static Set<String> packagedIds() throws IOException {
        var stream = MobClipSubstitutesTest.class.getClassLoader().getResourceAsStream(INDEX);
        assertNotNull(stream, "PA 没有打包 " + INDEX);
        Set<String> ids = new HashSet<>();
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("animations")
                    .forEach(entry -> ids.add(entry.getAsJsonObject().get("id").getAsString()));
        }
        return ids;
    }
}
