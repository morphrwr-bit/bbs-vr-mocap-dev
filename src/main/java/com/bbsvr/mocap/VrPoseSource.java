package com.bbsvr.mocap;

import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.vivecraft.api.client.VRClientAPI;
import org.vivecraft.api.data.VRBodyPart;
import org.vivecraft.api.data.VRBodyPartData;
import org.vivecraft.api.data.VRPose;

/**
 * The only class that touches Vivecraft. It reads the full public pose rather than only the
 * two controller positions, and tolerates body parts that are not tracked in the active FBT mode.
 */
public final class VrPoseSource
{
    private VrPoseSource()
    {}

    /** @return null when Vivecraft is not active or no world-space pose is available yet */
    public static VrFrame read()
    {
        VRClientAPI api = VRClientAPI.instance();

        if (api == null || !api.isVRActive())
        {
            return null;
        }

        /* This recorder is driven from END_CLIENT_TICK, so use the matching post-tick snapshot. */
        VRPose pose = api.getPostTickWorldPose();

        if (pose == null)
        {
            return null;
        }

        VRBodyPartData head = pose.getHead();
        VRBodyPartData main = pose.getMainHand();
        VRBodyPartData off = pose.getOffHand();

        if (head == null)
        {
            return null;
        }

        /* Vivecraft's main/off-hand names follow the user's dominant-hand setting. */
        VRBodyPartData left = pose.isLeftHanded() ? main : off;
        VRBodyPartData right = pose.isLeftHanded() ? off : main;

        return new VrFrame(
            pos(head), rotation(head),
            pos(left), rotation(left),
            pos(right), rotation(right),
            pos(pose.getBodyPartData(VRBodyPart.LEFT_ELBOW)),
            pos(pose.getBodyPartData(VRBodyPart.RIGHT_ELBOW)),
            pos(pose.getBodyPartData(VRBodyPart.LEFT_FOOT)),
            pos(pose.getBodyPartData(VRBodyPart.RIGHT_FOOT)),
            pos(pose.getBodyPartData(VRBodyPart.LEFT_KNEE)),
            pos(pose.getBodyPartData(VRBodyPart.RIGHT_KNEE)),
            pos(pose.getBodyPartData(VRBodyPart.WAIST)),
            rotation(pose.getBodyPartData(VRBodyPart.WAIST))
        );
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
