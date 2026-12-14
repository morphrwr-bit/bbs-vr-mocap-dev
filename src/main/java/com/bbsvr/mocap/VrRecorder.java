package com.bbsvr.mocap;

import mchorse.bbs_mod.film.replays.Replay;
import mchorse.bbs_mod.film.replays.tracks.TrackId;
import mchorse.bbs_mod.settings.values.base.BaseValue;
import mchorse.bbs_mod.ui.film.UIFilmPanel;
import mchorse.bbs_mod.utils.keyframes.KeyframeChannel;
import mchorse.bbs_mod.utils.pose.Pose;
import mchorse.bbs_mod.utils.pose.PoseTransform;
import mchorse.bbs_mod.utils.pose.Transform;
import mchorse.bbs_mod.forms.forms.Form;
import mchorse.bbs_mod.forms.forms.ModelForm;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.world.RaycastContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Vivecraft recorder for BBS FS 2.7.
 *
 * Character motion is deliberately split into the two BBS form tracks requested by the user:
 * - the form's Transform property stores world translation and root rotation;
 * - the form's Pose property stores the skeleton pose (head, torso, arms and legs).
 *
 * Optional IK target/pole tracks are emitted beside those tracks. In HYBRID mode the FK pose is
 * kept as a fallback, so a model without a configured BBS IK chain still animates.
 */
public final class VrRecorder
{
    private static final String POSE_PROPERTY = "pose";
    private static final String TRANSFORM_PROPERTY = "transform";

    private static final double SHOULDER_HEIGHT = 1.37D;
    private static final double SHOULDER_OFFSET = 0.29D;
    private static final double ARM_BEND_DISTANCE = 0.30D;
    private static final double MAX_ARM_REACH = 0.82D;
    private static final double WALL_SKIN = 0.035D;
    private static final float POSITION_SMOOTHING = 0.72F;

    public enum CaptureMode
    {
        FK,
        IK,
        HYBRID;

        public CaptureMode next()
        {
            return switch (this)
            {
                case FK -> IK;
                case IK -> HYBRID;
                case HYBRID -> FK;
            };
        }
    }

    private static CaptureMode leftArmMode = CaptureMode.HYBRID;
    private static CaptureMode rightArmMode = CaptureMode.HYBRID;
    private static CaptureMode leftLegMode = CaptureMode.HYBRID;
    private static CaptureMode rightLegMode = CaptureMode.HYBRID;

    private static Replay replay;
    private static UIFilmPanel panel;
    private static int startTick;

    private static boolean recording;
    private static int elapsed;
    private static double gaitPhase;
    private static final List<VrSample> samples = new ArrayList<>();
    private static VrFrame previousFilteredFrame;
    private static boolean lastLeftArmIkSupported;
    private static boolean lastRightArmIkSupported;
    private static boolean lastLeftLegIkSupported;
    private static boolean lastRightLegIkSupported;

    private VrRecorder()
    {}

    public static boolean isRecording()
    {
        return recording;
    }

    public static boolean isArmed()
    {
        return replay != null;
    }

    public static void arm(UIFilmPanel filmPanel, Replay target)
    {
        if (recording)
        {
            return;
        }

        if (target == null || !(target.form.get() instanceof ModelForm))
        {
            say("VR mocap: select a replay with a BBS Model form first.");
            return;
        }

        panel = filmPanel;
        replay = target;
        startTick = filmPanel.getCursor();

        say("VR mocap armed at tick " + startTick + ". Close the editor, enter VR and press the record button.");
    }

    public static void toggle()
    {
        if (recording)
        {
            stop();
        }
        else
        {
            start();
        }
    }

    public static void cycleLeftArmMode()
    {
        leftArmMode = leftArmMode.next();
        say("Left arm capture: " + leftArmMode);
    }

    public static void cycleRightArmMode()
    {
        rightArmMode = rightArmMode.next();
        say("Right arm capture: " + rightArmMode);
    }

    public static void cycleLeftLegMode()
    {
        leftLegMode = leftLegMode.next();
        say("Left leg capture: " + leftLegMode);
    }

    public static void cycleRightLegMode()
    {
        rightLegMode = rightLegMode.next();
        say("Right leg capture: " + rightLegMode);
    }

    private static void start()
    {
        if (replay == null)
        {
            say("VR mocap: nothing armed. Open a film, select a Model replay and press Arm VR recording.");
            return;
        }

        VrFrame first = VrPoseSource.read();

        if (first == null)
        {
            say("VR mocap: Vivecraft is not in VR mode or its pose is not available.");
            return;
        }

        samples.clear();
        elapsed = 0;
        gaitPhase = 0D;
        previousFilteredFrame = null;
        recording = true;
        say("VR mocap: RECORDING... (arms: " + leftArmMode + "/" + rightArmMode + ")");
    }

    private static void stop()
    {
        recording = false;

        if (samples.isEmpty())
        {
            say("VR mocap: nothing was recorded.");
            return;
        }

        try
        {
            String report = write();
            say("VR mocap: stopped, " + samples.size() + " samples written. " + report);
        }
        catch (RuntimeException exception)
        {
            say("VR mocap: could not write tracks: " + exception.getClass().getSimpleName());
            exception.printStackTrace();
        }
        finally
        {
            samples.clear();
            previousFilteredFrame = null;
        }
    }

    /** Called once per client tick. */
    public static void tick(MinecraftClient client)
    {
        if (!recording)
        {
            return;
        }

        /* Advance film time even when one tracking sample is temporarily unavailable. */
        int sampleTick = startTick + elapsed++;
        ClientPlayerEntity player = client.player;
        if (player == null)
        {
            return;
        }

        VrFrame rawFrame = VrPoseSource.read();
        if (rawFrame == null || rawFrame.headPosition() == null)
        {
            return;
        }

        VrFrame frame = smoothFrame(rawFrame, previousFilteredFrame);
        previousFilteredFrame = frame;

        VrSample sample = new VrSample();
        sample.tick = sampleTick;
        sample.x = player.getX();
        sample.y = player.getY();
        sample.z = player.getZ();
        sample.yaw = player.getYaw();
        sample.frame = constrainTrackedHands(player, sample, frame);

        if (!samples.isEmpty())
        {
            VrSample previous = samples.get(samples.size() - 1);
            double dx = sample.x - previous.x;
            double dz = sample.z - previous.z;
            double distance = Math.sqrt(dx * dx + dz * dz);
            int deltaTicks = Math.max(1, sample.tick - previous.tick);
            sample.horizontalSpeed = distance / deltaTicks;
            gaitPhase += distance * 10.5D;
        }
        sample.gaitPhase = gaitPhase;

        samples.add(sample);
    }

    private static VrFrame smoothFrame(VrFrame current, VrFrame previous)
    {
        if (previous == null)
        {
            return current;
        }

        return new VrFrame(
            smooth(previous.headPosition(), current.headPosition()),
            smooth(previous.headRotation(), current.headRotation()),
            smooth(previous.leftHand(), current.leftHand()),
            smooth(previous.leftHandRotation(), current.leftHandRotation()),
            smooth(previous.rightHand(), current.rightHand()),
            smooth(previous.rightHandRotation(), current.rightHandRotation()),
            smooth(previous.leftElbow(), current.leftElbow()),
            smooth(previous.rightElbow(), current.rightElbow()),
            smooth(previous.leftFoot(), current.leftFoot()),
            smooth(previous.rightFoot(), current.rightFoot()),
            smooth(previous.leftKnee(), current.leftKnee()),
            smooth(previous.rightKnee(), current.rightKnee()),
            smooth(previous.waist(), current.waist()),
            smooth(previous.waistRotation(), current.waistRotation())
        );
    }

    private static Vec3d smooth(Vec3d previous, Vec3d current)
    {
        if (current == null) return null;
        return previous == null ? current : previous.lerp(current, POSITION_SMOOTHING);
    }

    private static Quaternionf smooth(Quaternionf previous, Quaternionf current)
    {
        if (current == null) return null;
        return previous == null
            ? new Quaternionf(current)
            : new Quaternionf(previous).slerp(current, POSITION_SMOOTHING).normalize();
    }

    /** Keep controller targets within a plausible arm reach and stop their paths at solid blocks. */
    private static VrFrame constrainTrackedHands(ClientPlayerEntity player, VrSample sample, VrFrame frame)
    {
        Vec3d left = constrainHand(player, sample, frame.leftHand(), true);
        Vec3d right = constrainHand(player, sample, frame.rightHand(), false);

        return new VrFrame(
            frame.headPosition(), frame.headRotation(),
            left, frame.leftHandRotation(), right, frame.rightHandRotation(),
            frame.leftElbow(), frame.rightElbow(), frame.leftFoot(), frame.rightFoot(),
            frame.leftKnee(), frame.rightKnee(), frame.waist(), frame.waistRotation()
        );
    }

    private static Vec3d constrainHand(ClientPlayerEntity player, VrSample sample, Vec3d hand, boolean left)
    {
        if (hand == null) return null;

        Vec3d shoulder = shoulder(sample, left, yawRotation(sample.yaw));
        Vec3d delta = hand.subtract(shoulder);
        double length = delta.length();
        if (length > MAX_ARM_REACH)
        {
            hand = shoulder.add(delta.multiply(MAX_ARM_REACH / length));
        }

        BlockHitResult hit = player.getWorld().raycast(new RaycastContext(
            shoulder,
            hand,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            player
        ));

        if (hit.getType() == HitResult.Type.BLOCK)
        {
            Vec3d ray = hand.subtract(shoulder);
            double rayLength = ray.length();
            double hitDistance = shoulder.distanceTo(hit.getPos());
            /* Ignore a start-inside-block hit; otherwise clamp before the first wall. */
            if (rayLength > 1.0E-4D && hitDistance > 0.08D)
            {
                double stopDistance = Math.max(0D, hitDistance - WALL_SKIN);
                hand = shoulder.add(ray.multiply(stopDistance / rayLength));
            }
        }

        return hand;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static String write()
    {
        final Replay target = replay;
        final List<VrSample> data = new ArrayList<>(samples);
        final Form root = target.form.get();

        if (!(root instanceof ModelForm))
        {
            throw new IllegalStateException("The selected replay no longer has a Model form");
        }

        final VrSample anchor = data.get(0);

        BaseValue.edit(target.properties, (properties) ->
        {
            /* These are real Form properties in BBS: ModelForm.pose and Form.transform. */
            KeyframeChannel transform = properties.getOrCreate(root, TrackId.property("", TRANSFORM_PROPERTY));
            KeyframeChannel pose = properties.getOrCreate(root, TrackId.property("", POSE_PROPERTY));

            if (transform == null || pose == null)
            {
                throw new IllegalStateException("BBS could not create the Transform or Pose property track");
            }

            KeyframeChannel leftArmIk = leftArmMode == CaptureMode.FK ? null : properties.getOrCreate(root, TrackId.ikTarget("", "controller_left_arm"));
            KeyframeChannel rightArmIk = rightArmMode == CaptureMode.FK ? null : properties.getOrCreate(root, TrackId.ikTarget("", "controller_right_arm"));
            KeyframeChannel leftArmPole = leftArmMode == CaptureMode.FK ? null : properties.getOrCreate(root, TrackId.poleTarget("", "controller_left_arm"));
            KeyframeChannel rightArmPole = rightArmMode == CaptureMode.FK ? null : properties.getOrCreate(root, TrackId.poleTarget("", "controller_right_arm"));

            boolean hasLeftFoot = data.stream().anyMatch(sample -> sample.frame.leftFoot() != null);
            boolean hasRightFoot = data.stream().anyMatch(sample -> sample.frame.rightFoot() != null);
            KeyframeChannel leftLegIk = leftLegMode == CaptureMode.FK || !hasLeftFoot ? null : properties.getOrCreate(root, TrackId.ikTarget("", "controller_left_leg"));
            KeyframeChannel rightLegIk = rightLegMode == CaptureMode.FK || !hasRightFoot ? null : properties.getOrCreate(root, TrackId.ikTarget("", "controller_right_leg"));
            KeyframeChannel leftLegPole = leftLegMode == CaptureMode.FK || !hasLeftFoot ? null : properties.getOrCreate(root, TrackId.poleTarget("", "controller_left_leg"));
            KeyframeChannel rightLegPole = rightLegMode == CaptureMode.FK || !hasRightFoot ? null : properties.getOrCreate(root, TrackId.poleTarget("", "controller_right_leg"));

            /* BBS target tracks use a typed keyframe factory. Only emit values we can
               represent without corrupting the track's serialized data. */
            boolean leftArmIkSupported = supportsTargetValue(leftArmIk) && supportsTargetValue(leftArmPole);
            boolean rightArmIkSupported = supportsTargetValue(rightArmIk) && supportsTargetValue(rightArmPole);
            boolean leftLegIkSupported = supportsTargetValue(leftLegIk) && supportsTargetValue(leftLegPole);
            boolean rightLegIkSupported = supportsTargetValue(rightLegIk) && supportsTargetValue(rightLegPole);
            lastLeftArmIkSupported = leftArmIkSupported;
            lastRightArmIkSupported = rightArmIkSupported;
            lastLeftLegIkSupported = leftLegIkSupported;
            lastRightLegIkSupported = rightLegIkSupported;

            for (VrSample sample : data)
            {
                float tick = sample.tick;

                Transform rootTransform = rootTransform(sample, anchor);
                Pose bodyPose = bodyPose(
                    sample,
                    ((ModelForm) root).pose.get(),
                    leftArmIkSupported,
                    rightArmIkSupported,
                    leftLegIkSupported,
                    rightLegIkSupported
                );

                transform.insert(tick, rootTransform);
                pose.insert(tick, bodyPose);

                writeArmIk(leftArmIk, leftArmPole, sample, true, leftArmIkSupported);
                writeArmIk(rightArmIk, rightArmPole, sample, false, rightArmIkSupported);
                writeLegIk(leftLegIk, leftLegPole, sample, true, leftLegIkSupported);
                writeLegIk(rightLegIk, rightLegPole, sample, false, rightLegIkSupported);
            }

            transform.simplify();
            pose.simplify();
            simplify(leftArmIk);
            simplify(rightArmIk);
            simplify(leftArmPole);
            simplify(rightArmPole);
            simplify(leftLegIk);
            simplify(rightLegIk);
            simplify(leftLegPole);
            simplify(rightLegPole);
        });

        /* Keep the replay's entity anchor fixed. All captured root motion is in Form.transform. */
        BaseValue.edit(target.keyframes, (keyframes) ->
        {
            float firstTick = data.get(0).tick;
            float lastTick = data.get(data.size() - 1).tick;
            keyframes.x.insert(firstTick, anchor.x);
            keyframes.y.insert(firstTick, anchor.y);
            keyframes.z.insert(firstTick, anchor.z);
            keyframes.yaw.insert(firstTick, 0D);
            keyframes.pitch.insert(firstTick, 0D);
            keyframes.headYaw.insert(firstTick, 0D);
            keyframes.bodyYaw.insert(firstTick, 0D);

            /* A second fixed key prevents interpolation into later, unrelated replay keys. */
            if (lastTick > firstTick)
            {
                keyframes.x.insert(lastTick, anchor.x);
                keyframes.y.insert(lastTick, anchor.y);
                keyframes.z.insert(lastTick, anchor.z);
                keyframes.yaw.insert(lastTick, 0D);
                keyframes.pitch.insert(lastTick, 0D);
                keyframes.headYaw.insert(lastTick, 0D);
                keyframes.bodyYaw.insert(lastTick, 0D);
            }
        });

        try
        {
            if (panel != null && panel.replayEditor != null)
            {
                panel.replayEditor.updateChannelsList();
            }
        }
        catch (RuntimeException ignored)
        {
            /* The editor refreshes itself when it is opened again. */
        }

        List<String> ikFallbacks = new ArrayList<>();
        if (leftArmMode != CaptureMode.FK && !lastLeftArmIkSupported) ikFallbacks.add("left arm");
        if (rightArmMode != CaptureMode.FK && !lastRightArmIkSupported) ikFallbacks.add("right arm");
        if (leftLegMode != CaptureMode.FK && !lastLeftLegIkSupported) ikFallbacks.add("left leg");
        if (rightLegMode != CaptureMode.FK && !lastRightLegIkSupported) ikFallbacks.add("right leg");

        if (ikFallbacks.isEmpty())
        {
            return "Transform + Pose written. BBS IK targets were added for enabled, supported chains.";
        }

        return "Transform + Pose written; FK fallback for " + String.join(", ", ikFallbacks)
            + " (missing FBT foot data or a compatible BBS IK target/pole track).";
    }

    /** Root movement belongs to Form.transform, not to the skeletal Pose. */
    private static Transform rootTransform(VrSample sample, VrSample anchor)
    {
        Transform transform = new Transform();
        transform.translate.set(
            (float) (sample.x - anchor.x),
            (float) (sample.y - anchor.y),
            (float) (sample.z - anchor.z)
        );
        transform.rotationMode = Transform.RotationMode.QUATERNION;
        transform.quat.set(yawRotation(sample.yaw));
        return transform;
    }

    /** Build one complete BBS Pose value. Every body-part transform is stored inside Pose. */
    private static Pose bodyPose(
        VrSample sample,
        Pose basePose,
        boolean leftArmIkSupported,
        boolean rightArmIkSupported,
        boolean leftLegIkSupported,
        boolean rightLegIkSupported
    )
    {
        Pose pose = basePose == null ? new Pose() : basePose.copy();
        VrFrame frame = sample.frame;
        Quaternionf rootRotation = yawRotation(sample.yaw);
        Quaternionf inverseRoot = new Quaternionf(rootRotation).invert();

        if (frame.headRotation() != null)
        {
            setBone(pose, "head", new Quaternionf(inverseRoot).mul(frame.headRotation()).normalize());
        }

        /* Prefer a real waist orientation when FBT supplies it; otherwise estimate a mild lean. */
        if (frame.waistRotation() != null)
        {
            setBone(pose, "body", new Quaternionf(inverseRoot).mul(frame.waistRotation()).normalize());
        }
        else if (frame.headPosition() != null)
        {
            Vector3f headOffset = new Vector3f(
                (float) (frame.headPosition().x - sample.x),
                (float) (frame.headPosition().y - sample.y),
                (float) (frame.headPosition().z - sample.z)
            ).rotate(inverseRoot);
            float leanPitch = clamp((float) (headOffset.z * -0.50D), -0.30F, 0.30F);
            float leanRoll = clamp((float) (headOffset.x * 0.50D), -0.25F, 0.25F);
            setBone(pose, "body", new Quaternionf().rotationXYZ(leanPitch, 0F, leanRoll));
        }

        writeArmPose(pose, sample, true, rootRotation, inverseRoot, leftArmIkSupported);
        writeArmPose(pose, sample, false, rootRotation, inverseRoot, rightArmIkSupported);
        writeLegPose(pose, sample, true, rootRotation, inverseRoot, leftLegIkSupported);
        writeLegPose(pose, sample, false, rootRotation, inverseRoot, rightLegIkSupported);

        return pose;
    }

    private static void writeArmPose(
        Pose pose,
        VrSample sample,
        boolean left,
        Quaternionf rootRotation,
        Quaternionf inverseRoot,
        boolean ikSupported
    )
    {
        CaptureMode mode = left ? leftArmMode : rightArmMode;
        if (mode == CaptureMode.IK && ikSupported)
        {
            return;
        }

        VrFrame frame = sample.frame;
        Vec3d hand = left ? frame.leftHand() : frame.rightHand();
        Vec3d elbow = left ? frame.leftElbow() : frame.rightElbow();
        Quaternionf handRotation = left ? frame.leftHandRotation() : frame.rightHandRotation();

        if (hand == null)
        {
            return;
        }

        Vec3d shoulder = shoulder(sample, left, rootRotation);
        if (elbow == null)
        {
            /* Quest head+hands tracking has no elbow device. Estimate a stable elbow pole
               so rigs with separate upper-arm and forearm bones still bend at the elbow. */
            elbow = estimateElbow(shoulder, hand, left, rootRotation);
        }

        setBone(pose, left ? "left_arm" : "right_arm", directionRotation(shoulder, elbow, inverseRoot));
        setBone(pose, left ? "left_forearm" : "right_forearm", directionRotation(elbow, hand, inverseRoot));

        if (handRotation != null)
        {
            setBone(pose, left ? "left_hand" : "right_hand", new Quaternionf(inverseRoot).mul(handRotation).normalize());
        }
    }

    private static void writeLegPose(
        Pose pose,
        VrSample sample,
        boolean left,
        Quaternionf rootRotation,
        Quaternionf inverseRoot,
        boolean ikSupported
    )
    {
        CaptureMode mode = left ? leftLegMode : rightLegMode;
        VrFrame frame = sample.frame;
        Vec3d foot = left ? frame.leftFoot() : frame.rightFoot();
        Vec3d knee = left ? frame.leftKnee() : frame.rightKnee();

        /* Without foot trackers, even IK mode falls back to procedural FK gait. */
        boolean hasTrackedFoot = foot != null;
        boolean writeFk = mode != CaptureMode.IK || !ikSupported || !hasTrackedFoot;
        if (!writeFk)
        {
            return;
        }

        if (foot != null && knee != null)
        {
            Vec3d hip = new Vec3d(sample.x + (left ? 0.12D : -0.12D), sample.y + 0.88D, sample.z);
            setBone(pose, left ? "left_leg" : "right_leg", directionRotation(hip, knee, inverseRoot));
            setBone(pose, left ? "left_shin" : "right_shin", directionRotation(knee, foot, inverseRoot));
        }
        else if (foot != null)
        {
            Vec3d hip = new Vec3d(sample.x + (left ? 0.12D : -0.12D), sample.y + 0.88D, sample.z);
            setBone(pose, left ? "left_leg" : "right_leg", directionRotation(hip, foot, inverseRoot));
        }
        else
        {
            double amplitude = clamp((float) (sample.horizontalSpeed * 8.0D), 0F, 0.42F);
            float sign = left ? 1F : -1F;
            float angle = (float) (Math.sin(sample.gaitPhase + (left ? 0D : Math.PI)) * amplitude) * sign;
            setBone(pose, left ? "left_leg" : "right_leg", new Quaternionf().rotationX(angle));
        }
    }

    private static void writeArmIk(KeyframeChannel target, KeyframeChannel pole, VrSample sample, boolean left, boolean ikSupported)
    {
        CaptureMode mode = left ? leftArmMode : rightArmMode;
        if (mode == CaptureMode.FK || !ikSupported)
        {
            return;
        }

        Vec3d hand = left ? sample.frame.leftHand() : sample.frame.rightHand();
        if (hand == null || target == null)
        {
            return;
        }

        Vec3d shoulder = shoulder(sample, left, yawRotation(sample.yaw));
        Vec3d elbow = left ? sample.frame.leftElbow() : sample.frame.rightElbow();
        if (elbow == null)
        {
            elbow = estimateElbow(shoulder, hand, left, yawRotation(sample.yaw));
        }

        insertTargetValue(target, (float) sample.tick, hand);
        if (pole != null)
        {
            insertTargetValue(pole, (float) sample.tick, elbow);
        }
    }

    private static void writeLegIk(KeyframeChannel target, KeyframeChannel pole, VrSample sample, boolean left, boolean ikSupported)
    {
        CaptureMode mode = left ? leftLegMode : rightLegMode;
        if (mode == CaptureMode.FK || !ikSupported)
        {
            return;
        }

        Vec3d foot = left ? sample.frame.leftFoot() : sample.frame.rightFoot();
        if (foot == null || target == null)
        {
            return;
        }

        Vec3d knee = left ? sample.frame.leftKnee() : sample.frame.rightKnee();
        if (knee == null)
        {
            Vec3d hip = new Vec3d(sample.x + (left ? 0.12D : -0.12D), sample.y + 0.88D, sample.z);
            knee = estimateElbow(hip, foot, left, yawRotation(sample.yaw));
        }

        insertTargetValue(target, (float) sample.tick, foot);
        if (pole != null)
        {
            insertTargetValue(pole, (float) sample.tick, knee);
        }
    }

    /**
     * ModelForm stores live IK and pole-target overrides as Vector3f values. Only write a
     * target key when the actual BBS channel factory advertises that same value type. This
     * prevents a bad generic cast from corrupting an IK track on a different BBS build.
     */
    private static boolean supportsTargetValue(KeyframeChannel channel)
    {
        if (channel == null || channel.getFactory() == null)
        {
            return false;
        }

        return channel.getFactory().getClass().getSimpleName().contains("Vector3f");
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void insertTargetValue(KeyframeChannel channel, float tick, Vec3d position)
    {
        if (channel != null && supportsTargetValue(channel))
        {
            channel.insert(tick, vector(position));
        }
    }

    private static Vec3d shoulder(VrSample sample, boolean left, Quaternionf rootRotation)
    {
        float side = left ? -1F : 1F;
        Vector3f offset = new Vector3f(-side * (float) SHOULDER_OFFSET, (float) SHOULDER_HEIGHT, 0F)
            .rotate(rootRotation);
        return new Vec3d(sample.x + offset.x, sample.y + offset.y, sample.z + offset.z);
    }

    /** A stable elbow/knee pole estimate when Vivecraft does not have a joint tracker for it. */
    private static Vec3d estimateElbow(Vec3d start, Vec3d end, boolean left, Quaternionf rootRotation)
    {
        Vector3f direction = new Vector3f(
            (float) (end.x - start.x),
            (float) (end.y - start.y),
            (float) (end.z - start.z)
        );
        float length = direction.length();
        if (length < 1.0E-4F)
        {
            return start.lerp(end, 0.5D);
        }
        direction.div(length);

        float side = left ? 1F : -1F;
        Vector3f bend = new Vector3f(side * 0.8F, 0F, -0.6F).rotate(rootRotation);
        bend.fma(-bend.dot(direction), direction).normalize();
        if (bend.lengthSquared() < 1.0E-4F)
        {
            bend.set(0F, 0F, -1F).rotate(rootRotation);
        }

        Vector3f middle = new Vector3f(
            (float) ((start.x + end.x) * 0.5D),
            (float) ((start.y + end.y) * 0.5D),
            (float) ((start.z + end.z) * 0.5D)
        );
        middle.fma((float) ARM_BEND_DISTANCE, bend);
        return new Vec3d(middle.x, middle.y, middle.z);
    }

    /** Rotates a model bone's local rest direction (-Y) toward a world-space segment. */
    private static Quaternionf directionRotation(Vec3d start, Vec3d end, Quaternionf inverseRoot)
    {
        Vector3f direction = new Vector3f(
            (float) (end.x - start.x),
            (float) (end.y - start.y),
            (float) (end.z - start.z)
        );
        if (direction.lengthSquared() < 1.0E-8F)
        {
            return new Quaternionf();
        }
        direction.rotate(inverseRoot).normalize();
        return new Quaternionf().rotationTo(new Vector3f(0F, -1F, 0F), direction);
    }

    private static void setBone(Pose pose, String name, Quaternionf rotation)
    {
        PoseTransform transform = pose.getOrCreate(name);
        transform.rotationMode = Transform.RotationMode.QUATERNION;
        transform.quat.set(rotation).normalize();
    }

    private static Quaternionf yawRotation(float yawDegrees)
    {
        /* Minecraft yaw 0 faces +Z; JOML's positive Y rotation turns +Z toward +X. */
        return new Quaternionf().rotationY((float) Math.toRadians(-yawDegrees));
    }

    private static Vector3f vector(Vec3d position)
    {
        return new Vector3f((float) position.x, (float) position.y, (float) position.z);
    }

    private static float clamp(float value, float min, float max)
    {
        return Math.max(min, Math.min(max, value));
    }

    private static void simplify(KeyframeChannel channel)
    {
        if (channel != null)
        {
            channel.simplify();
        }
    }

    private static void say(String message)
    {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && client.inGameHud != null)
        {
            client.inGameHud.setOverlayMessage(Text.literal(message), false);
        }
    }
}
