package dev.kizuna.playeranimation.mobs;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Automatic;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.BindGeometry;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Clear;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationRequest;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Play;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.RegisterGeometry;
import dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.Stop;
import org.junit.jupiter.api.Test;

/** 12-04 云端深审 D4（cloud-deep-D4-pa-20261204.md）中 6、中 7 的回归测试。 */
class DeepReviewFixTest {
    @Test
    void serverMayOnlyPlayAndStop() {
        // 中 6：几何注册、单实体绑定、清层、自动层都只由本地客户端交给 PA，网络包里出现就丢。
        assertTrue(MobAnimationClient.fromServer(EntityAnimationRequest.newBuilder()
                .setPlay(Play.newBuilder().setEntityId(1).setAnimationId("walk")).build()));
        assertTrue(MobAnimationClient.fromServer(EntityAnimationRequest.newBuilder()
                .setStop(Stop.newBuilder().setEntityId(1).setAll(true)).build()));
        assertFalse(MobAnimationClient.fromServer(EntityAnimationRequest.newBuilder()
                .setRegisterGeometry(RegisterGeometry.newBuilder().setGeometryId("x")).build()));
        assertFalse(MobAnimationClient.fromServer(EntityAnimationRequest.newBuilder()
                .setBindGeometry(BindGeometry.newBuilder().setEntityId(1).setGeometryId("x")).build()));
        assertFalse(MobAnimationClient.fromServer(EntityAnimationRequest.newBuilder()
                .setClear(Clear.newBuilder().setEntityId(1)).build()));
        assertFalse(MobAnimationClient.fromServer(EntityAnimationRequest.newBuilder()
                .setAutomatic(Automatic.newBuilder().setEntityId(1)).build()));
        assertFalse(MobAnimationClient.fromServer(EntityAnimationRequest.getDefaultInstance()));
    }

    @Test
    void sameRejectionIsLoggedOnce() {
        // 中 7：同一实体、同一请求、同一原因只记一次；清空后（重载、换世界）再记。
        var log = new RejectionLog();
        assertTrue(log.first("automatic 7 ENTITY_NOT_LOADED"));
        assertFalse(log.first("automatic 7 ENTITY_NOT_LOADED"));
        assertTrue(log.first("automatic 8 ENTITY_NOT_LOADED"));
        log.clear();
        assertTrue(log.first("automatic 7 ENTITY_NOT_LOADED"));
    }

    @Test
    void rejectionKeyTellsEntitiesApart() {
        var response = dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol.EntityAnimationResponse
                .newBuilder().setCode(dev.kizuna.playeranimation.protocol.pb.EntityAnimationProtocol
                        .EntityAnimationResponse.Code.ENTITY_NOT_LOADED).build();
        String seven = MobAnimationClient.rejectionKey(EntityAnimationRequest.newBuilder()
                .setAutomatic(Automatic.newBuilder().setEntityId(7).setBaseAnimationId("idle")).build(), response);
        String eight = MobAnimationClient.rejectionKey(EntityAnimationRequest.newBuilder()
                .setAutomatic(Automatic.newBuilder().setEntityId(8).setBaseAnimationId("idle")).build(), response);
        assertFalse(seven.equals(eight));
    }
}
