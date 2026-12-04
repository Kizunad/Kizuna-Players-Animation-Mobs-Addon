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
    // 剧本演员到场 20 tick 后摆，站姿进入段 10 tick、坐下 24 tick；留几 tick 余量再检查。
    private static final int STANDING_HELD = 40;
    private static final int SEATED_WARMING = 60;
    private static final int SLEEVES_SETTLED = 20;
    private static final int GENERIC_TIMEOUT = 300;
    private static final int SCRIPTED_TIMEOUT = 120;
    private static final float HIT = 1;
    // 测试用的剪辑长度（只登记给 MobClipIndex，不进 PA 的索引）；剧本演员到场 20 tick 后开始摆。
    private static final int TEST_GESTURE = 12;
    private static final int TEST_ENTER = 7;
    private static final int TEST_LOOP = 40;
    private static final int TEST_EXIT = 8;
    private static final int TEST_QUICK = 5;
    private static final int SCRIPTED_START = 21;
    private static final int STAND_EXIT = 9;
    private static final float TURN = 90;

    @GameTest(maxTicks = GENERIC_TIMEOUT)
    public void stillVillagerTakesARandomPose(GameTestHelper context) {
        // 有 AI 的村民站定一阵就从通用池里挑一种摆；腿速清零让它待在原地。
        var villager = context.spawn(EntityTypes.VILLAGER, SPOT);
        villager.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
        context.succeedWhen(() -> context.assertTrue(playing(villager).stream().anyMatch(id ->
                        id.startsWith("idle_") && id.endsWith("_enter_robed")),
                "站定的村民没有进入日常姿态，实际 " + playing(villager)));
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void hitStopsStandingPoseInTheSameTick(GameTestHelper context) {
        var villager = scripted(context, "akimbo");
        context.runAtTickTime(STANDING_HELD, () -> {
            context.assertTrue(playing(villager).contains("idle_akimbo_robed"),
                    "叉腰没有进入循环，实际 " + playing(villager) + state(villager));
            villager.hurtServer(context.getLevel(), context.getLevel().damageSources().generic(), HIT);
            context.assertTrue(playing(villager).stream().noneMatch(id -> id.startsWith("idle_")),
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
    public void tradingWhileSeatedTucksHandsIntoSleeves(GameTestHelper context) {
        // 站着的交易时播递东西；坐在火边的收手入袖，抱着袖接着坐。
        var villager = scripted(context, "campfire");
        var customer = context.makeMockServerPlayerInLevel();
        context.runAtTickTime(SEATED_WARMING, () -> {
            villager.setTradingPlayer(customer);
            context.assertTrue(playing(villager).equals(List.of("campfire_hands_in_sleeves_robed")),
                    "坐着被交易打断没有收手入袖，实际 " + playing(villager) + state(villager));
        });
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
    public void specifiedPoseIsTheOnlyPoseUsed(GameTestHelper context) {
        // 剧情指定抱臂的演员只摆抱臂，而且一直摆着，不换别的。
        var villager = scripted(context, "arms_crossed");
        context.runAtTickTime(STANDING_HELD, () -> {
            context.assertTrue(playing(villager).equals(List.of("idle_arms_crossed_robed")),
                    "指定抱臂的演员摆了别的，实际 " + playing(villager) + state(villager));
            context.assertTrue(MobIdlePoses.stay(villager).until == Long.MAX_VALUE, "只指定一种姿态时不该到点换");
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void taggedPlayerModelActorUsesPlayerClips(GameTestHelper context) {
        // 不是村民、流浪商人的（例如玩家模型的角色）用玩家版；卫道士白天不着火，不会自己挨烧打断。
        var actor = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, SPOT);
        actor.setNoAi(true /* noAi */);
        actor.addTag(MobIdlePoses.TAG_PREFIX + "hands_behind");
        context.runAtTickTime(STANDING_HELD, () -> {
            context.assertTrue(playing(actor).equals(List.of("idle_hands_behind")),
                    "实际 " + playing(actor) + state(actor));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void gestureOverWorkResumesTheLoopAndLocksFacing(GameTestHelper context) {
        // 摆着活计时点名一个手势：盖在循环上播，长度按索引；期间朝向锁在开始那刻；播完接回循环，不退出。
        MobClipIndex.registerForTest("gesture_test_nod_robed", TEST_GESTURE);
        var villager = scripted(context, "akimbo");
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
            context.assertTrue(playing(villager).equals(List.of("idle_akimbo_robed")),
                    "手势播完没接回叉腰循环，实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void gesturesQueueInArrivalOrderWithoutCutting(GameTestHelper context) {
        // 第一个还在播时又点一个：排在后面，第一个播满才接第二个。
        MobClipIndex.registerForTest("gesture_test_first_robed", TEST_GESTURE);
        MobClipIndex.registerForTest("gesture_test_second_robed", TEST_GESTURE);
        var villager = scripted(context, "akimbo");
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
        // 不在本附属 Java 里的活计（名字只在标签和索引里）：三段按索引的长度排，挨打播快版退出段，播完停下。
        MobClipIndex.registerForTest("idle_test_sit_enter", TEST_ENTER);
        MobClipIndex.registerForTest("idle_test_sit", TEST_LOOP);
        MobClipIndex.registerForTest("idle_test_sit_exit", TEST_EXIT);
        MobClipIndex.registerForTest("idle_test_sit_exit_quick", TEST_QUICK);
        var actor = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, SPOT);
        actor.setNoAi(true /* noAi */);
        actor.addTag(MobIdlePoses.TAG_PREFIX + "test_sit");
        context.runAtTickTime(SCRIPTED_START + TEST_ENTER - 2, () -> context.assertTrue(
                playing(actor).equals(List.of("idle_test_sit_enter")), "进入段没按索引长度播，实际 " + playing(actor) + state(actor)));
        context.runAtTickTime(SCRIPTED_START + TEST_ENTER + 2, () -> {
            context.assertTrue(playing(actor).equals(List.of("idle_test_sit")), "没进循环，实际 " + playing(actor) + state(actor));
            actor.hurtServer(context.getLevel(), context.getLevel().damageSources().generic(), HIT);
            context.assertTrue(playing(actor).equals(List.of("idle_test_sit_exit_quick")),
                    "挨打的同一 tick 没播快版退出，实际 " + playing(actor) + state(actor));
        });
        context.runAtTickTime(SCRIPTED_START + TEST_ENTER + 2 + TEST_QUICK + 2, () -> {
            context.assertTrue(playing(actor).isEmpty(), "快版退出播完没停下，实际 " + playing(actor) + state(actor));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void removingTheTagPlaysTheExitThenLetsGo(GameTestHelper context) {
        // 剧本撤掉活计标签：播退出段，播完停下、不再管。
        var villager = scripted(context, "akimbo");
        context.runAtTickTime(STANDING_HELD, () -> villager.removeTag(MobIdlePoses.TAG_PREFIX + "akimbo"));
        context.runAtTickTime(STANDING_HELD + 2, () -> context.assertTrue(
                playing(villager).equals(List.of("idle_akimbo_exit_robed")), "撤标签没播退出段，实际 " + playing(villager)
                        + state(villager)));
        context.runAtTickTime(STANDING_HELD + 2 + STAND_EXIT + 2, () -> {
            context.assertTrue(playing(villager).isEmpty() && MobIdlePoses.stay(villager) == null,
                    "退出段播完没放手，实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void gestureAloneWorksWithoutAnyPose(GameTestHelper context) {
        // 没摆活计的演员也能点名手势，播完放手。
        MobClipIndex.registerForTest("gesture_test_alone", TEST_GESTURE);
        var actor = context.spawnWithNoFreeWill(EntityTypes.VINDICATOR, SPOT);
        actor.setNoAi(true /* noAi */);
        context.runAtTickTime(2, () -> actor.addTag(MobIdlePoses.GESTURE_PREFIX + "test_alone"));
        context.runAtTickTime(4, () -> context.assertTrue(playing(actor).equals(List.of("gesture_test_alone")),
                "没有活计的演员没播手势，实际 " + playing(actor) + state(actor)));
        context.runAtTickTime(4 + TEST_GESTURE + 2, () -> {
            context.assertTrue(playing(actor).isEmpty() && MobIdlePoses.stay(actor) == null,
                    "手势播完没放手，实际 " + playing(actor) + state(actor));
            context.succeed();
        });
    }

    @GameTest(maxTicks = SCRIPTED_TIMEOUT)
    public void playerSkeletonVillagerUsesPlayerClips(GameTestHelper context) {
        // 穿了专属皮肤、换成玩家骨架的村民播玩家版。
        var villager = scripted(context, "hands_behind");
        villager.addTag(MobIdlePoses.PLAYER_SKELETON_TAG);
        context.runAtTickTime(STANDING_HELD, () -> {
            context.assertTrue(playing(villager).equals(List.of("idle_hands_behind")),
                    "实际 " + playing(villager) + state(villager));
            context.succeed();
        });
    }

    private static Villager scripted(GameTestHelper context, String pose) {
        // 剧本请来的演员没有 AI（和剧情仓请人的做法一样），靠标签指定姿态。
        var villager = context.spawnWithNoFreeWill(EntityTypes.VILLAGER, SPOT);
        villager.setNoAi(true /* noAi */);
        villager.addTag(MobIdlePoses.TAG_PREFIX + pose);
        return villager;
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
