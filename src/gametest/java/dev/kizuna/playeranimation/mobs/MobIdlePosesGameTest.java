package dev.kizuna.playeranimation.mobs;

import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.npc.villager.Villager;

public final class MobIdlePosesGameTest {
    private static final BlockPos SPOT = new BlockPos(1, 1, 1);
    private static final BlockPos FAR = new BlockPos(3, 1, 3);
    // 剧本演员到场 1 s 后摆专门活计，站姿进入段 12 tick、坐下 24 tick；留几 tick 余量再检查。
    private static final int STANDING_HELD = 40;
    private static final int SEATED_WARMING = 60;
    private static final int SLEEVES_SETTLED = 20;
    // 有 AI 的村民生成时可能在半空，落地一秒后再逐 tick 查。
    private static final int LANDED = 20;
    // 到场两三 tick 就该在平和待机里。
    private static final int SETTLED = 3;
    // 没活计的演员先垂手站 3 s，再进自己的平和姿态。
    private static final int OWN_POSE_HELD = 100;
    // 挨打后 3 s 内算打斗，再 3 s 没事才放拳。
    private static final int COMBAT_AFTER_HIT = 60;
    private static final int GENERIC_TIMEOUT = 300;
    private static final int GENERIC_WATCHED = GENERIC_TIMEOUT - 20;
    private static final int SCRIPTED_TIMEOUT = 220;
    private static final float HIT = 1;
    // 玩家挤过来那一下给的水平速度，和被挤后再看多久。
    private static final double SHOVE = 0.1;
    private static final int SHOVED_WATCHED = 60;
    // 测试用的剪辑长度（只登记给 MobClipIndex，不进 PA 的索引）；剧本演员到场 20 tick 后开始摆。
    private static final int TEST_GESTURE = 12;
    // 手势到场后一两 tick 才起播，播完再留几 tick 查接上了哪一段。
    private static final int GESTURE_SETTLED = 6;
    private static final int TEST_ENTER = 7;
    private static final int TEST_LOOP = 40;
    private static final int TEST_EXIT = 8;
    private static final int TEST_QUICK = 5;
    private static final int SCRIPTED_START = 21;
    private static final float TURN = 90;

    // ------------------------------------------------------------------ 平和待机

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void scriptedActorStandsCalmNotInGuard(GameTestHelper context) {
        // 剧情请来、关了 AI、什么标签都没打的村民：到场就是平和站姿，不是拳架（自动层的 stance_idle 被盖住）。
        var villager = actor(context);
        context.runAtTickTime(SETTLED, () -> {
            assertCalm(context, villager, "calm_hands_down_robed");
            context.succeed();
        });
    }

    @GameTest(maxTicks = GENERIC_TIMEOUT)
    public void stillVillagerNeverShowsTheGuard(GameTestHelper context) {
        // 有 AI 的村民站定：每一 tick 都在播某一段平和待机（垂手、或进出、摆着自己的姿态），没有一 tick 空着露出拳架。
        var villager = context.spawn(EntityTypes.VILLAGER, SPOT);
        villager.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
        // 收尾也放在这同一个每 tick 回调里：另起 runAtTickTime 收尾的话，同一 tick 两个回调先后不定，
        // 先收尾就会把村民清走，后跑的检查读到「没登记」。
        int[] watched = {0};
        context.onEachTick(() -> {
            if (villager.tickCount > LANDED && villager.onGround()) {
                assertCalm(context, villager, null);
            }
            if (++watched[0] == GENERIC_WATCHED) {
                context.succeed();
            }
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void hitRaisesGuardAndCalmsDownLater(GameTestHelper context) {
        // 被打：同一 tick 抬拳；抬完停下本控制器，露出拳架；没人再打、没目标一阵后放拳，回到平和站姿。
        var villager = actor(context);
        int up = MobClipIndex.ticks("calm_guard_up_robed").orElseThrow();
        int down = MobClipIndex.ticks("calm_guard_down_robed").orElseThrow();
        context.runAtTickTime(SETTLED, () -> {
            villager.hurtServer(context.getLevel(), context.getLevel().damageSources().generic(), HIT);
            context.assertTrue(playing(villager).equals(List.of("calm_guard_up_robed")),
                    "挨打的同一 tick 没有抬拳，实际 " + playing(villager) + state(villager));
        });
        context.runAtTickTime(SETTLED + up + 2, () -> context.assertTrue(
                playing(villager).isEmpty() && MobIdlePoses.stay(villager).phase == MobIdlePoses.Phase.FIGHTING,
                "抬完拳没有交给拳架，实际 " + playing(villager) + state(villager)));
        context.runAtTickTime(SETTLED + COMBAT_AFTER_HIT + MobIdlePoses.CALM_DOWN_TICKS + down + 6, () -> {
            assertCalm(context, villager, "calm_hands_down_robed");
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void targetHoldsGuardUntilItIsGone(GameTestHelper context) {
        // 约打：有目标就一直是拳架（打斗的那一层），目标撤了一阵才放拳回平和。
        var fighter = actor(context);
        var opponent = context.spawnWithNoFreeWill(EntityTypes.VILLAGER, FAR);
        opponent.setNoAi(true /* noAi */);
        int down = MobClipIndex.ticks("calm_guard_down_robed").orElseThrow();
        context.runAtTickTime(SETTLED, () -> fighter.setTarget(opponent));
        context.runAtTickTime(SETTLED + 40, () -> {
            context.assertTrue(playing(fighter).isEmpty(),
                    "有目标时还在播平和待机，实际 " + playing(fighter) + state(fighter));
            fighter.setTarget(null);
        });
        context.runAtTickTime(SETTLED + 40 + MobIdlePoses.CALM_DOWN_TICKS + 2, () -> context.assertTrue(
                playing(fighter).equals(List.of("calm_guard_down_robed")),
                "目标撤了没有放拳，实际 " + playing(fighter) + state(fighter)));
        context.runAtTickTime(SETTLED + 40 + MobIdlePoses.CALM_DOWN_TICKS + down + 4, () -> {
            assertCalm(context, fighter, "calm_hands_down_robed");
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void assignedPoseIsEnteredFromHandsDownAndHeld(GameTestHelper context) {
        // 剧情指定背手的人：从垂手站进背手，只指定一种就一直背着手。
        var villager = actor(context);
        villager.addTag(MobIdlePoses.CALM_PREFIX + "hands_behind");
        context.runAtTickTime(OWN_POSE_HELD, () -> {
            context.assertTrue(playing(villager).equals(List.of("calm_hands_behind_robed")),
                    "没有背手，实际 " + playing(villager) + state(villager));
            context.assertTrue(MobIdlePoses.stay(villager).until == Long.MAX_VALUE, "只指定一种姿态时不该到点换");
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void oldStandingPoseTagsAreTakenByCalmPoses(GameTestHelper context) {
        // 旧的 idle.arms_crossed（老剪辑锚在拳架上）改由平和姿态的抱臂接。
        var villager = actor(context);
        villager.addTag(MobIdlePoses.TAG_PREFIX + "arms_crossed");
        context.runAtTickTime(OWN_POSE_HELD, () -> {
            context.assertTrue(playing(villager).equals(List.of("calm_arms_folded_robed")),
                    "旧标签没有换成平和抱臂，实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void talkGesturesThenReturnsToOwnPose(GameTestHelper context) {
        // 搭话：从叉腰收回垂手站，播一个说话手势，说完再叉回腰。
        var villager = actor(context);
        villager.addTag(MobIdlePoses.CALM_PREFIX + "akimbo");
        int exit = MobClipIndex.ticks("calm_akimbo_exit_robed").orElseThrow();
        int enter = MobClipIndex.ticks("calm_akimbo_enter_robed").orElseThrow();
        int longest = MobIdlePoses.TALK_GESTURES.stream()
                .mapToInt(name -> MobClipIndex.ticks("gesture_" + name + "_robed").orElseThrow()).max().orElseThrow();
        context.runAtTickTime(OWN_POSE_HELD, () -> {
            context.assertTrue(playing(villager).equals(List.of("calm_akimbo_robed")),
                    "没有叉腰，实际 " + playing(villager) + state(villager));
            villager.addTag(MobIdlePoses.TALK_TAG);
        });
        context.runAtTickTime(OWN_POSE_HELD + 2, () -> context.assertTrue(
                playing(villager).equals(List.of("calm_akimbo_exit_robed")),
                "搭话没有先收手，实际 " + playing(villager) + state(villager)));
        context.runAtTickTime(OWN_POSE_HELD + exit + 3, () -> context.assertTrue(
                playing(villager).size() == 1 && playing(villager).getFirst().startsWith("gesture_talk_"),
                "收手后没有说话手势，实际 " + playing(villager) + state(villager)));
        context.runAtTickTime(OWN_POSE_HELD + exit + longest + enter + 4, () -> {
            context.assertTrue(playing(villager).equals(List.of("calm_akimbo_robed")),
                    "说完没有回到叉腰，实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void talkWithAGestureInTheSameTickPlaysOnlyThatGesture(GameTestHelper context) {
        // 剧情给东西那一下：同一 tick 打交谈和手势，只播点名的手势，不再加说话手势；播完回垂手站。
        MobClipIndex.registerForTest("gesture_test_give_robed", TEST_GESTURE);
        var villager = actor(context);
        context.runAtTickTime(SETTLED, () -> {
            villager.addTag(MobIdlePoses.TALK_TAG);
            villager.addTag(MobIdlePoses.GESTURE_PREFIX + "test_give");
        });
        context.runAtTickTime(SETTLED + 2, () -> context.assertTrue(
                playing(villager).equals(List.of("gesture_test_give_robed")),
                "没有播点名的手势，实际 " + playing(villager) + state(villager)));
        context.runAtTickTime(SETTLED + TEST_GESTURE + 3, () -> {
            assertCalm(context, villager, "calm_hands_down_robed");
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void playerSkeletonActorUsesPlayerClips(GameTestHelper context) {
        // 穿专属皮肤（客户端按玩家几何画）的剧情人物播玩家版；不是村民的要打平和标签才管，灾厄村民用村民骨架版。
        var trader = context.spawnWithNoFreeWill(EntityTypes.WANDERING_TRADER, SPOT);
        trader.setNoAi(true /* noAi */);
        trader.addTag(MobIdlePoses.PLAYER_SKELETON_TAG);
        var swordsman = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, FAR);
        swordsman.setNoAi(true /* noAi */);
        swordsman.addTag(MobIdlePoses.CALM_TAG);
        context.runAtTickTime(SETTLED, () -> {
            assertCalm(context, trader, "calm_hands_down");
            assertCalm(context, swordsman, "calm_hands_down_robed");
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void untaggedMonsterIsLeftAlone(GameTestHelper context) {
        // 没打标签的灾厄村民、僵尸不归平和待机管，照旧是自动层的拳架。
        var pillager = context.spawnWithNoFreeWill(EntityTypes.PILLAGER, SPOT);
        pillager.setNoAi(true /* noAi */);
        context.runAtTickTime(SETTLED + 2, () -> {
            context.assertTrue(playing(pillager).isEmpty() && MobIdlePoses.stay(pillager) == null,
                    "没标签的也管了，实际 " + playing(pillager) + state(pillager));
            context.succeed();
        });
    }

    // ------------------------------------------------------------------ 专门活计

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void specifiedWorkIsTheOnlyOneUsed(GameTestHelper context) {
        // 剧情指定撑柜台的摊主只撑柜台，而且一直撑着。
        var villager = scripted(context, "lean_counter");
        context.runAtTickTime(STANDING_HELD, () -> {
            context.assertTrue(playing(villager).equals(List.of("idle_lean_counter_robed")),
                    "指定撑柜台的演员摆了别的，实际 " + playing(villager) + state(villager));
            context.assertTrue(MobIdlePoses.stay(villager).until == Long.MAX_VALUE, "只指定一种活计时不该到点换");
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void workHandedToASettledStanderStartsAtOnce(GameTestHelper context) {
        // 铁匠半路停下、垂手站定了，再到砧前改派磨刀：站定的姿态没有到点，活计也要马上摆上。
        var smith = actor(context);
        var folder = actor(context);
        smith.addTag(MobIdlePoses.CALM_PREFIX + MobIdlePoses.HANDS_DOWN);
        folder.addTag(MobIdlePoses.CALM_PREFIX + "arms_folded");
        context.runAtTickTime(OWN_POSE_HELD, () -> {
            for (var stander : List.of(smith, folder)) {
                context.assertTrue(MobIdlePoses.stay(stander).until == Long.MAX_VALUE, "还没站定" + state(stander));
                stander.removeTag(MobIdlePoses.CALM_PREFIX + MobIdlePoses.HANDS_DOWN);
                stander.removeTag(MobIdlePoses.CALM_PREFIX + "arms_folded");
                stander.addTag(MobIdlePoses.TAG_PREFIX + "lean_counter");
            }
        });
        context.runAtTickTime(OWN_POSE_HELD + STANDING_HELD, () -> {
            for (var stander : List.of(smith, folder)) {
                context.assertTrue(playing(stander).equals(List.of("idle_lean_counter_robed")),
                        "站定以后派的活计没摆上，实际 " + playing(stander) + state(stander));
            }
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void workHandedMidPoseDoesNotWaitForThePoseToExpire(GameTestHelper context) {
        // 没指定姿态、两种轮着换的人（馆主教剑）：姿态才摆到一半就派了活计，收了姿态马上去摆，不等它到点。
        var master = actor(context);
        context.runAtTickTime(OWN_POSE_HELD, () -> {
            var stay = MobIdlePoses.stay(master);
            context.assertTrue(stay.until > context.getLevel().getGameTime() + STANDING_HELD
                    && stay.until < Long.MAX_VALUE, "这时不在轮换的姿态里" + state(master));
            master.addTag(MobIdlePoses.TAG_PREFIX + "lean_counter");
        });
        context.runAtTickTime(OWN_POSE_HELD + STANDING_HELD, () -> {
            context.assertTrue(playing(master).equals(List.of("idle_lean_counter_robed")),
                    "刚派的活计没摆上，实际 " + playing(master) + state(master));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void hitStopsWorkInTheSameTick(GameTestHelper context) {
        // 摆着没有快版退出段的活计挨打：同一 tick 停下，露出拳架。
        var villager = scripted(context, "lean_counter");
        context.runAtTickTime(STANDING_HELD, () -> {
            context.assertTrue(playing(villager).contains("idle_lean_counter_robed"),
                    "撑柜台没有进入循环，实际 " + playing(villager) + state(villager));
            villager.hurtServer(context.getLevel(), context.getLevel().damageSources().generic(), HIT);
            context.assertTrue(playing(villager).isEmpty(),
                    "挨打的同一 tick 没有收手，实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void hitWhileSeatedStandsUpQuickly(GameTestHelper context) {
        var villager = scripted(context, "campfire");
        context.runAtTickTime(SEATED_WARMING, () -> {
            context.assertTrue(playing(villager).contains("campfire_warm_loop_robed"),
                    "没有坐下烤火，实际 " + playing(villager) + state(villager));
            villager.hurtServer(context.getLevel(), context.getLevel().damageSources().generic(), HIT);
            context.assertTrue(playing(villager).equals(List.of("campfire_stand_up_quick_robed")),
                    "坐着挨打的同一 tick 没有快版起身，实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void shovedWhileSeatedStaysSeated(GameTestHelper context) {
        // 坐着的剧情人物被玩家挤一下：没有 AI，挤不动，那点速度也一直留着；照样坐着烤火，不站起来。
        var villager = scripted(context, "campfire");
        context.runAtTickTime(SEATED_WARMING, () -> {
            context.assertTrue(playing(villager).contains("campfire_warm_loop_robed"),
                    "没有坐下烤火，实际 " + playing(villager) + state(villager));
            villager.push(SHOVE, 0, 0);
        });
        for (int later : new int[] {1, SHOVED_WATCHED}) {
            context.runAtTickTime(SEATED_WARMING + later, () -> {
                double speed = villager.getDeltaMovement().horizontalDistance();
                context.assertTrue(later > 1 || speed > MobIdlePoses.MOVING_STEP, "这一下没推出速度，只有 " + speed);
                context.assertTrue(MobIdlePoses.seated(villager) && playing(villager).contains("campfire_warm_loop_robed"),
                        "被挤后 " + later + " 刻没坐着，速度 " + speed + "，实际 " + playing(villager) + state(villager));
                if (later == SHOVED_WATCHED) {
                    context.succeed();
                }
            });
        }
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void tradingWhileSeatedTucksHandsIntoSleeves(GameTestHelper context) {
        // 坐在火边的交易时收手入袖，抱着袖接着坐。
        var villager = scripted(context, "campfire");
        var customer = context.makeMockServerPlayerInLevel();
        context.runAtTickTime(SEATED_WARMING, () -> villager.setTradingPlayer(customer));
        context.runAtTickTime(SEATED_WARMING + 1, () -> context.assertTrue(
                playing(villager).equals(List.of("campfire_hands_in_sleeves_robed")),
                "坐着被交易打断没有收手入袖，实际 " + playing(villager) + state(villager)));
        context.runAtTickTime(SEATED_WARMING + SLEEVES_SETTLED, () -> {
            context.assertTrue(playing(villager).equals(List.of("campfire_sleeves_loop_robed")),
                    "收手入袖后没有抱袖坐，实际 " + playing(villager) + state(villager));
            villager.setTradingPlayer(null);
            context.getLevel().getServer().getPlayerList().remove(customer);
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void talkTagWhileSeatedTucksHandsIntoSleeves(GameTestHelper context) {
        // 剧情对话用一次性标签打断：读到就移除，坐着的收手入袖。
        var villager = scripted(context, "campfire");
        context.runAtTickTime(SEATED_WARMING, () -> villager.addTag(MobIdlePoses.TALK_TAG));
        context.runAtTickTime(SEATED_WARMING + 1, () -> {
            context.assertTrue(playing(villager).equals(List.of("campfire_hands_in_sleeves_robed")),
                    "交谈标签没有让坐着的收手入袖，实际 " + playing(villager) + state(villager));
            context.assertTrue(!villager.entityTags().contains(MobIdlePoses.TALK_TAG), "交谈标签没有被读走");
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void gestureOverWorkResumesTheLoopAndLocksFacing(GameTestHelper context) {
        // 摆着活计时点名一个手势：盖在循环上播，长度按索引；期间朝向锁在开始那刻；播完接回循环，不退出。
        MobClipIndex.registerForTest("gesture_test_nod_robed", TEST_GESTURE);
        var villager = scripted(context, "lean_counter");
        float[] facing = new float[1];
        context.runAtTickTime(STANDING_HELD, () -> {
            facing[0] = villager.getYRot();
            villager.addTag(MobIdlePoses.GESTURE_PREFIX + "test_nod");
        });
        context.runAtTickTime(STANDING_HELD + 2, () -> {
            context.assertTrue(playing(villager).equals(List.of("gesture_test_nod_robed")),
                    "手势没有盖上来，实际 " + playing(villager) + state(villager));
            context.assertTrue(!villager.entityTags().contains(MobIdlePoses.GESTURE_PREFIX + "test_nod"), "手势标签没有被读走");
            villager.setYRot(facing[0] + TURN);
            villager.setYHeadRot(facing[0] + TURN);
        });
        context.runAtTickTime(STANDING_HELD + 3, () -> context.assertTrue(villager.getYRot() == facing[0],
                "手势期间朝向没锁住，实际 " + villager.getYRot() + "，开始时 " + facing[0]));
        context.runAtTickTime(STANDING_HELD + TEST_GESTURE + 2, () -> {
            context.assertTrue(playing(villager).equals(List.of("idle_lean_counter_robed")),
                    "手势播完没接回撑柜台循环，实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void cutDropsTheGestureAndFreesTheFacing(GameTestHelper context) {
        // 停着 AI 的人手势做到一半被打断：当刻回垂手站，排着的不再播，朝向放开。没打断的那个照旧锁着脸做完。
        MobClipIndex.registerForTest("gesture_test_cut_robed", STANDING_HELD);
        MobClipIndex.registerForTest("gesture_test_after_robed", TEST_GESTURE);
        var stopped = actor(context);
        var control = context.spawnWithNoFreeWill(EntityTypes.VILLAGER, FAR);
        control.setNoAi(true /* noAi */);
        for (var villager : List.of(stopped, control)) {
            villager.addTag(MobIdlePoses.GESTURE_PREFIX + "test_cut");
        }
        float[] turned = new float[1];
        context.runAtTickTime(GESTURE_SETTLED, () -> {
            for (var villager : List.of(stopped, control)) {
                context.assertTrue(playing(villager).equals(List.of("gesture_test_cut_robed")),
                        "手势没起播，实际 " + playing(villager) + state(villager));
                villager.addTag(MobIdlePoses.GESTURE_PREFIX + "test_after");
            }
            MobIdlePoses.cut(stopped);
            turned[0] = stopped.getYRot() + TURN;
            for (var villager : List.of(stopped, control)) {
                villager.setYRot(turned[0]);
                villager.setYHeadRot(turned[0]);
            }
        });
        context.runAtTickTime(GESTURE_SETTLED + 2, () -> {
            assertCalm(context, stopped, "calm_hands_down_robed");
            context.assertTrue(!MobIdlePoses.gesturing(stopped), "打断以后还有排着的手势" + state(stopped));
            context.assertTrue(stopped.getYRot() == turned[0], "打断以后朝向还锁着，实际 " + stopped.getYRot());
            context.assertTrue(playing(control).equals(List.of("gesture_test_cut_robed"))
                    && control.getYRot() != turned[0], "没打断的也停了，实际 " + playing(control) + state(control));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void workAfterGestureTagSkipsTheRest(GameTestHelper context) {
        // 到场先做手势、还没摆上活计的人：打了 work_after_gesture 的播完直接进活计循环；没打的播完在垂手站歇着。
        MobClipIndex.registerForTest("gesture_test_unload_robed", TEST_GESTURE);
        var eager = scripted(context, "lean_counter");
        eager.addTag(MobIdlePoses.WORK_AFTER_GESTURE_TAG);
        eager.addTag(MobIdlePoses.GESTURE_PREFIX + "test_unload");
        var resting = scripted(context, "lean_counter");
        resting.addTag(MobIdlePoses.GESTURE_PREFIX + "test_unload");
        context.runAtTickTime(TEST_GESTURE / 2, () -> context.assertTrue(
                playing(eager).equals(List.of("gesture_test_unload_robed")),
                "到场的手势没播，实际 " + playing(eager) + state(eager)));
        context.runAtTickTime(TEST_GESTURE + GESTURE_SETTLED, () -> {
            context.assertTrue(playing(eager).equals(List.of("idle_lean_counter_robed")),
                    "手势播完没有直接做活计，实际 " + playing(eager) + state(eager));
            context.assertTrue(playing(resting).equals(List.of("calm_hands_down_robed")),
                    "没打标签的也跳过了歇息，实际 " + playing(resting) + state(resting));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void gesturesQueueInArrivalOrderWithoutCutting(GameTestHelper context) {
        // 第一个还在播时又点一个：排在后面，第一个播满才接第二个。
        MobClipIndex.registerForTest("gesture_test_first_robed", TEST_GESTURE);
        MobClipIndex.registerForTest("gesture_test_second_robed", TEST_GESTURE);
        var villager = scripted(context, "lean_counter");
        context.runAtTickTime(STANDING_HELD, () -> villager.addTag(MobIdlePoses.GESTURE_PREFIX + "test_second"));
        context.runAtTickTime(STANDING_HELD + 1, () -> villager.addTag(MobIdlePoses.GESTURE_PREFIX + "test_first"));
        context.runAtTickTime(STANDING_HELD + TEST_GESTURE - 1, () -> context.assertTrue(
                playing(villager).equals(List.of("gesture_test_second_robed")),
                "先到的手势被截断，实际 " + playing(villager) + state(villager)));
        context.runAtTickTime(STANDING_HELD + TEST_GESTURE + 2, () -> {
            context.assertTrue(playing(villager).equals(List.of("gesture_test_first_robed")),
                    "后到的手势没有接着播，实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void groundedWorkIgnoresTalkAndTrade(GameTestHelper context) {
        // 坐地的活计：交谈标签、交易都不退出，循环照播。
        var villager = scripted(context, "lean_counter");
        villager.addTag(MobIdlePoses.GROUNDED_TAG);
        var customer = context.makeMockServerPlayerInLevel();
        context.runAtTickTime(STANDING_HELD, () -> {
            villager.addTag(MobIdlePoses.TALK_TAG);
            villager.setTradingPlayer(customer);
        });
        context.runAtTickTime(STANDING_HELD + 5, () -> {
            context.assertTrue(playing(villager).equals(List.of("idle_lean_counter_robed")),
                    "grounded 的被交谈、交易打断了，实际 " + playing(villager) + state(villager));
            context.assertTrue(MobIdlePoses.seated(villager), "grounded 的活计没算坐着，交易会播站着递东西");
            villager.setTradingPlayer(null);
            context.getLevel().getServer().getPlayerList().remove(customer);
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void dataOnlyWorkUsesIndexLengthsAndQuickExitOnHit(GameTestHelper context) {
        // 不在本附属 Java 里的活计（名字只在标签和索引里）：三段按索引的长度排，挨打播快版退出段，播完露出拳架。
        MobClipIndex.registerForTest("idle_test_sit_enter_robed", TEST_ENTER);
        MobClipIndex.registerForTest("idle_test_sit_robed", TEST_LOOP);
        MobClipIndex.registerForTest("idle_test_sit_exit_robed", TEST_EXIT);
        MobClipIndex.registerForTest("idle_test_sit_exit_quick_robed", TEST_QUICK);
        var actor = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, SPOT);
        actor.setNoAi(true /* noAi */);
        actor.addTag(MobIdlePoses.TAG_PREFIX + "test_sit");
        context.runAtTickTime(SCRIPTED_START + TEST_ENTER - 2, () -> context.assertTrue(
                playing(actor).equals(List.of("idle_test_sit_enter_robed")),
                "进入段没按索引长度播，实际 " + playing(actor) + state(actor)));
        context.runAtTickTime(SCRIPTED_START + TEST_ENTER + 2, () -> {
            context.assertTrue(playing(actor).equals(List.of("idle_test_sit_robed")), "没进循环，实际 " + playing(actor) + state(actor));
            actor.hurtServer(context.getLevel(), context.getLevel().damageSources().generic(), HIT);
            context.assertTrue(playing(actor).equals(List.of("idle_test_sit_exit_quick_robed")),
                    "挨打的同一 tick 没播快版退出，实际 " + playing(actor) + state(actor));
        });
        context.runAtTickTime(SCRIPTED_START + TEST_ENTER + 2 + TEST_QUICK + 2, () -> {
            context.assertTrue(playing(actor).isEmpty(), "快版退出播完没停下，实际 " + playing(actor) + state(actor));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void removingTheTagPlaysTheExitThenLetsGo(GameTestHelper context) {
        // 剧本撤掉不是村民的人的活计标签：播退出段，播完停下、不再管。
        var actor = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, SPOT);
        actor.setNoAi(true /* noAi */);
        actor.addTag(MobIdlePoses.TAG_PREFIX + "lean_counter");
        int exit = MobClipIndex.ticks("idle_lean_counter_exit_robed").orElseThrow();
        context.runAtTickTime(STANDING_HELD, () -> actor.removeTag(MobIdlePoses.TAG_PREFIX + "lean_counter"));
        context.runAtTickTime(STANDING_HELD + 2, () -> context.assertTrue(
                playing(actor).equals(List.of("idle_lean_counter_exit_robed")), "撤标签没播退出段，实际 " + playing(actor)
                        + state(actor)));
        context.runAtTickTime(STANDING_HELD + 2 + exit + 3, () -> {
            context.assertTrue(playing(actor).isEmpty() && MobIdlePoses.stay(actor) == null,
                    "退出段播完没放手，实际 " + playing(actor) + state(actor));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void gestureAloneWorksWithoutAnyPose(GameTestHelper context) {
        // 没打别的标签的演员也能点名手势，播完放手。
        MobClipIndex.registerForTest("gesture_test_alone_robed", TEST_GESTURE);
        var actor = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, SPOT);
        actor.setNoAi(true /* noAi */);
        context.runAtTickTime(2, () -> actor.addTag(MobIdlePoses.GESTURE_PREFIX + "test_alone"));
        context.runAtTickTime(4, () -> context.assertTrue(playing(actor).equals(List.of("gesture_test_alone_robed")),
                "没有标签的演员没播手势，实际 " + playing(actor) + state(actor)));
        context.runAtTickTime(4 + TEST_GESTURE + 2, () -> {
            context.assertTrue(playing(actor).isEmpty() && MobIdlePoses.stay(actor) == null,
                    "手势播完没放手，实际 " + playing(actor) + state(actor));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void workCalledDuringAGestureStartsRightAfterIt(GameTestHelper context) {
        // 剧本演员先做一个手势，手势当中剧本点了活计（算命人跪着生火，火着了就要坐下摆卦）：
        // 手势播完歇 1 s 就进活计，不在垂手站上随机歇 6–15 s。
        MobClipIndex.registerForTest("gesture_test_then_sit_robed", TEST_GESTURE);
        MobClipIndex.registerForTest("idle_test_then_sit_enter_robed", TEST_ENTER);
        MobClipIndex.registerForTest("idle_test_then_sit_robed", TEST_LOOP);
        MobClipIndex.registerForTest("idle_test_then_sit_exit_robed", TEST_EXIT);
        var villager = actor(context);
        context.runAtTickTime(2, () -> villager.addTag(MobIdlePoses.GESTURE_PREFIX + "test_then_sit"));
        context.runAtTickTime(4, () -> {
            context.assertTrue(playing(villager).equals(List.of("gesture_test_then_sit_robed")),
                    "没播手势，实际 " + playing(villager) + state(villager));
            villager.addTag(MobIdlePoses.TAG_PREFIX + "test_then_sit");
        });
        context.runAtTickTime(4 + TEST_GESTURE + SCRIPTED_START + TEST_ENTER + 2, () -> {
            context.assertTrue(playing(villager).equals(List.of("idle_test_then_sit_robed")),
                    "手势播完没接着摆活计，实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void playerSkeletonVillagerUsesPlayerClips(GameTestHelper context) {
        // 穿了专属皮肤、换成玩家骨架的村民播玩家版。
        var villager = scripted(context, "lean_counter");
        villager.addTag(MobIdlePoses.PLAYER_SKELETON_TAG);
        context.runAtTickTime(STANDING_HELD, () -> {
            context.assertTrue(playing(villager).equals(List.of("idle_lean_counter")),
                    "实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void companionWithoutAHumanoidSkeletonIsIgnored(GameTestHelper context) {
        // 剧情给随从（狼）也打了标签：没有人形骨架，不归这里管。
        var wolf = context.spawnWithNoFreeWill(EntityTypes.WOLF, SPOT);
        wolf.setNoAi(true /* noAi */);
        wolf.addTag(MobIdlePoses.CALM_TAG);
        context.runAtTickTime(SETTLED + 2, () -> {
            context.assertTrue(playing(wolf).isEmpty() && MobIdlePoses.stay(wolf) == null,
                    "狼也被管了，实际 " + playing(wolf) + state(wolf));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void addonHumanoidListedInTheTypeTagIsTaken(GameTestHelper context) {
        // 别的附属自己登记的人形（测试数据包里拿原版巨人顶替）写进实体类型标签：手势照读，播不带 _robed 的玩家版，播完放手；
        // 打了活计标签就常摆着。
        MobClipIndex.registerForTest("gesture_test_listed", TEST_GESTURE);
        MobClipIndex.registerForTest("idle_test_listed", TEST_LOOP);
        var actor = context.spawnWithNoFreeWill(EntityTypes.GIANT, SPOT);
        actor.setNoAi(true /* noAi */);
        context.runAtTickTime(2, () -> actor.addTag(MobIdlePoses.GESTURE_PREFIX + "test_listed"));
        context.runAtTickTime(4, () -> {
            context.assertFalse(actor.entityTags().contains(MobIdlePoses.GESTURE_PREFIX + "test_listed"),
                    "手势标签没人读");
            context.assertTrue(playing(actor).equals(List.of("gesture_test_listed")),
                    "登记过的人形没播手势，实际 " + playing(actor) + state(actor));
        });
        context.runAtTickTime(4 + TEST_GESTURE + 2, () -> {
            context.assertTrue(playing(actor).isEmpty() && MobIdlePoses.stay(actor) == null,
                    "手势播完没放手，实际 " + playing(actor) + state(actor));
            actor.addTag(MobIdlePoses.TAG_PREFIX + "test_listed");
        });
        context.runAtTickTime(4 + TEST_GESTURE + 2 + STANDING_HELD, () -> {
            context.assertTrue(playing(actor).equals(List.of("idle_test_listed")),
                    "登记过的人形没摆活计，实际 " + playing(actor) + state(actor));
            context.succeed();
        });
    }

    private static Villager actor(GameTestHelper context) {
        // 剧本请来的演员没有 AI（和剧情仓、类人仓请人的做法一样）。
        var villager = context.spawnWithNoFreeWill(EntityTypes.VILLAGER, SPOT);
        villager.setNoAi(true /* noAi */);
        return villager;
    }

    private static Villager scripted(GameTestHelper context, String pose) {
        var villager = actor(context);
        villager.addTag(MobIdlePoses.TAG_PREFIX + pose);
        return villager;
    }

    /** 正在播且只播一段平和待机（calm_ 开头，不是抬拳放拳）；expected 不为 null 时就是这一段。 */
    private static void assertCalm(GameTestHelper context, LivingEntity entity, String expected) {
        var clips = playing(entity);
        boolean calm = clips.size() == 1 && clips.getFirst().startsWith("calm_")
                && !clips.getFirst().startsWith("calm_guard_");
        context.assertTrue(calm && (expected == null || clips.getFirst().equals(expected)),
                "非战斗时不在平和待机（会露出拳架），实际 " + clips + state(entity));
    }

    private static List<String> playing(LivingEntity entity) {
        return MobAnimationServer.snapshot(entity).stream()
                .filter(request -> request.hasPlay())
                .map(request -> request.getPlay().getAnimationId())
                .toList();
    }

    private static String state(LivingEntity entity) {
        // 断言失败时带上控制器的阶段，便于看停在哪一段。
        var stay = MobIdlePoses.stay(entity);
        if (stay == null) {
            return " 控制器没有登记，标签 " + entity.entityTags();
        }
        return " 阶段 " + stay.phase + "，到 " + stay.until + "，现在 " + entity.level().getGameTime();
    }
}
