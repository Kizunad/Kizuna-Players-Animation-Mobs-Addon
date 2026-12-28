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
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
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
 * 生人不打架时的站姿、专门活计和一次性手势。
 * <p>
 * <b>平和待机</b>：站着的村民、流浪商人，以及宿主打了 {@code calm} 标签的人形生物，不在打斗、不在走动时始终播一段平和片段
 * （{@code calm_*}），盖住自动层的拳架 {@code stance_idle}。锚点是垂手站 {@code calm_hands_down}；别的平和姿态
 * {@code calm_<名>}（循环）各有 {@code _enter}、{@code _exit}，从垂手站进、回到它。每人固定一两种：{@code calm.<名>} 指定，
 * 没指定的按 UUID 从本附属自带的五种里取两种。进战斗播抬拳 {@code calm_guard_up}，播完露出拳架；脱战一阵播放拳
 * {@code calm_guard_down} 回垂手站。
 * <p>
 * <b>专门活计</b>（{@code idle.<名>}）和<b>手势</b>（{@code gesture.<名>}）按命名约定和 PA 剪辑索引驱动，加一段活计、一个手势、
 * 一种平和姿态、一个人都不改这里的 Java；所有时长都从索引读：
 * <ul>
 *   <li>{@code idle.<名>}：活计三段 {@code idle_<名>_enter}（可无）、循环 {@code idle_<名>}、{@code idle_<名>_exit}（可无），
 *       另可有挨打用的快版退出 {@code idle_<名>_exit_quick}。坐下、坐着、起身也是这三段。{@code campfire} 是本附属自带的火边坐。
 *       活计和指定的平和姿态两样都有的，轮着来。</li>
 *   <li>{@code gesture.<名>}：一次性手势 {@code gesture_<名>}，读到就移除。摆着活计时首尾是活计循环的基准姿势，播完接回循环；
 *       平和待机时先收回垂手站再播，播完回原来的平和姿态；火边烤火、抱袖时首尾是那一段的坐姿。后到的按到达顺序排着，不截断。
 *       手势期间朝向锁在开始那刻。</li>
 *   <li>{@code idle.talk}：一次性交谈打断。站着的收回垂手站、播一个说话手势（同一 tick 点了别的手势就只播那个），再回原来的姿态；
 *       火边的收手入袖；{@code grounded} 的不动。</li>
 *   <li>{@code grounded}：交谈、交易不退出活计（坐地的人不起身）。</li>
 *   <li>{@code skeleton.player}：换了玩家骨架的播玩家版；其余村民、流浪商人、女巫、灾厄村民播 {@code _robed}。</li>
 * </ul>
 * 平和剪辑（{@code calm_hands_down}）不在索引里时只管活计和手势，不播平和待机。
 */
public final class MobIdlePoses {
    private static final String NAMESPACE = "kizuna_players_animation_mobs.";
    /** 实体标签前缀，后接活计名：只摆这几种。名字就是剪辑 {@code idle_<名>} 的名字。 */
    public static final String TAG_PREFIX = NAMESPACE + "idle.";
    /** 坐在火边时把手收进袖里，之后一直抱着袖。 */
    public static final String SLEEVES_TAG = TAG_PREFIX + "sleeves";
    /** 一次性的交谈打断：控制器读到就移除。 */
    public static final String TALK_TAG = TAG_PREFIX + "talk";
    /** 一次性手势前缀，后接手势名：播 {@code gesture_<名>}，读到就移除。 */
    public static final String GESTURE_PREFIX = NAMESPACE + "gesture.";
    /** 交谈、交易都不退出活计（坐地的算命人、书贩这类）。 */
    public static final String GROUNDED_TAG = NAMESPACE + "grounded";
    /** 换了玩家骨架（例如穿专属皮肤）的人：播玩家版。 */
    public static final String PLAYER_SKELETON_TAG = NAMESPACE + "skeleton.player";
    /** 不是村民、流浪商人的人形生物也要平和待机（例如剧情请来的卫道士）：宿主打这个标签。 */
    public static final String CALM_TAG = NAMESPACE + "calm";
    /** 后接平和姿态名：这个人只摆这几种；打了也算开启平和待机。名字就是剪辑 {@code calm_<名>} 的名字。 */
    public static final String CALM_PREFIX = CALM_TAG + ".";
    /**
     * 站着做完一次性手势就直接接着做活计（循环段从头播，不播进入段），不在垂手站歇 6–15 s。只给手势末帧就是活计循环首帧的人打；
     * 没有站着的活计可做时照旧歇。
     */
    public static final String WORK_AFTER_GESTURE_TAG = NAMESPACE + "work_after_gesture";
    /**
     * 别的附属自己登记的人形生物（玩家骨架、不是村民、灾厄村民、僵尸这些原版类）：把实体类型写进这个数据标签，
     * 本控制器就认，标签和手势照常读，播玩家版剪辑。自带的是空的。
     */
    public static final TagKey<EntityType<?>> HUMANOID_SKELETON = TagKey.create(Registries.ENTITY_TYPE,
            Identifier.fromNamespaceAndPath("kizuna_players_animation_mobs", "humanoid_skeleton"));
    static final String CAMPFIRE = "campfire";
    static final String HANDS_DOWN = "hands_down";
    /** 没指定平和姿态的人按 UUID 从这五种里取两种（本附属自带）。 */
    static final List<String> CALM_CHOICES = List.of("hands_behind", "akimbo", "arms_folded", "belt", "sleeves");
    /** 说话手势（本附属自带），交谈时按次数轮着来。 */
    static final List<String> TALK_GESTURES = List.of("talk_nod", "talk_raise", "talk_wave");
    /** 旧的 idle.<姿态> 里站着摆手的三种，改由平和姿态接（旧剪辑锚在拳架上，进出会闪过拳）。 */
    private static final Map<String, String> CALM_ALIASES = Map.of(
            "akimbo", "akimbo", "arms_crossed", "arms_folded", "hands_behind", "hands_behind");
    private static final Set<String> NOT_WORK = Set.of("sleeves", "talk", "akimbo", "arms_crossed", "hands_behind");
    private static final String ROBED_SUFFIX = "_robed";
    // 平和姿态摆 20–50 s 换一次，中间在垂手站歇 6–15 s；走停下来先垂手站 3 s。
    private static final int CALM_HOLD_MIN = 400;
    private static final int CALM_HOLD_MAX = 1000;
    private static final int ANCHOR_MIN = 120;
    private static final int ANCHOR_MAX = 300;
    private static final int ANCHOR_AFTER_MOVING = 60;
    // 专门活计：剧本请来的演员到场 1 s 就摆；摆过一轮或被打断后，垂手站 10 s 再摆。一种摆 20–60 s 再换。
    private static final int SCRIPTED_REST = 20;
    private static final int REST_AFTER_INTERRUPT = 200;
    private static final int HOLD_MIN = 400;
    private static final int HOLD_MAX = 1200;
    // 挨打后这么久之内都算在打斗；没目标、不 aggressive、也没挨打满这么久才放拳。
    private static final int HURT_COMBAT_TICKS = 60;
    static final int CALM_DOWN_TICKS = 60;
    // 水平速度超过每 tick 这么多（格）算在走。
    static final double MOVING_STEP = 0.02;
    /** 本控制器的片段共用的接力道。 */
    static final String LANE = "idle";
    private static final Logger LOG = LoggerFactory.getLogger("kizuna_players_animation_mobs");
    private static final Set<LivingEntity> CANDIDATES = new HashSet<>();
    private static final Map<UUID, Stay> STAYS = new HashMap<>();
    private static final Set<String> REPORTED = new HashSet<>();

    enum Phase {
        /** 播着平和循环（垂手站或别的），到 until 换。 */
        CALM,
        CALM_ENTER, CALM_EXIT,
        GUARD_UP, FIGHTING, GUARD_DOWN,
        /** 在走、骑乘、睡觉、游泳：本控制器什么都不播。 */
        AWAY,
        GESTURING,
        ENTERING, HOLDING, LEAVING, SITTING_DOWN, WARMING, TUCKING, SLEEVED, RISING
    }

    private enum Busy { NONE, MOVING, FIGHTING, TRADING }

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

    static String calmLoop(String calm) {
        return "calm_" + calm;
    }

    static String calmEnter(String calm) {
        return "calm_" + calm + "_enter";
    }

    static String calmExit(String calm) {
        return "calm_" + calm + "_exit";
    }

    /**
     * 一个生物当前的状态：phase 到 until 那 tick 换下一段；clip 是本控制器正在播的片段（没有则为 null）。
     * 播手势时 resume、resumeUntil、resumeCalm 记着播完回哪一段，gestures 是排着的手势，facing 是锁住的朝向。
     */
    static final class Stay {
        Phase phase = Phase.AWAY;
        long until;
        String clip;
        /** 正在摆、或正在进出的平和姿态。 */
        String calm = HANDS_DOWN;
        /** 上一次进的平和姿态：两种以上的轮着来。 */
        String lastCalm;
        /** 既有专门活计、又指定了平和姿态的人（例如摊主撑柜台、叉腰）两样轮着来：下一回轮到活计时为真。 */
        boolean workNext = true;
        /** 平和站着时上一刻看到的活计；多出来的就是宿主刚派的。 */
        List<String> offered = List.of();
        String pose;
        String last;
        long lastHurt = Long.MIN_VALUE / 2;
        long calmSince;
        int talks;
        final Deque<String> gestures = new ArrayDeque<>();
        Phase resume;
        long resumeUntil;
        String resumeCalm;
        float[] facing;

        Stay(long until) {
            this.until = until;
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
        // 受击在扣血的同一 tick 收手：站着的抬拳（摆活计的有快版退出段播快版），坐着的播快版起身。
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

    /**
     * 正在播的和还排着的一次性手势当场作废（刚打上、还没读到的标签也摘掉），朝向随即放开，回到做手势以前那一段：
     * 站着的回垂手站，摆着活计的接回循环，坐着的不动。宿主自己的一段戏演到一半被人打断时调；
     * 人停着 AI 时走动停不了手势，只能走这里。没在做手势的不受影响。
     */
    public static void cut(LivingEntity entity) {
        takeGestures(entity);
        Stay stay = STAYS.get(entity.getUUID());
        if (stay == null) {
            return;
        }
        stay.gestures.clear();
        if (stay.phase != Phase.GESTURING) {
            return;
        }
        settleGesture(entity, stay);
        long now = entity.level().getGameTime();
        if (stay.phase == Phase.HOLDING) {
            play(entity, stay, Phase.HOLDING, loop(stay.pose), Math.max(stay.resumeUntil, now));
        } else if (stay.phase != Phase.WARMING && stay.phase != Phase.SLEEVED) {
            stay.resumeCalm = null;
            anchor(entity, stay, now, ANCHOR_AFTER_MOVING);
        }
    }

    /** 被交谈打断：站着的收回垂手站播说话手势再回原来的姿态，坐在火边的把手收进袖里，grounded 的不动。 */
    public static void talk(LivingEntity entity) {
        Stay stay = STAYS.get(entity.getUUID());
        if (stay != null) {
            talk(entity, stay, entity.level().getGameTime());
        }
    }

    static Stay stay(LivingEntity entity) {
        return STAYS.get(entity.getUUID());
    }

    /** 有人形骨架的种类：原版的按类判（和客户端 MobGeometryAssets 登记的一致，服务端不碰客户端类），别的附属的看 {@link #HUMANOID_SKELETON}。 */
    static boolean humanoid(LivingEntity entity) {
        return entity instanceof AbstractVillager || entity instanceof AbstractIllager || entity instanceof Witch
                || entity instanceof Zombie || entity instanceof AbstractSkeleton || entity instanceof AbstractPiglin
                || entity.getType().builtInRegistryHolder().is(HUMANOID_SKELETON);
    }

    /** 归本控制器常管：村民、流浪商人一律管；别的人形生物要宿主打平和、活计标签。 */
    static boolean managed(LivingEntity entity) {
        if (entity instanceof AbstractVillager) {
            return true;
        }
        for (String tag : entity.entityTags()) {
            if (tag.equals(CALM_TAG) || tag.startsWith(CALM_PREFIX) || tag.startsWith(TAG_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    static boolean grounded(LivingEntity entity) {
        return entity.entityTags().contains(GROUNDED_TAG);
    }

    /** 专门活计：标签指定的（索引里有循环段的）；火边一坐就只坐着。 */
    static List<String> pool(LivingEntity entity) {
        List<String> tagged = new ArrayList<>();
        for (String tag : entity.entityTags()) {
            if (tag.startsWith(TAG_PREFIX)) {
                String name = tag.substring(TAG_PREFIX.length());
                if (!NOT_WORK.contains(name) && available(entity, name)) {
                    tagged.add(name);
                }
            }
        }
        if (tagged.contains(CAMPFIRE)) {
            return List.of(CAMPFIRE);
        }
        tagged.sort(null);
        return List.copyOf(tagged);
    }

    private static boolean available(LivingEntity entity, String pose) {
        String clip = (pose.equals(CAMPFIRE) ? "campfire_warm_loop" : loop(pose)) + suffix(entity);
        if (MobClipIndex.has(clip)) {
            return true;
        }
        report("活计 " + pose + " 在 PA 的剪辑索引里没有循环段 " + clip + "，不摆");
        return false;
    }

    /** 平和待机的剪辑进了 PA 的索引（这种骨架的垂手站在）。 */
    static boolean calmReady(LivingEntity entity) {
        return has(entity, calmLoop(HANDS_DOWN));
    }

    /** 这个人的平和姿态：标签指定的（含旧 idle.<姿态> 的三种）；没指定的按 UUID 稳定地取两种。只留索引里有循环段的。 */
    static List<String> calms(LivingEntity entity) {
        List<String> tagged = new ArrayList<>();
        for (String tag : entity.entityTags()) {
            String name = null;
            if (tag.startsWith(CALM_PREFIX)) {
                name = tag.substring(CALM_PREFIX.length());
            } else if (tag.startsWith(TAG_PREFIX)) {
                name = CALM_ALIASES.get(tag.substring(TAG_PREFIX.length()));
            }
            if (name != null && !tagged.contains(name)) {
                if (has(entity, calmLoop(name))) {
                    tagged.add(name);
                } else {
                    report("平和姿态 " + name + " 在 PA 的剪辑索引里没有循环段 " + calmLoop(name) + suffix(entity) + "，不摆");
                }
            }
        }
        if (!tagged.isEmpty()) {
            tagged.sort(null);
            return List.copyOf(tagged);
        }
        return assigned(entity.getUUID()).stream().filter(name -> has(entity, calmLoop(name))).toList();
    }

    /** 宿主明确指定了平和姿态（calm.<姿态> 或旧的 idle.akimbo 这类）。 */
    static boolean explicitCalm(LivingEntity entity) {
        for (String tag : entity.entityTags()) {
            if (tag.startsWith(CALM_PREFIX) || tag.startsWith(TAG_PREFIX)
                    && CALM_ALIASES.containsKey(tag.substring(TAG_PREFIX.length()))) {
                return true;
            }
        }
        return false;
    }

    /** 按 UUID 取两种不同的平和姿态：同一个人每次进世界都一样，全村的人散开在五种里。 */
    static List<String> assigned(UUID id) {
        long bits = id.getMostSignificantBits() ^ Long.rotateLeft(id.getLeastSignificantBits(), 17);
        int count = CALM_CHOICES.size();
        int first = (int) Math.floorMod(bits, count);
        int second = (first + 1 + (int) Math.floorMod(bits >>> 8, count - 1)) % count;
        return List.of(CALM_CHOICES.get(first), CALM_CHOICES.get(second));
    }

    static String choose(List<String> pool, String last, int draw) {
        // 池里不止一种时不连着摆同一种。
        List<String> options = new ArrayList<>(pool);
        if (options.size() > 1) {
            options.remove(last);
        }
        return options.get(Math.floorMod(draw, options.size()));
    }

    /** 下一种平和姿态：只有一种的一直是它；两种以上的轮着来，不连着摆同一种；只有垂手站的为 null。 */
    static String nextCalm(List<String> calms, String current) {
        List<String> options = new ArrayList<>(calms);
        options.remove(HANDS_DOWN);
        if (options.isEmpty()) {
            return null;
        }
        int index = options.indexOf(current);
        return options.get((index + 1) % options.size());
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
        List<String> called = takeGestures(entity);
        Stay stay = STAYS.get(entity.getUUID());
        boolean managed = managed(entity);
        if (stay == null) {
            if (!managed && called.isEmpty()) {
                return;
            }
            // 刚进世界：先当在走（AWAY），按状态进平和待机，免得在空中、车上起播。
            stay = new Stay(now);
            STAYS.put(entity.getUUID(), stay);
        }
        stay.gestures.addAll(called);
        if (!managed) {
            // 只为点名的手势来的，或标签刚撤掉的：播完手势、退出段再放手。
            letGo(entity, stay, now);
            return;
        }
        if (entity.removeTag(TALK_TAG)) {
            talk(entity, stay, now);
        }
        Busy busy = busy(entity, stay, now);
        switch (busy) {
            case FIGHTING -> fight(entity, stay, now);
            case MOVING -> away(entity, stay);
            case TRADING -> {
                if (grounded(entity) || seated(entity)) {
                    advance(entity, stay, now);
                } else {
                    trade(entity, stay, now);
                }
            }
            case NONE -> advance(entity, stay, now);
        }
        if (stay.phase == Phase.GESTURING) {
            holdFacing(entity, stay);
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

    private static Busy busy(LivingEntity entity, Stay stay, long now) {
        if (entity instanceof Mob mob && (mob.getTarget() != null || mob.isAggressive())
                || now - stay.lastHurt < HURT_COMBAT_TICKS) {
            return Busy.FIGHTING;
        }
        boolean scripted = entity instanceof Mob mob && mob.isNoAi();
        if (walking(scripted, entity.getDeltaMovement().horizontalDistanceSqr(), entity.onGround())
                || entity.isPassenger() || entity.isSleeping() || entity.isInWater()) {
            return Busy.MOVING;
        }
        if (trading(entity)) {
            return Busy.TRADING;
        }
        return Busy.NONE;
    }

    /**
     * 在走或离地。看速度不看位移：剧本把演员挪到座位上不算在走。没有 AI 的（scripted）不走物理步，速度推不动他、也不会自己消，
     * 着地标记也不更新，两样都不看；不然被人挤一下，坐着的就一直当他在走、站起来不坐回去。
     */
    static boolean walking(boolean scripted, double speedSquared, boolean onGround) {
        return !scripted && (speedSquared > MOVING_STEP * MOVING_STEP || !onGround);
    }

    private static boolean trading(LivingEntity entity) {
        return entity instanceof AbstractVillager merchant && merchant.getTradingPlayer() != null;
    }

    // ------------------------------------------------------------------ 平常

    private static void advance(LivingEntity entity, Stay stay, long now) {
        List<String> work = pool(entity);
        boolean wanted = stay.pose != null && work.contains(stay.pose);
        switch (stay.phase) {
            // 剧本请来摆活计的到场 1 s 就摆；走停下来的先垂手站一会儿。
            case AWAY -> {
                stay.offered = work;
                anchor(entity, stay, now, work.isEmpty() ? ANCHOR_AFTER_MOVING : SCRIPTED_REST);
            }
            case FIGHTING -> {
                if (now - stay.calmSince >= CALM_DOWN_TICKS) {
                    guardDown(entity, stay, now);
                }
            }
            case GUARD_UP -> {
                // 抬拳抬到一半就脱战了：照样抬完，再按脱战放下。
                if (now >= stay.until) {
                    fightStance(entity, stay, now);
                }
            }
            case GUARD_DOWN -> {
                if (now >= stay.until) {
                    anchor(entity, stay, now, randomBetween(entity, ANCHOR_MIN, ANCHOR_MAX));
                }
            }
            case CALM -> calm(entity, stay, work, now);
            case CALM_ENTER -> {
                if (now >= stay.until) {
                    holdCalm(entity, stay, now);
                }
            }
            case CALM_EXIT -> {
                if (now >= stay.until) {
                    afterExit(entity, stay, work, now);
                }
            }
            case GESTURING -> {
                if (now >= stay.until) {
                    endGesture(entity, stay, wanted, now);
                }
            }
            case ENTERING -> {
                if (now >= stay.until) {
                    hold(entity, stay, work, now);
                }
            }
            case HOLDING -> {
                if (!wanted || now >= stay.until && stay.gestures.isEmpty()) {
                    leave(entity, stay, now);
                } else if (!stay.gestures.isEmpty()) {
                    startGesture(entity, stay, now);
                }
            }
            case LEAVING, RISING -> {
                if (now >= stay.until) {
                    anchor(entity, stay, now, REST_AFTER_INTERRUPT);
                }
            }
            case WARMING, SLEEVED -> {
                if (wanted && !stay.gestures.isEmpty()) {
                    startGesture(entity, stay, now);
                } else {
                    sit(entity, stay, work, now);
                }
            }
            case SITTING_DOWN, TUCKING -> sit(entity, stay, work, now);
        }
    }

    /** 播着平和循环：有手势先播（摆着别的姿态的先收回垂手站）；有专门活计的到点去摆活计；到点换下一种平和姿态（经垂手站）。 */
    private static void calm(LivingEntity entity, Stay stay, List<String> work, long now) {
        if (!stay.gestures.isEmpty()) {
            if (stay.calm.equals(HANDS_DOWN)) {
                startGesture(entity, stay, now);
            } else {
                stay.resumeCalm = stay.calm;
                exitCalm(entity, stay, now);
            }
            return;
        }
        List<String> calms = calms(entity);
        boolean wanted = stay.calm.equals(HANDS_DOWN) || calms.contains(stay.calm);
        // 宿主刚派下活计，不等眼下这种姿态到点（轮着换的一种要摆 20–50 s，只指定一种的站定以后没有到点），马上去摆。
        boolean called = !work.isEmpty() && !explicitCalm(entity)
                && (stay.until == Long.MAX_VALUE || !stay.offered.containsAll(work));
        stay.offered = work;
        if (now < stay.until && wanted && !called) {
            return;
        }
        if (!stay.calm.equals(HANDS_DOWN)) {
            // 换姿态、去摆活计都先收回垂手站。
            exitCalm(entity, stay, now);
            return;
        }
        if (!work.isEmpty() && (stay.workNext || !explicitCalm(entity))) {
            stay.workNext = false;
            start(entity, stay, work, now);
            return;
        }
        stay.workNext = true;
        String next = calmReady(entity) ? nextCalm(calms, stay.lastCalm) : null;
        if (next == null) {
            stay.until = Long.MAX_VALUE;
            return;
        }
        enterCalm(entity, stay, next, now);
    }

    /** 回到垂手站，歇 rest tick 再换姿态。平和剪辑不在索引里时什么都不播。 */
    private static void anchor(LivingEntity entity, Stay stay, long now, int rest) {
        stay.calm = HANDS_DOWN;
        if (calmReady(entity)) {
            play(entity, stay, Phase.CALM, calmLoop(HANDS_DOWN), now + rest);
        } else {
            stopClip(entity, stay);
            stay.phase = Phase.CALM;
            stay.until = now + rest;
        }
    }

    private static void enterCalm(LivingEntity entity, Stay stay, String calm, long now) {
        stay.calm = calm;
        stay.lastCalm = calm;
        if (has(entity, calmEnter(calm))) {
            play(entity, stay, Phase.CALM_ENTER, calmEnter(calm), now + ticks(entity, calmEnter(calm)));
        } else {
            holdCalm(entity, stay, now);
        }
    }

    private static void holdCalm(LivingEntity entity, Stay stay, long now) {
        // 只指定了一种的一直摆着；两种以上的摆 20–50 s 换。
        long until = alternatives(calms(entity)) > 1 ? now + randomBetween(entity, CALM_HOLD_MIN, CALM_HOLD_MAX)
                : Long.MAX_VALUE;
        play(entity, stay, Phase.CALM, calmLoop(stay.calm), until);
    }

    private static void exitCalm(LivingEntity entity, Stay stay, long now) {
        if (has(entity, calmExit(stay.calm))) {
            play(entity, stay, Phase.CALM_EXIT, calmExit(stay.calm), now + ticks(entity, calmExit(stay.calm)));
        } else {
            stay.phase = Phase.CALM_EXIT;
            stay.until = now;
        }
    }

    private static void afterExit(LivingEntity entity, Stay stay, List<String> work, long now) {
        stay.calm = HANDS_DOWN;
        if (!stay.gestures.isEmpty()) {
            stay.phase = Phase.CALM;
            startGesture(entity, stay, now);
        } else if (!work.isEmpty() && !trading(entity) && (stay.workNext || !explicitCalm(entity))) {
            stay.resumeCalm = null;
            stay.workNext = false;
            start(entity, stay, work, now);
        } else {
            stay.resumeCalm = null;
            anchor(entity, stay, now, randomBetween(entity, ANCHOR_MIN, ANCHOR_MAX));
        }
    }

    private static long alternatives(List<String> calms) {
        return calms.stream().filter(calm -> !calm.equals(HANDS_DOWN)).count();
    }

    // ------------------------------------------------------------------ 打斗、走动、交易、交谈

    private static void fight(LivingEntity entity, Stay stay, long now) {
        stay.calmSince = now;
        stay.gestures.clear();
        settleGesture(entity, stay);
        switch (stay.phase) {
            case FIGHTING -> {
                // 拳架在自动层上。
            }
            case GUARD_UP, RISING, LEAVING -> {
                if (now >= stay.until) {
                    fightStance(entity, stay, now);
                }
            }
            case SITTING_DOWN, WARMING, TUCKING, SLEEVED -> quickRise(entity, stay, now);
            case ENTERING, HOLDING -> quickLeave(entity, stay, now);
            case AWAY -> fightStance(entity, stay, now);
            default -> guardUp(entity, stay, now);
        }
    }

    private static void guardUp(LivingEntity entity, Stay stay, long now) {
        stay.pose = null;
        stay.calm = HANDS_DOWN;
        if (has(entity, "calm_guard_up")) {
            play(entity, stay, Phase.GUARD_UP, "calm_guard_up", now + ticks(entity, "calm_guard_up"));
        } else {
            fightStance(entity, stay, now);
        }
    }

    private static void guardDown(LivingEntity entity, Stay stay, long now) {
        if (has(entity, "calm_guard_down")) {
            play(entity, stay, Phase.GUARD_DOWN, "calm_guard_down", now + ticks(entity, "calm_guard_down"));
        } else {
            anchor(entity, stay, now, randomBetween(entity, ANCHOR_MIN, ANCHOR_MAX));
        }
    }

    /** 停下本控制器的片段，露出自动层的拳架（打斗、格挡、挥砍都在那一层）。 */
    private static void fightStance(LivingEntity entity, Stay stay, long now) {
        stopClip(entity, stay);
        stay.pose = null;
        stay.phase = Phase.FIGHTING;
        stay.until = now;
    }

    /** 摆着活计时进打斗：有快版退出段播快版，没有就播退出段，播完交给拳架；都没有就直接交给拳架。 */
    private static void quickLeave(LivingEntity entity, Stay stay, long now) {
        stay.last = stay.pose;
        if (has(entity, quickExit(stay.pose))) {
            play(entity, stay, Phase.LEAVING, quickExit(stay.pose), now + ticks(entity, quickExit(stay.pose)));
        } else if (has(entity, exit(stay.pose))) {
            play(entity, stay, Phase.LEAVING, exit(stay.pose), now + ticks(entity, exit(stay.pose)));
        } else {
            fightStance(entity, stay, now);
        }
    }

    private static void away(LivingEntity entity, Stay stay) {
        // 走起来就停下，露出自动层的走、跑、游、骑。坐着的不会在走（剧本挪座位看速度不看位移）。
        if (stay.phase == Phase.FIGHTING) {
            return;
        }
        stopClip(entity, stay);
        stay.phase = Phase.AWAY;
        stay.gestures.clear();
        stay.facing = null;
        stay.resumeCalm = null;
        if (stay.pose != null) {
            stay.last = stay.pose;
        }
        stay.pose = null;
        stay.calm = HANDS_DOWN;
    }

    private static void trade(LivingEntity entity, Stay stay, long now) {
        // 交易时原版递东西的动作（优先级高）盖在上面；底下站着的收回垂手站。
        switch (stay.phase) {
            case CALM, CALM_ENTER -> {
                if (!stay.calm.equals(HANDS_DOWN)) {
                    stay.resumeCalm = stay.calm;
                    exitCalm(entity, stay, now);
                } else {
                    stay.until = Math.max(stay.until, now + ANCHOR_MIN);
                }
            }
            case ENTERING, HOLDING -> leave(entity, stay, now);
            default -> advance(entity, stay, now);
        }
    }

    private static void talk(LivingEntity entity, Stay stay, long now) {
        if (grounded(entity)) {
            return;
        }
        switch (stay.phase) {
            case WARMING -> tuck(entity, stay, now);
            case ENTERING, HOLDING -> {
                leave(entity, stay, now);
                queueTalkGesture(entity, stay);
            }
            case CALM_ENTER -> {
                stay.resumeCalm = stay.calm;
                exitCalm(entity, stay, now);
                queueTalkGesture(entity, stay);
            }
            case CALM, CALM_EXIT, AWAY, LEAVING -> queueTalkGesture(entity, stay);
            default -> {
                // 打斗、已经在播手势、坐着收袖：不打断。
            }
        }
    }

    private static void queueTalkGesture(LivingEntity entity, Stay stay) {
        // 宿主同一 tick 点了别的手势（例如给东西那一下）就只播那个，不再加说话手势。
        if (!stay.gestures.isEmpty() || stay.phase == Phase.GESTURING) {
            return;
        }
        for (int tried = 0; tried < TALK_GESTURES.size(); tried++) {
            String name = TALK_GESTURES.get(Math.floorMod(stay.talks++, TALK_GESTURES.size()));
            if (has(entity, gesture(name))) {
                stay.gestures.add(name);
                return;
            }
        }
    }

    // ------------------------------------------------------------------ 手势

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
            default -> {
                // 说完回到自己的平和姿态：原来摆着别的姿态的，从垂手站再进回去。
                String back = stay.resumeCalm;
                stay.resumeCalm = null;
                List<String> work = pool(entity);
                if (entity.entityTags().contains(WORK_AFTER_GESTURE_TAG) && !work.isEmpty()
                        && !work.contains(CAMPFIRE)) {
                    stay.calm = HANDS_DOWN;
                    stay.workNext = false;
                    stay.pose = choose(work, stay.last, entity.getRandom().nextInt());
                    hold(entity, stay, work, now);
                } else if (back != null && !back.equals(HANDS_DOWN) && calms(entity).contains(back)) {
                    enterCalm(entity, stay, back, now);
                } else if (entity instanceof Mob mob && mob.isNoAi() && !pool(entity).isEmpty()) {
                    // 剧本演员的手势接着就是剧本点的活计（算命人生完火坐下摆卦）：和到场一样歇 1 s 就摆，不按平常歇 6–15 s。
                    anchor(entity, stay, now, SCRIPTED_REST);
                } else {
                    anchor(entity, stay, now, randomBetween(entity, ANCHOR_MIN, ANCHOR_MAX));
                }
            }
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

    private static void settleGesture(LivingEntity entity, Stay stay) {
        // 打断、挨打时正在播手势：当它回到了原来那一段再按那一段处理。站着的片段由随后的退出、抬拳换掉；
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

    // ------------------------------------------------------------------ 专门活计（标签指定）

    private static void start(LivingEntity entity, Stay stay, List<String> work, long now) {
        stay.pose = choose(work, stay.last, entity.getRandom().nextInt());
        if (stay.pose.equals(CAMPFIRE)) {
            play(entity, stay, Phase.SITTING_DOWN, "campfire_sit_down", now + ticks(entity, "campfire_sit_down"));
        } else if (has(entity, enter(stay.pose))) {
            play(entity, stay, Phase.ENTERING, enter(stay.pose), now + ticks(entity, enter(stay.pose)));
        } else {
            hold(entity, stay, work, now);
        }
    }

    private static void hold(LivingEntity entity, Stay stay, List<String> work, long now) {
        // 只指定了一种、又没指定平和姿态的一直摆着；能换的摆 20–60 s。
        long until = Long.MAX_VALUE;
        if (work.size() > 1 || explicitCalm(entity)) {
            until = now + randomBetween(entity, HOLD_MIN, HOLD_MAX);
        }
        play(entity, stay, Phase.HOLDING, loop(stay.pose), until);
    }

    private static void leave(LivingEntity entity, Stay stay, long now) {
        stay.last = stay.pose;
        if (has(entity, exit(stay.pose))) {
            play(entity, stay, Phase.LEAVING, exit(stay.pose), now + ticks(entity, exit(stay.pose)));
        } else {
            stay.pose = null;
            stay.phase = Phase.LEAVING;
            stay.until = now;
        }
    }

    private static void sit(LivingEntity entity, Stay stay, List<String> work, long now) {
        // 坐下 → 烤火；有收袖标签或在交易时收手入袖 → 抱袖。撤了火边标签就起身：抱着袖播整段起身，烤着火播快版。
        boolean wanted = work.contains(CAMPFIRE);
        boolean sleeves = entity.entityTags().contains(SLEEVES_TAG) || trading(entity);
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
            stay.last = stay.pose;
            play(entity, stay, Phase.RISING, "campfire_stand_up", now + ticks(entity, "campfire_stand_up"));
        } else {
            quickRise(entity, stay, now);
        }
    }

    private static void quickRise(LivingEntity entity, Stay stay, long now) {
        stay.last = stay.pose;
        play(entity, stay, Phase.RISING, "campfire_stand_up_quick", now + ticks(entity, "campfire_stand_up_quick"));
    }

    // ------------------------------------------------------------------ 放手

    /** 不再归本控制器管（标签撤了、或只为手势来的）：播完排着的手势、退出段、起身再停下，不再管它。 */
    private static void letGo(LivingEntity entity, Stay stay, long now) {
        switch (stay.phase) {
            case GESTURING -> {
                holdFacing(entity, stay);
                if (now >= stay.until) {
                    if (!stay.gestures.isEmpty()) {
                        startGesture(entity, stay, now);
                    } else {
                        release(entity, stay);
                    }
                }
            }
            case ENTERING, HOLDING -> leave(entity, stay, now);
            case WARMING, SLEEVED, SITTING_DOWN, TUCKING -> riseFrom(entity, stay, now);
            case CALM, CALM_ENTER -> {
                if (!stay.calm.equals(HANDS_DOWN)) {
                    exitCalm(entity, stay, now);
                } else if (!stay.gestures.isEmpty()) {
                    startGesture(entity, stay, now);
                } else {
                    release(entity, stay);
                }
            }
            case LEAVING, RISING, CALM_EXIT, GUARD_UP, GUARD_DOWN -> {
                if (now >= stay.until) {
                    stay.calm = HANDS_DOWN;
                    stopClip(entity, stay);
                    stay.phase = Phase.AWAY;
                }
            }
            case AWAY, FIGHTING -> {
                if (!stay.gestures.isEmpty()) {
                    startGesture(entity, stay, now);
                } else {
                    release(entity, stay);
                }
            }
        }
    }

    // ------------------------------------------------------------------ 受击

    static void hurt(LivingEntity entity) {
        Stay stay = STAYS.get(entity.getUUID());
        if (stay == null) {
            return;
        }
        long now = entity.level().getGameTime();
        stay.lastHurt = now;
        stay.calmSince = now;
        // 挨打前排着的手势作废；挨打之后宿主再点的照常排上（例如起身后溜走）。
        stay.gestures.clear();
        settleGesture(entity, stay);
        switch (stay.phase) {
            case SITTING_DOWN, WARMING, TUCKING, SLEEVED -> quickRise(entity, stay, now);
            case ENTERING, HOLDING -> {
                stay.last = stay.pose;
                if (has(entity, quickExit(stay.pose))) {
                    play(entity, stay, Phase.LEAVING, quickExit(stay.pose), now + ticks(entity, quickExit(stay.pose)));
                } else {
                    fightStance(entity, stay, now);
                }
            }
            case LEAVING -> {
                if (stay.clip == null || stay.last == null || !stay.clip.startsWith(quickExit(stay.last))) {
                    fightStance(entity, stay, now);
                }
            }
            case FIGHTING, GUARD_UP, RISING, AWAY -> {
                // 已经在打、在起身，或者在走：不另播。
            }
            default -> guardUp(entity, stay, now);
        }
    }

    // ------------------------------------------------------------------ 播放

    private static int randomBetween(LivingEntity entity, int low, int high) {
        return entity.getRandom().nextIntBetweenInclusive(low, high);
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
        // 全走一条接力道：上一段末帧就是下一段首帧，客户端直接从上一段接过去，不露出底下的拳架。
        String next = clip + suffix(entity);
        MobAnimationServer.playInLane(entity, next, LANE);
        stay.clip = next;
        stay.phase = phase;
        stay.until = until;
    }

    private static void stopClip(LivingEntity entity, Stay stay) {
        if (stay.clip != null) {
            MobAnimationServer.stop(entity, stay.clip);
            stay.clip = null;
        }
    }

    private static void release(LivingEntity entity, Stay stay) {
        stopClip(entity, stay);
        STAYS.remove(entity.getUUID());
    }

    private static void report(String message) {
        // 数据写错（名字拼错、剪辑还没进索引）每条只报一次，不刷屏。
        if (REPORTED.add(message)) {
            LOG.warn(message);
        }
    }

    static String suffix(LivingEntity entity) {
        // 村民、流浪商人挂袍子；女巫、灾厄村民的胯、胸、头和村民几何一样，都用村民骨架版。换了玩家骨架的（剧情人物穿专属皮肤）
        // 和别的生物用玩家版。
        if (entity.entityTags().contains(PLAYER_SKELETON_TAG)) {
            return "";
        }
        if (entity instanceof AbstractVillager || entity instanceof Witch || entity instanceof AbstractIllager) {
            return ROBED_SUFFIX;
        }
        return "";
    }
}
