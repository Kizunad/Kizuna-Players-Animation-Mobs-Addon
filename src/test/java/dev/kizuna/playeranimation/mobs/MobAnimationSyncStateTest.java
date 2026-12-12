package dev.kizuna.playeranimation.mobs;

import static org.junit.jupiter.api.Assertions.*;

import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationRequest;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Play;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class MobAnimationSyncStateTest {
    @Test
    void trackingSnapshotPreservesIdentityAndStartTick() {
        MobAnimationSyncState state = new MobAnimationSyncState();
        UUID entity = UUID.randomUUID();
        EntityAnimationRequest first = play("first", "walk");
        state.play(entity, first);
        List<EntityAnimationRequest> snapshot = state.snapshot(entity);
        state.play(entity, play("second", "walk"));
        assertEquals(List.of(first), snapshot);
        assertEquals("second", state.snapshot(entity).get(0).getRequestId());
        assertEquals(first.getPlay().getStartTick(), state.snapshot(entity).get(0).getPlay().getStartTick());
    }

    @Test
    void laneKeepsOnlyItsLatestClip() {
        // 接力道上换了一段，后来的观察者只收到最新那段；别的道、没写道的不受影响。
        MobAnimationSyncState state = new MobAnimationSyncState();
        UUID entity = UUID.randomUUID();
        state.play(entity, play("plain", "walk"));
        assertEquals(List.of(), state.play(entity, inLane("sit", "sit", "idle")));
        assertEquals(List.of(), state.play(entity, inLane("other", "wave", "other")));
        assertEquals(List.of("sit"), state.play(entity, inLane("nod", "nod", "idle")), "要补发停止的是被接过去的那段");
        assertEquals(List.of(), state.play(entity, inLane("nod", "nod", "idle")), "重播自己不用停自己");
        assertEquals(List.of("plain", "other", "nod"),
                state.snapshot(entity).stream().map(EntityAnimationRequest::getRequestId).toList());
    }

    @Test
    void selectiveStopAndRemovalDoNotAffectOtherEntities() {
        MobAnimationSyncState state = new MobAnimationSyncState();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        state.play(first, play("walk", "walk"));
        state.play(first, play("run", "run"));
        state.play(second, play("other", "walk"));
        state.stop(first, "walk");
        assertEquals("run", state.snapshot(first).get(0).getPlay().getAnimationId());
        state.stop(first, null);
        assertTrue(state.snapshot(first).isEmpty());
        assertEquals(1, state.snapshot(second).size());
        state.clear();
        assertTrue(state.entities().isEmpty());
    }

    private static EntityAnimationRequest inLane(String requestId, String animation, String lane) {
        EntityAnimationRequest request = play(requestId, animation);
        return request.toBuilder().setPlay(request.getPlay().toBuilder().setLane(lane)).build();
    }

    private static EntityAnimationRequest play(String requestId, String animation) {
        Play operation = Play.newBuilder()
                .setEntityId(1)
                .setAnimationId(animation)
                .setStartTick(1)
                .build();
        return EntityAnimationRequest.newBuilder()
                .setRequestId(requestId)
                .setPlay(operation)
                .build();
    }
}
