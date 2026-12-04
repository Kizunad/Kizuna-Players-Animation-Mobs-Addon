package dev.kizuna.playeranimation.mobs;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MobIdlePosesTest {
    private static final String ROOT = "assets/kizuna_players_animation/";
    private static final int DRAWS = 64;
    private static final List<String> POSES = List.of("akimbo", "arms_crossed", "squat", "hands_behind", "lean_counter");
    private static final List<String> CAMPFIRE = List.of("campfire_sit_down", "campfire_warm_loop",
            "campfire_hands_in_sleeves", "campfire_sleeves_loop", "campfire_stand_up", "campfire_stand_up_quick");

    @Test
    void everyIndexedClipHasItsLengthRoundedUpToTicks() throws IOException {
        // 控制器排段的时长全从 PA 索引读：每段都要读得出，且等于剪辑 animation_length 向上取整到 tick。
        var index = JsonParser.parseReader(reader("player_anim_index.json")).getAsJsonObject();
        int checked = 0;
        for (var element : index.getAsJsonArray("animations")) {
            var entry = element.getAsJsonObject();
            String id = entry.get("id").getAsString();
            assertTrue(MobClipIndex.has(id), id);
            var animations = JsonParser.parseReader(reader(entry.get("file").getAsString())).getAsJsonObject()
                    .getAsJsonObject("animations");
            var clip = animations.getAsJsonObject("animation.kizuna_players_animation.player." + id);
            assertNotNull(clip, id);
            BigDecimal seconds = clip.get("animation_length").getAsBigDecimal();
            assertEquals(MobClipIndex.ticksOf(seconds), MobClipIndex.ticks(id).orElseThrow(), id);
            checked++;
        }
        assertTrue(checked > 0, "索引是空的");
    }

    @Test
    void builtInPosesAndCampfireAreAllInTheIndexForBothSkeletons() {
        // 本附属自带的通用池、柜台和火边各段，玩家版和村民骨架版都要在索引里，而且两版一样长。
        for (String pose : POSES) {
            for (String clip : List.of(MobIdlePoses.enter(pose), MobIdlePoses.loop(pose), MobIdlePoses.exit(pose))) {
                assertSameLength(clip);
            }
        }
        CAMPFIRE.forEach(MobIdlePosesTest::assertSameLength);
        // 和改成读索引之前写死的刻数一致：站姿进 10、出 9，坐下 24、起身 20、快版 15、收袖 16。
        assertEquals(10, MobClipIndex.ticks("idle_akimbo_enter").orElseThrow());
        assertEquals(9, MobClipIndex.ticks("idle_akimbo_exit").orElseThrow());
        assertEquals(24, MobClipIndex.ticks("campfire_sit_down").orElseThrow());
        assertEquals(20, MobClipIndex.ticks("campfire_stand_up").orElseThrow());
        assertEquals(15, MobClipIndex.ticks("campfire_stand_up_quick").orElseThrow());
        assertEquals(16, MobClipIndex.ticks("campfire_hands_in_sleeves").orElseThrow());
    }

    @Test
    void clipsOutsideTheIndexAreReportedMissing() {
        assertFalse(MobClipIndex.has("gesture_no_such_clip"));
        assertTrue(MobClipIndex.ticks("gesture_no_such_clip").isEmpty());
    }

    @Test
    void namingConventionForWorkAndGestures() {
        assertEquals("idle_seer_divine_enter", MobIdlePoses.enter("seer_divine"));
        assertEquals("idle_seer_divine", MobIdlePoses.loop("seer_divine"));
        assertEquals("idle_seer_divine_exit", MobIdlePoses.exit("seer_divine"));
        assertEquals("idle_seer_divine_exit_quick", MobIdlePoses.quickExit("seer_divine"));
        assertEquals("gesture_sleeve_pinch", MobIdlePoses.gesture("sleeve_pinch"));
    }

    @Test
    void choiceNeverRepeatsThePreviousPoseWhenThereIsAnother() {
        var pool = List.of("akimbo", "arms_crossed", "squat", "hands_behind");
        for (int draw = -DRAWS; draw < DRAWS; draw++) {
            assertNotEquals("squat", MobIdlePoses.choose(pool, "squat", draw));
        }
        // 只指定了一种就一直是它。
        for (int draw = -DRAWS; draw < DRAWS; draw++) {
            assertEquals("arms_crossed", MobIdlePoses.choose(List.of("arms_crossed"), "arms_crossed", draw));
        }
    }

    private static void assertSameLength(String clip) {
        int player = MobClipIndex.ticks(clip).orElseThrow(() -> new AssertionError("索引里没有 " + clip));
        int robed = MobClipIndex.ticks(clip + "_robed").orElseThrow(() -> new AssertionError("索引里没有 " + clip + "_robed"));
        assertEquals(player, robed, clip);
    }

    private static InputStreamReader reader(String path) {
        var stream = MobIdlePosesTest.class.getClassLoader().getResourceAsStream(ROOT + path);
        assertNotNull(stream, "PA 没有打包 " + path);
        return new InputStreamReader(stream, StandardCharsets.UTF_8);
    }
}
