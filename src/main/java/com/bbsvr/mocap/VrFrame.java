package com.bbsvr.mocap;

import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;

/** One interpolated Vivecraft pose. Positions and rotations are in Minecraft world space. */
public record VrFrame(
    Vec3d headPosition,
    float headYaw,
    float headPitch,
    Quaternionf headRotation,
    Vec3d leftHand,
    Quaternionf leftHandRotation,
    Vec3d rightHand,
    Quaternionf rightHandRotation,
    Vec3d leftElbow,
    Vec3d rightElbow,
    Vec3d leftFoot,
    Vec3d rightFoot,
    Quaternionf leftFootRotation,
    Quaternionf rightFootRotation,
    Vec3d leftKnee,
    Vec3d rightKnee,
    Vec3d waist,
    Quaternionf waistRotation,
    float waistYaw,
    boolean seated
)
{
}
