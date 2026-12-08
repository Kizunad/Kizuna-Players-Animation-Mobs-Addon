package dev.kizuna.playeranimation.mobs;

import static org.junit.jupiter.api.Assertions.fail;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.kizuna.playeranimation.animation.AnimationClip;
import dev.kizuna.playeranimation.animation.AnimationEntry;
import dev.kizuna.playeranimation.animation.AnimationPlayer;
import dev.kizuna.playeranimation.model.Rig;
import dev.kizuna.playeranimation.model.RigLayout;
import dev.kizuna.playeranimation.model.Skeleton;
import dev.kizuna.playeranimation.model.SkinnedMesh;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * 生物几何快照：PA 改骨层级抽象（四足骨架）前后，本仓每份生物几何的解析、蒙皮和取样结果必须逐位相同。
 * 每份几何记网格（面、顶点、法线、UV、权重），再把 PA 索引里每段剪辑在 23%、51%、77% 三个时刻（错开关键帧网格）的全部骨矩阵和中点的顶点变形记下来。
 * 基准在 src/test/resources/mob-geometry-snapshot.txt，实际值每次写到 build/mob-geometry-snapshot.actual.txt；
 * 几何或剪辑有意改了，就用实际值替换基准，并在交付里说明。
 */
final class MobGeometrySnapshotTest {
    private static final String GEOMETRY = "/assets/kizuna_players_animation_mobs/geo/mob_skeletons.geo.json";
    private static final String PA = "/assets/kizuna_players_animation/";
    private static final String KEY_PREFIX = "animation.kizuna_players_animation.player.";
    private static final Path BASELINE = Path.of("src/test/resources/mob-geometry-snapshot.txt");
    private static final Path ACTUAL = Path.of("build/mob-geometry-snapshot.actual.txt");
    private static final double[] FRACTIONS = {0.23, 0.51, 0.77};
    private static final int MAX_MISMATCHES_SHOWN = 40;
    /** 按 PA 四足骨架注册的几何（同 MobGeometryAssets）。 */
    private static final Set<String> QUADRUPED = Set.of("geometry.mob.ravager");

    @Test
    void mobGeometryOutputMatchesTheBaselineBitForBit() throws Exception {
        JsonObject document = json(GEOMETRY);
        List<AnimationEntry> clips = clips();
        Map<String, String> actual = new LinkedHashMap<>();
        for (var element : document.getAsJsonArray("minecraft:geometry")) {
            String id = element.getAsJsonObject().getAsJsonObject("description").get("identifier").getAsString();
            RigLayout layout = QUADRUPED.contains(id) ? RigLayout.QUADRUPED : RigLayout.HUMANOID;
            Skeleton skeleton = Skeleton.parseEntity(document, id, layout);
            SkinnedMesh mesh = new SkinnedMesh(skeleton);
            actual.put("mesh/" + id, meshDigest(mesh));
            // 每份几何只放自己骨架的剪辑。
            actual.put("pose/" + id, poseDigest(clips.stream().filter(entry -> entry.rig() == layout).toList(),
                    skeleton, mesh, layout));
        }
        StringBuilder text = new StringBuilder();
        actual.forEach((key, digest) -> text.append(key).append(' ').append(digest).append('\n'));
        Files.createDirectories(ACTUAL.getParent());
        Files.writeString(ACTUAL, text, StandardCharsets.UTF_8);
        if (!Files.exists(BASELINE)) {
            fail("缺少基准 " + BASELINE + "；本次实际值已写到 " + ACTUAL);
        }
        Map<String, String> baseline = new LinkedHashMap<>();
        for (String line : Files.readAllLines(BASELINE, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                baseline.put(line.substring(0, line.indexOf(' ')), line.substring(line.indexOf(' ') + 1));
            }
        }
        List<String> mismatches = new ArrayList<>();
        baseline.forEach((key, digest) -> {
            if (!digest.equals(actual.get(key))) {
                mismatches.add((actual.containsKey(key) ? "变了 " : "少了 ") + key);
            }
        });
        actual.keySet().stream().filter(key -> !baseline.containsKey(key)).forEach(key -> mismatches.add("多了 " + key));
        if (!mismatches.isEmpty()) {
            fail(mismatches.size() + " 项和基准不同（实际值在 " + ACTUAL + "）：\n"
                    + String.join("\n", mismatches.subList(0, Math.min(MAX_MISMATCHES_SHOWN, mismatches.size()))));
        }
    }

    private static List<AnimationEntry> clips() throws Exception {
        List<AnimationEntry> clips = new ArrayList<>();
        for (var element : json(PA + "player_anim_index.json").getAsJsonArray("animations")) {
            JsonObject raw = element.getAsJsonObject();
            String id = raw.get("id").getAsString();
            AnimationClip clip = AnimationClip.parse(json(PA + raw.get("file").getAsString()), KEY_PREFIX + id,
                    error -> { }, AnimationEntry.rigOf(raw));
            clips.add(AnimationEntry.parse(raw, clip));
        }
        return clips;
    }

    private static String poseDigest(List<AnimationEntry> clips, Skeleton skeleton, SkinnedMesh mesh,
                                     RigLayout layout) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        Vector3f result = new Vector3f();
        for (AnimationEntry entry : clips) {
            AnimationPlayer player = new AnimationPlayer();
            player.play(entry, 0, new AnimationPlayer.PlaybackRequest(0, AnimationPlayer.Handedness.RIGHT,
                    "snapshot", null));
            for (double fraction : FRACTIONS) {
                double now = entry.clip().duration() * fraction;
                Matrix4f[] matrices = Rig.matrices(skeleton, player.sample(Rig.zeroPose(layout), now, false));
                for (Matrix4f matrix : matrices) {
                    ByteBuffer buffer = ByteBuffer.allocate(64);
                    for (float value : matrix.get(new float[16])) {
                        buffer.putFloat(value);
                    }
                    digest.update(buffer.array());
                }
                if (fraction == 0.51) {
                    for (SkinnedMesh.Surface surface : mesh.surfaces()) {
                        List<byte[]> vertices = new ArrayList<>();
                        for (SkinnedMesh.Vertex vertex : surface.vertices()) {
                            Vector3f moved = SkinnedMesh.deform(vertex, matrices, false, result);
                            vertices.add(ByteBuffer.allocate(12).putFloat(moved.x).putFloat(moved.y)
                                    .putFloat(moved.z).array());
                        }
                        sortedQuads(digest, vertices);
                    }
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String meshDigest(SkinnedMesh mesh) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (SkinnedMesh.Surface surface : mesh.surfaces()) {
            digest.update(String.valueOf(surface.bone()).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) (surface.outer() ? 1 : 0));
            digest.update(surface.part().getBytes(StandardCharsets.UTF_8));
            List<byte[]> vertices = new ArrayList<>();
            for (SkinnedMesh.Vertex vertex : surface.vertices()) {
                ByteBuffer buffer = ByteBuffer.allocate(4 * (8 + vertex.weights().length));
                buffer.putFloat(vertex.position().x()).putFloat(vertex.position().y()).putFloat(vertex.position().z());
                buffer.putFloat(vertex.normal().x()).putFloat(vertex.normal().y()).putFloat(vertex.normal().z());
                buffer.putFloat(vertex.u()).putFloat(vertex.v());
                for (float weight : vertex.weights()) {
                    buffer.putFloat(weight);
                }
                vertices.add(buffer.array());
            }
            sortedQuads(digest, vertices);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** 一个面的四边形按字节排序后再摘要：方块各面的烘焙顺序来自 JDK 不可变表，每次启动随机，和画出来的东西无关。 */
    private static void sortedQuads(MessageDigest digest, List<byte[]> vertices) {
        List<byte[]> quads = new ArrayList<>();
        for (int i = 0; i < vertices.size(); i += 4) {
            ByteBuffer quad = ByteBuffer.allocate(vertices.get(i).length * 4);
            for (int j = i; j < i + 4; j++) {
                quad.put(vertices.get(j));
            }
            quads.add(quad.array());
        }
        quads.sort(java.util.Arrays::compare);
        for (byte[] quad : quads) {
            digest.update(quad);
        }
    }

    private static JsonObject json(String resource) throws Exception {
        var stream = MobGeometrySnapshotTest.class.getResourceAsStream(resource);
        if (stream == null) {
            throw new AssertionError("缺少资源: " + resource);
        }
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }
}
