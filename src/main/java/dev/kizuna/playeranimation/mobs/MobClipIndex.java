package dev.kizuna.playeranimation.mobs;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PA 打包的剪辑索引：日常姿态、手势按这里的时长排段，不在 Java 里写死刻数。加一段剪辑只要进 PA 的索引，PA-Mobs 不用改。
 * <p>
 * 索引（{@code assets/kizuna_players_animation/player_anim_index.json}）第一次用到时读一次；每段剪辑的时长第一次问到时
 * 打开那段剪辑读 {@code animation_length}，按 20 tick/s 向上取整（和 PA 给玩家动作排到期的算法一样，末帧落在两 tick
 * 之间时也播得到）。服务端、客户端都能查；宿主（例如剧情仓的加载器）可以在启动时用 {@link #has} 核对数据里写的动作名。
 */
public final class MobClipIndex {
    private static final String ROOT = "assets/kizuna_players_animation/";
    private static final String INDEX = ROOT + "player_anim_index.json";
    private static final BigDecimal TICKS_PER_SECOND = BigDecimal.valueOf(20);
    private static final Map<String, Integer> TICKS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> EXTRA = new ConcurrentHashMap<>();

    private MobClipIndex() {
        // 只有静态入口。
    }

    /** PA 的剪辑索引里有没有这段（完整 ID，含 {@code _robed} 后缀）。 */
    public static boolean has(String id) {
        return EXTRA.containsKey(id) || Files.ENTRIES.containsKey(id);
    }

    /** 这段剪辑播一遍要多少 tick（向上取整）；索引里没有时为空。循环段返回一遍的长度。 */
    public static OptionalInt ticks(String id) {
        Integer extra = EXTRA.get(id);
        if (extra != null) {
            return OptionalInt.of(extra);
        }
        String file = Files.ENTRIES.get(id);
        if (file == null) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(TICKS.computeIfAbsent(id, key -> readTicks(key, file)));
    }

    /** 只给本附属的 GameTest 用：登记一段不在 PA 索引里的测试剪辑及其时长。 */
    static void registerForTest(String id, int ticks) {
        EXTRA.put(id, ticks);
    }

    static int ticksOf(BigDecimal seconds) {
        return seconds.multiply(TICKS_PER_SECOND).setScale(0, RoundingMode.CEILING).intValueExact();
    }

    private static int readTicks(String id, String file) {
        try (Reader reader = open(ROOT + file)) {
            JsonObject animations = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("animations");
            for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
                if (entry.getKey().endsWith("." + id)) {
                    return ticksOf(entry.getValue().getAsJsonObject().get("animation_length").getAsBigDecimal());
                }
            }
            throw new IllegalStateException("剪辑文件 " + file + " 里没有 " + id);
        } catch (IOException exception) {
            throw new UncheckedIOException("读不了剪辑 " + file, exception);
        }
    }

    private static Reader open(String path) {
        // 走类加载器取资源：游戏里 Fabric 的类加载器能看到 PA 的 JAR，单测里 PA 在类路径上，两边同一条路。
        InputStream stream = MobClipIndex.class.getClassLoader().getResourceAsStream(path);
        if (stream == null) {
            throw new IllegalStateException("缺少 PA 资源 " + path + "（PA-Mobs 硬依赖 PA）");
        }
        return new InputStreamReader(stream, StandardCharsets.UTF_8);
    }

    private static final class Files {
        // 索引打在 PA 的 JAR 里，运行期不变，第一次用到时读一次：ID → 剪辑文件。
        static final Map<String, String> ENTRIES = read();

        private static Map<String, String> read() {
            try (Reader reader = open(INDEX)) {
                Map<String, String> entries = new HashMap<>();
                for (JsonElement element : JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("animations")) {
                    JsonObject entry = element.getAsJsonObject();
                    entries.put(entry.get("id").getAsString(), entry.get("file").getAsString());
                }
                return Map.copyOf(entries);
            } catch (IOException exception) {
                throw new UncheckedIOException("读不了 PA 的剪辑索引 " + INDEX, exception);
            }
        }
    }
}
