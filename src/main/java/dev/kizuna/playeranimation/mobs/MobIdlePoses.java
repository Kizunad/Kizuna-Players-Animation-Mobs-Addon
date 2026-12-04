package dev.kizuna.playeranimation.mobs;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.monster.illager.AbstractIllager;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 日常姿态和一次性手势：站着不动、没在打斗或交谈的村民和流浪商人随机摆一种姿态，摆一阵退出再换；宿主用实体标签指定只摆
 * 哪几种（剧情的专门活计），叫它坐到火边烤火，或点名播一个手势。
 * <p>
 * 全部按命名约定和 PA 剪辑索引驱动，加一段活计、一个手势、一个人都不改这里的 Java：
 * <ul>
 *   <li>{@code idle.<名>}：活计三段 {@code idle_<名>_enter}（可无）、循环 {@code idle_<名>}、{@code idle_<名>_exit}（可无），
 *       另可有挨打用的快版退出 {@code idle_<名>_exit_quick}。坐下、坐着、起身也是这三段。时长都从索引读。
 *       {@code campfire} 是本附属自带的火边坐（坐下、烤火、收手入袖、抱袖、起身、快版起身）。</li>
 *   <li>{@code gesture.<名>}：一次性手势 {@code gesture_<名>}，读到就移除。摆着活计时首尾是活计循环的基准姿势，播完接回循环；
 *       歇着时首尾是站姿；火边烤火、抱袖时首尾是那一段的坐姿。正在播时又来的按到达顺序排着，不截断。手势期间朝向锁在开始那刻。</li>
 *   <li>{@code grounded}：交谈、交易不退出活计（坐地的人不起身），也不收手入袖，只靠手势。</li>
 *   <li>{@code skeleton.player}：换了玩家骨架的村民、流浪商人播玩家版；其余村民、流浪商人播 {@code _robed}。</li>
 * </ul>
 * 进出都播进入段和退出段；挨打的当 tick 收手（有快版退出段的播快版，坐着的播快版起身），进战斗、被交谈打断时退出，
 * 坐在火边被交谈打断则把手收进袖里。没有 AI 的生物由剧本控制，只在有标签时摆。
 */
public final class MobIdlePoses {
    private static final String NAMESPACE = "kizuna_players_animation_mobs.";
    /** 实体标签前缀，后接活计名：只摆这几种。名字就是剪辑 {@code idle_<名>} 的名字。 */
    public static final String TAG_PREFIX = NAMESPACE + "idle.";
    /** 坐在火边时把手收进袖里，之后一直抱着袖。 */
    public static final String SLEEVES_TAG = TAG_PREFIX + "sleeves";
    /** 一次性的交谈打断：控制器读到就移除，站着的退出，坐着的收手入袖；grounded 的不动。 */
    public static final String TALK_TAG = TAG_PREFIX + "talk";
    /** 一次性手势前缀，后接手势名：播 {@code gesture_<名>}，读到就移除。 */
    public static final String GESTURE_PREFIX = NAMESPACE + "gesture.";
    /** 交谈、交易都不退出活计（坐地的算命人、书贩这类）。 */
    public static final String GROUNDED_TAG = NAMESPACE + "grounded";
    /** 换了玩家骨架（例如穿专属皮肤）的村民、流浪商人：播玩家版。 */
    public static final String PLAYER_SKELETON_TAG = NAMESPACE + "skeleton.player";
    static final String CAMPFIRE = "campfire";
    private static final Set<String> NOT_POSES = Set.of("sleeves", "talk");
    private static final String ROBED_SUFFIX = "_robed";
    private static final List<String> GENERIC_POOL = List.of("akimbo", "arms_crossed", "squat", "hands_behind");
    // 站定多久开始摆：路过的村民停一下不必摆；剧本请来的演员到场就摆。
    private static final int GENERIC_REST_MIN = 60;
    private static final int GENERIC_REST_MAX = 160;
    private static final int SCRIPTED_REST = 20;
    // 一种姿态摆 20–60 s 再换；挨打、被打断后至少歇这么久才重新摆。
    private static final int HOLD_MIN = 400;
    private static final int HOLD_MAX = 1200;
    private static final int REST_AFTER_INTERRUPT = 200;
    // 水平速度超过每 tick 这么多（格）算在走。
    private static final double MOVING_STEP = 0.02;
    private static final Logger LOG = LoggerFactory.getLogger("kizuna_players_animation_mobs");
    private static final Set<LivingEntity> CANDIDATES = new HashSet<>();
    private static final Map<UUID, Stay> STAYS = new HashMap<>();
    private static final Set<String> REPORTED = new HashSet<>();

    enum Phase { RESTING, ENTERING, HOLDING, LEAVING, GESTURING, SITTING_DOWN, WARMING, TUCKING, SLEEVED, RISING }

    private enum Busy { NONE, MOVING, FIGHTING, TRADING }

    /** 活计各段的剪辑名（不含骨架后缀）。 */
    static String enter(String pose) {
        return "idle_" + pose + "_enter";
    }

    static String loop(String pose) {
        return "idle_" + pose;
    }

    static String exit(String pose) {
        return "idle_" + pose + "_exit";
    }

    static String quickExit(String pose) {
        return "idle_" + pose + "_exit_quick";
    }

    static String gesture(String name) {
        return "gesture_" + name;
    }

    /**
     * 一个生物当前的姿态：phase 到 until 那 tick 换下一段；clip 是本控制器正在播的片段（没有则为 null）。
     * 播手势时 resume、resumeUntil 记着播完回哪一段，gestures 是排着的手势，facing 是锁住的朝向。
     */
    static final class Stay {
        String pose;
        String last;
        Phase phase = Phase.RESTING;
        long until;
        String clip;
        final Deque<String> gestures = new ArrayDeque<>();
        Phase resume;
        long resumeUntil;
        float[] facing;

        Stay(long restUntil) {
            until = restUntil;
        }
    }

    private MobIdlePoses() {
        // 只有静态入口。
    }

    static void register() {
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof Mob mob) {
                CANDIDATES.add(mob);
            }
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            CANDIDATES.remove(entity);
            STAYS.remove(entity.getUUID());
        });
        ServerTickEvents.END_LEVEL_TICK.register(MobIdlePoses::tick);
        // 受击在扣血的同一 tick 收手：站着的停下姿态（有快版退出段的播快版），坐着的播快版起身。
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, base, taken, blocked) -> hurt(entity));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            CANDIDATES.clear();
            STAYS.clear();
        });
    }

    /**
     * 坐在火边（坐下、烤火、收手、抱袖），或摆着 grounded 的活计时为真：交易不再播站着递东西的动作，
     * 火边的改成收手入袖，grounded 的不动。
     */
    public static boolean seated(LivingEntity entity) {
        Stay stay = STAYS.get(entity.getUUID());
        if (stay == null) {
            return false;
        }
        Phase phase = stay.phase == Phase.GESTURING ? stay.resume : stay.phase;
        return switch (phase) {
            case SITTING_DOWN, WARMING, TUCKING, SLEEVED -> true;
            case ENTERING, HOLDING -> grounded(entity);
            default -> false;
        };
    }

    /** 正在播本控制器点名的手势（或还有排着的）时为真。 */
    public static boolean gesturing(LivingEntity entity) {
        Stay stay = STAYS.get(entity.getUUID());
        return stay != null && (stay.phase == Phase.GESTURING || !stay.gestures.isEmpty());
    }

    /** 被交谈打断：站着的退出姿态，坐在火边的把手收进袖里，grounded 的不动。 */
    public static void talk(LivingEntity entity) {
        Stay stay = STAYS.get(entity.getUUID());
        if (stay != null && !grounded(entity)) {
            interrupt(entity, stay, Busy.TRADING, entity.level().getGameTime());
        }
    }

    static Stay stay(LivingEntity entity) {
        return STAYS.get(entity.getUUID());
    }

    /** 有 PA-Mobs 人形骨架的种类（和客户端 MobGeometryAssets 登记的一致；服务端不碰客户端类，按类判）。 */
    static boolean humanoid(LivingEntity entity) {
        return entity instanceof AbstractVillager || entity instanceof AbstractIllager || entity instanceof Witch
                || entity instanceof Zombie || entity instanceof AbstractSkeleton || entity instanceof AbstractPiglin;
    }

    static boolean grounded(LivingEntity entity) {
        return entity.entityTags().contains(GROUNDED_TAG);
    }

    /** 这个生物能摆的活计：标签指定的（索引里有循环段的）优先；火边一坐就只坐着。没标签时有 AI 的成年村民、流浪商人用通用池。 */
    static List<String> pool(LivingEntity entity) {
        List<String> tagged = new ArrayList<>();
        for (String tag : entity.entityTags()) {
            if (tag.startsWith(TAG_PREFIX)) {
                String name = tag.substring(TAG_PREFIX.length());
                if (!NOT_POSES.contains(name) && available(entity, name)) {
                    tagged.add(name);
                }
            }
        }
        if (tagged.contains(CAMPFIRE)) {
            return List.of(CAMPFIRE);
        }
        if (!tagged.isEmpty()) {
            tagged.sort(null);
            return List.copyOf(tagged);
        }
        if (entity instanceof AbstractVillager villager && !villager.isNoAi() && !villager.isBaby()) {
            return GENERIC_POOL;
        }
        return List.of();
    }

    private static boolean available(LivingEntity entity, String pose) {
        String clip = (pose.equals(CAMPFIRE) ? "campfire_warm_loop" : loop(pose)) + suffix(entity);
        if (MobClipIndex.has(clip)) {
            return true;
        }
        report("活计 " + pose + " 在 PA 的剪辑索引里没有循环段 " + clip + "，不摆");
        return false;
    }

    static String choose(List<String> pool, String last, int draw) {
        // 池里不止一种时不连着摆同一种。
        List<String> options = new ArrayList<>(pool);
        if (options.size() > 1) {
            options.remove(last);
        }
        return options.get(Math.floorMod(draw, options.size()));
    }

    private static void tick(ServerLevel level) {
        long now = level.getGameTime();
        for (LivingEntity entity : List.copyOf(CANDIDATES)) {
            if (entity.level() == level && entity.isAlive()) {
                update(entity, now);
            }
        }
    }

    private static void update(LivingEntity entity, long now) {
        if (!humanoid(entity)) {
            // 狼、马这类没有人形骨架的不归这里管（剧情请来的随从也会带标签）。
            return;
        }
        List<String> pool = pool(entity);
        List<String> called = takeGestures(entity);
        Stay stay = STAYS.get(entity.getUUID());
        if (stay == null) {
            if (pool.isEmpty() && called.isEmpty()) {
                return;
            }
            stay = new Stay(now + firstRest(entity));
            STAYS.put(entity.getUUID(), stay);
        }
        stay.gestures.addAll(called);
        if (entity.removeTag(TALK_TAG) && !grounded(entity)) {
            interrupt(entity, stay, Busy.TRADING, now);
        }
        // 坐着（火边或 grounded 的活计）交易照常往下走，别的打断按各自的处理。
        Busy busy = busy(entity);
        if (busy == Busy.FIGHTING) {
            stay.gestures.clear();
        }
        if (busy == Busy.NONE || busy == Busy.TRADING && seated(entity)) {
            advance(entity, stay, pool, now);
        } else {
            interrupt(entity, stay, busy, now);
        }
        if (stay.phase == Phase.GESTURING) {
            holdFacing(entity, stay);
        } else if (stay.phase == Phase.RESTING && stay.gestures.isEmpty() && pool.isEmpty()) {
            // 标签撤掉、又不在通用池里，退出段也播完了：停下本控制器播的片段，不再管它。
            release(entity, stay);
        }
    }

    private static List<String> takeGestures(LivingEntity entity) {
        List<String> names = new ArrayList<>();
        for (String tag : List.copyOf(entity.entityTags())) {
            if (tag.startsWith(GESTURE_PREFIX)) {
                entity.removeTag(tag);
                String name = tag.substring(GESTURE_PREFIX.length());
                String clip = gesture(name) + suffix(entity);
                if (MobClipIndex.has(clip)) {
                    names.add(name);
                } else {
                    report("手势 " + name + " 在 PA 的剪辑索引里没有 " + clip + "，跳过");
                }
            }
        }
        // 同一 tick 来的几个没有先后，按名字排；要分先后就隔一 tick 打标签。
        names.sort(null);
        return names;
    }

    private static int firstRest(LivingEntity entity) {
        // 宿主用标签指定了姿态或手势的演员到场就摆。
        if (entity.entityTags().stream().anyMatch(tag -> tag.startsWith(TAG_PREFIX) || tag.startsWith(GESTURE_PREFIX))) {
            return SCRIPTED_REST;
        }
        return entity.getRandom().nextIntBetweenInclusive(GENERIC_REST_MIN, GENERIC_REST_MAX);
    }

    private static Busy busy(LivingEntity entity) {
        if (entity instanceof Mob mob && (mob.getTarget() != null || mob.isAggressive())) {
            return Busy.FIGHTING;
        }
        if (entity instanceof AbstractVillager merchant && merchant.getTradingPlayer() != null) {
            return Busy.TRADING;
        }
        // 看速度不看位移：剧本把演员挪到座位上不算在走。没有 AI 的生物不走物理步，着地标记不更新，不看它。
        boolean stepping = entity.getDeltaMovement().horizontalDistanceSqr() > MOVING_STEP * MOVING_STEP;
        boolean scripted = entity instanceof Mob mob && mob.isNoAi();
        boolean airborne = !scripted && !entity.onGround();
        if (stepping || airborne || entity.isPassenger() || entity.isSleeping() || entity.isInWater()) {
            return Busy.MOVING;
        }
        return Busy.NONE;
    }

    private static void advance(LivingEntity entity, Stay stay, List<String> pool, long now) {
        boolean wanted = stay.pose != null && pool.contains(stay.pose);
        switch (stay.phase) {
            case RESTING -> {
                if (!stay.gestures.isEmpty()) {
                    startGesture(entity, stay, now);
                } else if (now >= stay.until && !pool.isEmpty()) {
                    start(entity, stay, pool, now);
                }
            }
            case ENTERING -> {
                if (now >= stay.until) {
                    hold(entity, stay, pool, now);
                }
            }
            case HOLDING -> {
                if (!wanted || now >= stay.until && stay.gestures.isEmpty()) {
                    leave(entity, stay, now);
                } else if (!stay.gestures.isEmpty()) {
                    startGesture(entity, stay, now);
                }
            }
            case GESTURING -> {
                if (now >= stay.until) {
                    endGesture(entity, stay, wanted, now);
                }
            }
            case LEAVING -> {
                if (now >= stay.until) {
                    rest(entity, stay, now + restTicks(entity));
                }
            }
            case RISING -> {
                // 从火边起身只因打断或撤了火边标签，歇满打断后的时长再坐回去。
                if (now >= stay.until) {
                    rest(entity, stay, now + REST_AFTER_INTERRUPT);
                }
            }
            case WARMING, SLEEVED -> {
                if (wanted && !stay.gestures.isEmpty()) {
                    startGesture(entity, stay, now);
                } else {
                    sit(entity, stay, pool, now);
                }
            }
            case SITTING_DOWN, TUCKING -> sit(entity, stay, pool, now);
        }
    }

    private static void start(LivingEntity entity, Stay stay, List<String> pool, long now) {
        stay.pose = choose(pool, stay.last, entity.getRandom().nextInt());
        if (stay.pose.equals(CAMPFIRE)) {
            play(entity, stay, Phase.SITTING_DOWN, "campfire_sit_down", now + ticks(entity, "campfire_sit_down"));
        } else if (has(entity, enter(stay.pose))) {
            play(entity, stay, Phase.ENTERING, enter(stay.pose), now + ticks(entity, enter(stay.pose)));
        } else {
            hold(entity, stay, pool, now);
        }
    }

    private static void hold(LivingEntity entity, Stay stay, List<String> pool, long now) {
        // 只指定了一种姿态的一直摆着；能换的摆 20–60 s。
        long until = Long.MAX_VALUE;
        if (pool.size() > 1) {
            until = now + entity.getRandom().nextIntBetweenInclusive(HOLD_MIN, HOLD_MAX);
        }
        play(entity, stay, Phase.HOLDING, loop(stay.pose), until);
    }

    private static void leave(LivingEntity entity, Stay stay, long now) {
        if (has(entity, exit(stay.pose))) {
            play(entity, stay, Phase.LEAVING, exit(stay.pose), now + ticks(entity, exit(stay.pose)));
        } else {
            rest(entity, stay, now + restTicks(entity));
        }
    }

    private static void startGesture(LivingEntity entity, Stay stay, long now) {
        // 第一个手势记下播完回哪一段、锁住此刻的朝向；排着的接连播，回去的地方不变。
        if (stay.phase != Phase.GESTURING) {
            stay.resume = stay.phase;
            stay.resumeUntil = stay.until;
            stay.facing = new float[] {entity.getYRot(), entity.getYHeadRot(), entity.yBodyRot};
        }
        String clip = gesture(stay.gestures.poll());
        play(entity, stay, Phase.GESTURING, clip, now + ticks(entity, clip));
    }

    private static void endGesture(LivingEntity entity, Stay stay, boolean wanted, long now) {
        if (!stay.gestures.isEmpty()) {
            startGesture(entity, stay, now);
            return;
        }
        stay.facing = null;
        switch (stay.resume) {
            case HOLDING -> {
                if (wanted) {
                    play(entity, stay, Phase.HOLDING, loop(stay.pose), Math.max(stay.resumeUntil, now));
                } else {
                    leave(entity, stay, now);
                }
            }
            case WARMING -> play(entity, stay, Phase.WARMING, "campfire_warm_loop", Long.MAX_VALUE);
            case SLEEVED -> play(entity, stay, Phase.SLEEVED, "campfire_sleeves_loop", Long.MAX_VALUE);
            default -> rest(entity, stay, Math.max(stay.resumeUntil, now + SCRIPTED_REST));
        }
    }

    private static void holdFacing(LivingEntity entity, Stay stay) {
        // 手势期间别让看人的 AI、身体跟头的转动把人转走：宿主在打手势标签前设好的朝向一直保持到手势播完。
        if (stay.facing != null) {
            entity.setYRot(stay.facing[0]);
            entity.setYHeadRot(stay.facing[1]);
            entity.setYBodyRot(stay.facing[2]);
        }
    }

    private static void sit(LivingEntity entity, Stay stay, List<String> pool, long now) {
        // 坐下 → 烤火；有收袖标签或在交易时收手入袖 → 抱袖。撤了火边标签就起身：抱着袖播整段起身，烤着火播快版。
        boolean wanted = pool.contains(CAMPFIRE);
        boolean sleeves = entity.entityTags().contains(SLEEVES_TAG) || busy(entity) == Busy.TRADING;
        if (!wanted && (stay.phase == Phase.WARMING || stay.phase == Phase.SLEEVED)) {
            riseFrom(entity, stay, now);
        } else if (stay.phase == Phase.SITTING_DOWN && now >= stay.until) {
            play(entity, stay, Phase.WARMING, "campfire_warm_loop", Long.MAX_VALUE);
        } else if (stay.phase == Phase.WARMING && sleeves) {
            tuck(entity, stay, now);
        } else if (stay.phase == Phase.TUCKING && now >= stay.until) {
            play(entity, stay, Phase.SLEEVED, "campfire_sleeves_loop", Long.MAX_VALUE);
        }
    }

    private static void tuck(LivingEntity entity, Stay stay, long now) {
        play(entity, stay, Phase.TUCKING, "campfire_hands_in_sleeves", now + ticks(entity, "campfire_hands_in_sleeves"));
    }

    private static void riseFrom(LivingEntity entity, Stay stay, long now) {
        // 整段起身的首帧是抱袖坐；其余时候都用快版。
        if (stay.phase == Phase.SLEEVED) {
            play(entity, stay, Phase.RISING, "campfire_stand_up", now + ticks(entity, "campfire_stand_up"));
        } else {
            quickRise(entity, stay, now);
        }
    }

    private static void quickRise(LivingEntity entity, Stay stay, long now) {
        play(entity, stay, Phase.RISING, "campfire_stand_up_quick", now + ticks(entity, "campfire_stand_up_quick"));
    }

    private static void settleGesture(LivingEntity entity, Stay stay) {
        // 打断、挨打时正在播手势：当它回到了原来那一段再按那一段处理。站着的片段由随后的退出、停下换掉；
        // 坐在火边的先接回那一段的坐姿循环（交易时抱袖、收手不一定换片段）。
        if (stay.phase != Phase.GESTURING) {
            return;
        }
        stay.facing = null;
        switch (stay.resume) {
            case WARMING -> play(entity, stay, Phase.WARMING, "campfire_warm_loop", Long.MAX_VALUE);
            case SLEEVED -> play(entity, stay, Phase.SLEEVED, "campfire_sleeves_loop", Long.MAX_VALUE);
            default -> {
                stay.phase = stay.resume;
                stay.until = stay.resumeUntil;
            }
        }
    }

    private static void interrupt(LivingEntity entity, Stay stay, Busy busy, long now) {
        // 退出段、起身播完就停下：保持末帧的片段不能一直盖着走路、打斗的自动层。
        settleGesture(entity, stay);
        boolean finished = now >= stay.until;
        switch (stay.phase) {
            case ENTERING, HOLDING -> {
                if (busy == Busy.FIGHTING) {
                    leave(entity, stay, now);
                } else {
                    rest(entity, stay, now + REST_AFTER_INTERRUPT);
                }
            }
            case LEAVING -> {
                if (busy == Busy.MOVING || finished) {
                    rest(entity, stay, now + REST_AFTER_INTERRUPT);
                }
            }
            case SITTING_DOWN, WARMING, TUCKING, SLEEVED -> {
                if (busy != Busy.TRADING) {
                    quickRise(entity, stay, now);
                } else if (stay.phase == Phase.WARMING) {
                    tuck(entity, stay, now);
                }
            }
            case RESTING -> {
                if (stay.clip != null) {
                    rest(entity, stay, stay.until);
                }
                stay.until = Math.max(stay.until, now + postpone(busy));
            }
            case RISING -> {
                if (finished) {
                    rest(entity, stay, now + REST_AFTER_INTERRUPT);
                }
            }
            case GESTURING -> {
                // settleGesture 已经换掉。
            }
        }
    }

    private static int postpone(Busy busy) {
        // 走着的停下来照常歇一会儿再摆；打斗、交易过后歇久一点。
        if (busy == Busy.MOVING) {
            return GENERIC_REST_MIN;
        }
        return REST_AFTER_INTERRUPT;
    }

    static void hurt(LivingEntity entity) {
        Stay stay = STAYS.get(entity.getUUID());
        if (stay == null) {
            return;
        }
        long now = entity.level().getGameTime();
        // 挨打前排着的手势作废；挨打之后宿主再点的照常排上（例如起身后溜走）。
        stay.gestures.clear();
        settleGesture(entity, stay);
        switch (stay.phase) {
            case ENTERING, HOLDING -> {
                if (has(entity, quickExit(stay.pose))) {
                    play(entity, stay, Phase.LEAVING, quickExit(stay.pose), now + ticks(entity, quickExit(stay.pose)));
                } else {
                    rest(entity, stay, now + REST_AFTER_INTERRUPT);
                }
            }
            case LEAVING -> {
                if (stay.clip == null || !stay.clip.startsWith(quickExit(stay.pose))) {
                    rest(entity, stay, now + REST_AFTER_INTERRUPT);
                }
            }
            case SITTING_DOWN, WARMING, TUCKING, SLEEVED -> quickRise(entity, stay, now);
            case RESTING -> {
                if (stay.clip != null) {
                    rest(entity, stay, now);
                }
                stay.until = Math.max(stay.until, now + REST_AFTER_INTERRUPT);
            }
            case RISING, GESTURING -> {
                // 已经在起身；手势已由 settleGesture 换掉。
            }
        }
    }

    private static int restTicks(LivingEntity entity) {
        return entity.getRandom().nextIntBetweenInclusive(GENERIC_REST_MIN, GENERIC_REST_MAX);
    }

    private static boolean has(LivingEntity entity, String clip) {
        return MobClipIndex.has(clip + suffix(entity));
    }

    /** 这段（加上骨架后缀）播一遍的 tick 数，从 PA 的剪辑索引读。 */
    static int ticks(LivingEntity entity, String clip) {
        String id = clip + suffix(entity);
        return MobClipIndex.ticks(id).orElseThrow(() -> new IllegalStateException("PA 的剪辑索引里没有 " + id));
    }

    private static void play(LivingEntity entity, Stay stay, Phase phase, String clip, long until) {
        // 先起播下一段再停上一段：上一段末帧就是下一段首帧，两边按各自的淡入淡出接上。
        String next = clip + suffix(entity);
        MobAnimationServer.play(entity, next);
        if (stay.clip != null && !stay.clip.equals(next)) {
            MobAnimationServer.stop(entity, stay.clip);
        }
        stay.clip = next;
        stay.phase = phase;
        stay.until = until;
    }

    private static void rest(LivingEntity entity, Stay stay, long until) {
        if (stay.clip != null) {
            MobAnimationServer.stop(entity, stay.clip);
            stay.clip = null;
        }
        if (stay.pose != null) {
            stay.last = stay.pose;
        }
        stay.pose = null;
        stay.phase = Phase.RESTING;
        stay.until = until;
    }

    private static void release(LivingEntity entity, Stay stay) {
        if (stay.clip != null) {
            MobAnimationServer.stop(entity, stay.clip);
        }
        STAYS.remove(entity.getUUID());
    }

    private static void report(String message) {
        // 数据写错（名字拼错、剪辑还没进索引）每条只报一次，不刷屏。
        if (REPORTED.add(message)) {
            LOG.warn(message);
        }
    }

    static String suffix(LivingEntity entity) {
        // 村民、流浪商人挂袍子，用村民骨架版；换了玩家骨架的和其余（例如玩家模型的角色）用玩家版。
        if (entity instanceof AbstractVillager && !entity.entityTags().contains(PLAYER_SKELETON_TAG)) {
            return ROBED_SUFFIX;
        }
        return "";
    }
}
