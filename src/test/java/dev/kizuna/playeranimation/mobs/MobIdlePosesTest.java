package dev.kizuna.playeranimation.mobs;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MobIdlePosesTest {
    private static final String ROOT = "assets/kizuna_players_animation/";
    private static final int DRAWS = 64;
    private static final int PEOPLE = 2000;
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
    void builtInCalmGuardTalkAndCampfireClipsExistForBothSkeletons() {
        // 本附属自带的平和待机（垂手站和五种姿态的进、循环、出）、抬拳放拳、说话手势、火边各段：玩家版和村民骨架版都要在索引里，
        // 而且两版一样长（同一份排段两种骨架都对得上）。
        List<String> clips = new ArrayList<>(CAMPFIRE);
        clips.add(MobIdlePoses.calmLoop(MobIdlePoses.HANDS_DOWN));
        for (String calm : MobIdlePoses.CALM_CHOICES) {
            clips.addAll(List.of(MobIdlePoses.calmEnter(calm), MobIdlePoses.calmLoop(calm), MobIdlePoses.calmExit(calm)));
        }
        clips.addAll(List.of("calm_guard_up", "calm_guard_down"));
        MobIdlePoses.TALK_GESTURES.forEach(name -> clips.add(MobIdlePoses.gesture(name)));
        clips.forEach(MobIdlePosesTest::assertSameLength);
        // 和改成读索引之前写死的刻数一致：坐下 24、起身 20、快版 15、收袖 16。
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
    void namingConventionForWorkCalmAndGestures() {
        assertEquals("idle_seer_divine_enter", MobIdlePoses.enter("seer_divine"));
        assertEquals("idle_seer_divine", MobIdlePoses.loop("seer_divine"));
        assertEquals("idle_seer_divine_exit", MobIdlePoses.exit("seer_divine"));
        assertEquals("idle_seer_divine_exit_quick", MobIdlePoses.quickExit("seer_divine"));
        assertEquals("gesture_sleeve_pinch", MobIdlePoses.gesture("sleeve_pinch"));
        assertEquals("calm_belt_enter", MobIdlePoses.calmEnter("belt"));
        assertEquals("calm_belt", MobIdlePoses.calmLoop("belt"));
        assertEquals("calm_belt_exit", MobIdlePoses.calmExit("belt"));
    }

    @Test
    void choiceNeverRepeatsThePreviousPoseWhenThereIsAnother() {
        var pool = List.of("lean_counter", "squat");
        for (int draw = -DRAWS; draw < DRAWS; draw++) {
            assertNotEquals("squat", MobIdlePoses.choose(pool, "squat", draw));
        }
        // 只指定了一种就一直是它。
        for (int draw = -DRAWS; draw < DRAWS; draw++) {
            assertEquals("lean_counter", MobIdlePoses.choose(List.of("lean_counter"), "lean_counter", draw));
        }
    }

    @Test
    void everyoneGetsTwoStableCalmPosesSpreadOverTheVillage() {
        // 没指定姿态的人按 UUID 取两种不同的；同一个人每次都一样；一村人散在五种里，不全村一个样。
        var counts = new HashMap<String, Integer>();
        var random = new Random(7);
        for (int person = 0; person < PEOPLE; person++) {
            var id = new UUID(random.nextLong(), random.nextLong());
            var calms = MobIdlePoses.assigned(id);
            assertEquals(2, calms.size());
            assertNotEquals(calms.get(0), calms.get(1));
            assertEquals(calms, MobIdlePoses.assigned(new UUID(id.getMostSignificantBits(), id.getLeastSignificantBits())));
            calms.forEach(calm -> counts.merge(calm, 1, Integer::sum));
        }
        assertEquals(MobIdlePoses.CALM_CHOICES.size(), counts.size());
        for (var count : counts.values()) {
            // 每种约占 2/5（一人两种）；各种至少一成半，说明没有偏到某几种。
            assertTrue(count > PEOPLE * 0.15 * 2, counts.toString());
        }
    }

    @Test
    void calmPosesTakeTurnsAndASingleOneStays() {
        var two = List.of("akimbo", "sleeves");
        assertEquals("akimbo", MobIdlePoses.nextCalm(two, null));
        assertEquals("sleeves", MobIdlePoses.nextCalm(two, "akimbo"));
        assertEquals("akimbo", MobIdlePoses.nextCalm(two, "sleeves"));
        assertEquals("belt", MobIdlePoses.nextCalm(List.of("belt"), "belt"));
        // 只指定了垂手站的一直垂手站着。
        assertNull(MobIdlePoses.nextCalm(List.of(MobIdlePoses.HANDS_DOWN), null));
    }

    @Test
    void leftoverSpeedCountsAsWalkingOnlyWithAi() {
        double still = 0;
        double shoved = 4 * MobIdlePoses.MOVING_STEP * MobIdlePoses.MOVING_STEP;
        assertTrue(MobIdlePoses.walking(false, shoved, true), "有 AI、有速度的在走");
        assertTrue(MobIdlePoses.walking(false, still, false), "有 AI、离地的不算站定");
        assertFalse(MobIdlePoses.walking(false, still, true), "有 AI、站定的不在走");
        // 关了 AI 的推不动，速度留着不消，着地标记也不更新：都不算在走。
        assertFalse(MobIdlePoses.walking(true, shoved, true));
        assertFalse(MobIdlePoses.walking(true, shoved, false));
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
