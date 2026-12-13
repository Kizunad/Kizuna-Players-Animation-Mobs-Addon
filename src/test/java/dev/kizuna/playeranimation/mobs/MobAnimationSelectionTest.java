package dev.kizuna.playeranimation.mobs;

import dev.kizuna.playeranimation.mobs.MobAnimationSelection.ActionHand;
import dev.kizuna.playeranimation.mobs.MobAnimationSelection.Activity;
import dev.kizuna.playeranimation.mobs.MobAnimationSelection.Motion;
import dev.kizuna.playeranimation.mobs.MobAnimationSelection.Gait;
import dev.kizuna.playeranimation.mobs.MobAnimationSelection.Posture;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MobAnimationSelectionTest {
    private static final float WALK_SPEED = 0.3f;
    private static final float RUN_SPEED = 0.8f;

    @Test
    void movementAndPostureSelectDeliveredClips() {
        // 速度边界与特殊姿态共同决定底层，骑乘等状态必须压过奔跑。
        assertBase("stance_idle", new Motion(Posture.STANDING, 0, Gait.NATURAL));
        assertBase("walk", new Motion(Posture.STANDING, WALK_SPEED, Gait.NATURAL));
        assertBase("run", new Motion(Posture.STANDING, RUN_SPEED, Gait.NATURAL));
        assertBase("run", new Motion(Posture.STANDING, WALK_SPEED, Gait.SPRINTING));
        assertBase("sneak", new Motion(Posture.SNEAKING, 0, Gait.NATURAL));
        assertBase("sneak_walk", new Motion(Posture.SNEAKING, WALK_SPEED, Gait.NATURAL));
        var special = Map.of(Posture.SWIMMING, "swim", Posture.RIDING, "ride",
                Posture.SLEEPING, "sleep", Posture.CLIMBING, "climb");
        special.forEach((posture, clip) -> assertBase(clip, new Motion(posture, RUN_SPEED, Gait.SPRINTING)));
    }

    @Test
    void vanillaActionsUseOwnClipsAndPreserveMovement() {
        // 施法按法术、举斧、递货各用专属剪辑，不再借玩家蓄力、三叉戟蓄力和通用使用物品；副手挥砍不能误用主手模板。
        var actions = new java.util.HashMap<Activity, String>(Map.of(Activity.ATTACK, "attack_main",
                Activity.AXE_READY, "illager_vindicator_axe_ready",
                Activity.CROSSBOW_CHARGE, "crossbow_charge", Activity.CROSSBOW_HOLD, "crossbow_hold",
                Activity.BOW, "bow_draw", Activity.DRINK, "drink",
                Activity.TRADE, "merchant_hand_over", Activity.HURT, "block_one_hand_hit", Activity.NONE, ""));
        actions.putAll(Map.of(Activity.CAST_FANGS, "illager_evoker_fangs", Activity.CAST_SUMMON, "illager_evoker_summon",
                Activity.CAST_WOLOLO, "illager_evoker_wololo", Activity.CAST_MIRROR, "illager_illusioner_mirror",
                Activity.CAST_BLIND, "illager_illusioner_blind"));
        Motion motion = new Motion(Posture.STANDING, WALK_SPEED, Gait.NATURAL);
        actions.forEach((activity, clip) -> {
            var selection = MobAnimationSelection.select(motion, activity, ActionHand.MAIN);
            assertEquals(clip, selection.action());
            assertEquals("walk", selection.base());
        });
        long distinct = actions.values().stream().filter(clip -> !clip.isEmpty()).distinct().count();
        assertEquals(actions.size() - 1, distinct, "每种动作各有自己的剪辑");
        assertEquals("attack_off", MobAnimationSelection.select(motion, Activity.ATTACK, ActionHand.OFF).action());
        assertEquals("drink_off", MobAnimationSelection.select(motion, Activity.DRINK, ActionHand.OFF).action());
    }

    @Test
    void vanillaSpellIdsSelectEvokerAndIllusionerCasts() {
        // 编号同原版 IllagerSpell：1 召唤恼鬼、2 尖牙、3 变色、4 隐身分身、5 致盲；没同步到编号时按施法者取。
        assertEquals(Activity.CAST_SUMMON, MobAnimationSelection.spell(1, false));
        assertEquals(Activity.CAST_FANGS, MobAnimationSelection.spell(2, false));
        assertEquals(Activity.CAST_WOLOLO, MobAnimationSelection.spell(3, false));
        assertEquals(Activity.CAST_MIRROR, MobAnimationSelection.spell(4, true));
        assertEquals(Activity.CAST_BLIND, MobAnimationSelection.spell(5, true));
        assertEquals(Activity.CAST_FANGS, MobAnimationSelection.spell(0, false));
        assertEquals(Activity.CAST_MIRROR, MobAnimationSelection.spell(0, true));
    }

    @Test
    void holdClipsPlayEnterOnceThenWrapInsideTheLoop() {
        // 进入段只播一遍；之后的进度一直落在 loop_region 里，回绕点前后相接。
        var clip = MobAnimationSelection.VINDICATOR_AXE_READY;
        float total = clip.totalSeconds();
        assertEquals(0, MobAnimationSelection.holdProgress(0, clip), 1e-6);
        assertEquals(0.25f / total, MobAnimationSelection.holdProgress(5, clip), 1e-6);
        for (int tick = 12; tick < 400; tick++) {
            float seconds = MobAnimationSelection.holdProgress(tick, clip) * total;
            assertTrue(seconds >= clip.enterSeconds() - 1e-4 && seconds <= total + 1e-4, "第 " + tick + " tick 落在循环段外");
        }
        assertEquals(MobAnimationSelection.holdProgress(13, clip), MobAnimationSelection.holdProgress(53, clip), 1e-5);
    }

    private static void assertBase(String clip, Motion motion) {
        // 只验证公开选择结果，不依赖 Minecraft 客户端或内部播放器。
        assertEquals(clip, MobAnimationSelection.select(motion, Activity.NONE, ActionHand.MAIN).base());
    }
}
