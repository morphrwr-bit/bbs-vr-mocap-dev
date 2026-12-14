package com.bbsvr.mocap;

import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;

/** A single Vivecraft pose in Minecraft world coordinates. */
public record VrFrame(
    Vec3d headPosition,
    Quaternionf headRotation,
    Vec3d leftHand,
    Quaternionf leftHandRotation,
    Vec3d rightHand,
    Quaternionf rightHandRotation,
    Vec3d leftElbow,
    Vec3d rightElbow,
    Vec3d leftFoot,
    Vec3d rightFoot,
    Vec3d leftKnee,
    Vec3d rightKnee,
    Vec3d waist,
    Quaternionf waistRotation
)
{
}
