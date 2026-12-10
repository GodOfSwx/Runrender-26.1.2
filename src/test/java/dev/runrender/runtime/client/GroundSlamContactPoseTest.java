package dev.runrender.runtime.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

final class GroundSlamContactPoseTest {
    @Test
    void rightFistReachesForwardAtImpactWithoutSnappingAcrossTheClipBoundary() throws Exception {
        try (var stream = getClass().getResourceAsStream("/assets/runrender/player_animations/ground_slam.json")) {
            assertNotNull(stream);
            var clips = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("animations");
            var windup = clips.getAsJsonObject("ground_slam_windup").getAsJsonObject("bones");
            var impact = clips.getAsJsonObject("ground_slam_impact").getAsJsonObject("bones");

            assertTrue(vector(windup, "right_arm", "rotation", "0.49").x < -90f, "arm winds up forward");
            assertEquals(vector(windup, "right_arm", "rotation", "0.70"), vector(impact, "right_arm", "rotation", "0.0"));
            assertEquals(vector(windup, "body", "position", "0.70"), vector(impact, "body", "position", "0.0"));
            var nearContact = straightArmTip(windup, "0.70");
            var contact = straightArmTip(impact, "0.0");
            assertTrue(contact.y >= 0 && contact.y <= 1.25f, "straight fist is close to the model floor");
            assertTrue(contact.z < -5.0f, "fist lands in front of the avatar");
            assertTrue(nearContact.y - contact.y > 0.35f && nearContact.y - contact.y < 1.0f,
                    "windup stops just above impact height, not on or far above the floor");
            assertEquals(contact, straightArmTip(impact, "0.05"), "hold the contact through the active tick");
            assertEquals(new Vector3f(), vector(impact, "right_arm", "position", "0.55"));
            assertEquals(new Vector3f(), vector(impact, "right_arm", "rotation", "0.55"));
        }
    }

    private static Vector3f straightArmTip(JsonObject pose, String time) {
        var joint = pose.getAsJsonObject("right_arm").getAsJsonObject("bend");
        assertEquals(0f, joint.getAsJsonObject(time).get("value").getAsFloat());
        var body = vector(pose, "body", "position", time);
        var armPos = vector(pose, "right_arm", "position", time);
        var armRot = vector(pose, "right_arm", "rotation", time).mul((float) (Math.PI / 180));
        // PAL's standing third-person rig: shoulder is 22 px high and the lower face
        // of the vanilla hand is 10 px from that pivot. This is a model-space check,
        // not a substitute for in-game rendering on terrain.
        var end = new Vector3f(0, 10, 0).rotateX(armRot.x).rotateY(armRot.y).rotateZ(armRot.z);
        return new Vector3f(body.x + armPos.x, 22 + body.y + armPos.y - end.y,
                body.z + armPos.z + end.z);
    }

    private static Vector3f vector(JsonObject pose, String bone, String track, String time) {
        var a = pose.getAsJsonObject(bone).getAsJsonObject(track).getAsJsonObject(time).getAsJsonArray("vector");
        return new Vector3f(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
    }
}
