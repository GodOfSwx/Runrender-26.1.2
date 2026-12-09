package dev.runrender.runtime.client;

import net.minecraft.world.phys.Vec3;

/** The editor's placement origin and horizontal axes, independent of VDF phase handoffs. */
record WorkbenchAnchor(Vec3 origin, double forwardX, double forwardZ) {
    Vec3 position(double offX, double offY, double offZ) {
        return origin.add(-forwardZ * offX + forwardX * offZ, offY, forwardX * offX + forwardZ * offZ);
    }

    void appendMarker(VfxGeometry target, double offX, double offY, double offZ, double yawDeg) {
        Vec3 position = position(offX, offY, offZ);
        double rightX = -forwardZ, rightZ = forwardX;
        double yaw = Math.toRadians(yawDeg);
        double cos = Math.cos(yaw), sin = Math.sin(yaw);
        target.appendBasisAxisMarker(
                position.x, position.y, position.z,
                rightX * cos - rightZ * sin, 0, rightX * sin + rightZ * cos,
                0, 1, 0,
                forwardX * cos - forwardZ * sin, 0, forwardX * sin + forwardZ * cos,
                0.45);
    }
}
