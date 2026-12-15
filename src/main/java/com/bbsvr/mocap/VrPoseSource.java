package com.bbsvr.mocap;

import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.vivecraft.api.client.VRClientAPI;
import org.vivecraft.api.data.VRBodyPart;
import org.vivecraft.api.data.VRBodyPartData;
import org.vivecraft.api.data.VRPose;

/** Reads the interpolated headset/controller pose used for per-frame VR rendering. */
public final class VrPoseSource
{
    private VrPoseSource()
    {}

    /** @return null when Vivecraft is inactive or its render pose is not available */
    public static VrFrame readRenderPose()
    {
        VRClientAPI api = VRClientAPI.instance();
        if (api == null || !api.isVRActive())
        {
            return null;
        }

        VRPose pose = api.getWorldRenderPose();
        if (pose == null)
        {
            return null;
        }

        VRBodyPartData head = pose.getHead();
        if (head == null)
        {
            return null;
        }

        VRBodyPartData main = pose.getMainHand();
        VRBodyPartData off = pose.getOffHand();
        VRBodyPartData left = pose.isLeftHanded() ? main : off;
        VRBodyPartData right = pose.isLeftHanded() ? off : main;

        VRBodyPartData waist = pose.getBodyPartData(VRBodyPart.WAIST);
        float waistYaw = waist == null ? Float.NaN : radiansToDegrees(waist.getYaw());

        return new VrFrame(
            pos(head), radiansToDegrees(head.getYaw()), radiansToDegrees(head.getPitch()), rotation(head),
            pos(left), rotation(left), pos(right), rotation(right),
            pos(pose.getBodyPartData(VRBodyPart.LEFT_ELBOW)),
            pos(pose.getBodyPartData(VRBodyPart.RIGHT_ELBOW)),
            pos(pose.getBodyPartData(VRBodyPart.LEFT_FOOT)),
            pos(pose.getBodyPartData(VRBodyPart.RIGHT_FOOT)),
            rotation(pose.getBodyPartData(VRBodyPart.LEFT_FOOT)),
            rotation(pose.getBodyPartData(VRBodyPart.RIGHT_FOOT)),
            pos(pose.getBodyPartData(VRBodyPart.LEFT_KNEE)),
            pos(pose.getBodyPartData(VRBodyPart.RIGHT_KNEE)),
            pos(waist), rotation(waist), waistYaw,
            pose.isSeated()
        );
    }

    /** Vivecraft exposes yaw, pitch and roll in radians; the recorder stores degrees. */
    private static float radiansToDegrees(double radians)
    {
        return (float) Math.toDegrees(radians);
    }

    private static Vec3d pos(VRBodyPartData part)
    {
        return part == null ? null : part.getPos();
    }

    private static Quaternionf rotation(VRBodyPartData part)
    {
        if (part == null || part.getRotation() == null)
        {
            return null;
        }

        return new Quaternionf(part.getRotation()).normalize();
    }
}
