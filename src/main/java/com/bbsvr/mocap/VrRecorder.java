package com.bbsvr.mocap;

import mchorse.bbs_mod.film.replays.Replay;
import mchorse.bbs_mod.film.replays.tracks.TrackId;
import mchorse.bbs_mod.forms.forms.Form;
import mchorse.bbs_mod.forms.forms.ModelForm;
import mchorse.bbs_mod.settings.values.base.BaseValue;
import mchorse.bbs_mod.ui.film.UIFilmPanel;
import mchorse.bbs_mod.utils.keyframes.KeyframeChannel;
import mchorse.bbs_mod.utils.pose.Pose;
import mchorse.bbs_mod.utils.pose.PoseTransform;
import mchorse.bbs_mod.utils.pose.Transform;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Two intentionally different VR animation profiles for BBS FS 2.7.
 *
 * BLOCKY: single-piece cube limbs, independent part transforms, no elbow/shin deformation.
 * ARTICULATED: shoulder/elbow/wrist and hip/knee/ankle FK, plus BBS IK target/pole tracks.
 * FK is always written as a safety fallback; a target-track type alone never disables a limb.
 */
public final class VrRecorder
{
    public enum Style
    {
        BLOCKY,
        ARTICULATED;

        public Style next()
        {
            return this == BLOCKY ? ARTICULATED : BLOCKY;
        }
    }

    private static final String POSE_PROPERTY = "pose";
    private static final String TRANSFORM_PROPERTY = "transform";

    private static final long MIN_SAMPLE_INTERVAL_NS = 11_111_111L; // cap at 90 Hz
    private static final double TIMELINE_TICKS_PER_SECOND = 20D;
    private static final double MAX_BODY_TURN_DEGREES_PER_SECOND = 300D;
    private static final double HEAD_SMOOTHING_SECONDS = 0.16D;

    private static final double SHOULDER_HEIGHT = 1.37D;
    private static final double SHOULDER_OFFSET = 0.29D;
    private static final double HIP_HEIGHT = 0.88D;
    private static final double MAX_ARM_REACH = 0.82D;
    private static final double WALL_SKIN = 0.035D;
    private static final float POSITION_SMOOTHING = 0.58F;
    private static final double ARM_BEND_DISTANCE = 0.30D;

    private static Style style = Style.BLOCKY;

    private static Replay replay;
    private static UIFilmPanel panel;
    private static int startTick;
    private static boolean recording;
    private static long startNanos;
    private static long lastSampleNanos;
    private static double lastHeadYaw = Double.NaN;
    private static double bodyYaw = Double.NaN;
    private static double gaitPhase;
    private static VrFrame previousFilteredFrame;
    private static final List<VrSample> samples = new ArrayList<>();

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

    public static void setStyle(Style requested)
    {
        if (recording)
        {
            say("VR mocap: stop recording before changing the rig profile.");
            return;
        }
        style = requested == null ? Style.BLOCKY : requested;
        say("VR capture profile set to " + styleName() + ". Select the matching BBS rig before recording.");
    }

    public static void cycleStyle()
    {
        setStyle(style.next());
    }

    private static String styleName()
    {
        return style == Style.BLOCKY ? "BLOCKY / MOJANG-CUBE" : "ARTICULATED / IK + FK";
    }

    public static void arm(UIFilmPanel filmPanel, Replay target)
    {
        if (recording)
        {
            say("VR mocap: stop the current recording before arming another replay.");
            return;
        }

        if (target == null || !(target.form.get() instanceof ModelForm))
        {
            say("VR mocap: select a replay that uses a BBS Model form first.");
            return;
        }

        panel = filmPanel;
        replay = target;
        startTick = filmPanel.getCursor();
        say("VR mocap armed at tick " + startTick + " | style: " + styleName() + " | enter VR and press F8.");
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

    private static void start()
    {
        if (replay == null)
        {
            say("VR mocap: nothing armed. Select a Model replay and press Arm VR motion capture.");
            return;
        }

        if (VrPoseSource.readRenderPose() == null)
        {
            say("VR mocap: Vivecraft VR pose is unavailable. Enter VR and try again.");
            return;
        }

        samples.clear();
        previousFilteredFrame = null;
        lastHeadYaw = Double.NaN;
        bodyYaw = Double.NaN;
        gaitPhase = 0D;
        startNanos = System.nanoTime();
        lastSampleNanos = 0L;
        recording = true;
        say("VR mocap RECORDING | " + styleName() + " | render-rate capture (max 90 Hz)");
    }

    private static void stop()
    {
        recording = false;
        if (samples.isEmpty())
        {
            say("VR mocap: no valid VR frames were captured.");
            return;
        }

        try
        {
            String result = write();
            say("VR mocap stopped: " + samples.size() + " samples | " + result);
        }
        catch (RuntimeException exception)
        {
            say("VR mocap write failed: " + exception.getClass().getSimpleName() + " — see latest.log.");
            exception.printStackTrace();
        }
        finally
        {
            samples.clear();
            previousFilteredFrame = null;
            replay = null;
            panel = null;
        }
    }

    /** Called once for each world render, so moving parts are not limited to 20 TPS. */
    public static void captureFrame(MinecraftClient client)
    {
        if (!recording || client == null || client.player == null || client.world == null)
        {
            return;
        }

        long now = System.nanoTime();
        if (lastSampleNanos != 0L && now - lastSampleNanos < MIN_SAMPLE_INTERVAL_NS)
        {
            return;
        }

        VrFrame raw = VrPoseSource.readRenderPose();
        if (raw == null || raw.headPosition() == null)
        {
            return;
        }

        long previousSampleNanos = lastSampleNanos;
        lastSampleNanos = now;
        double seconds = (now - startNanos) / 1_000_000_000D;
        float timelineTick = (float) (startTick + seconds * TIMELINE_TICKS_PER_SECOND);

        VrFrame frame = smoothFrame(raw, previousFilteredFrame);
        previousFilteredFrame = frame;

        ClientPlayerEntity player = client.player;
        Vec3d playerPos = player.getLerpedPos(client.getTickDelta());

        VrSample sample = new VrSample();
        sample.tick = timelineTick;
        sample.x = playerPos.x;
        sample.y = playerPos.y;
        sample.z = playerPos.z;
        sample.headYaw = unwrap(lastHeadYaw, frame.headYaw());
        lastHeadYaw = sample.headYaw;

        /*
         * Prefer a real waist tracker when Vivecraft supplies one. Otherwise use the
         * Minecraft player heading, not raw HMD yaw: turning the head alone must not
         * spin the entire character. Vivecraft yaw has already been converted to degrees.
         */
        double desiredBodyYaw = Double.isFinite(frame.waistYaw()) ? frame.waistYaw() : player.getYaw();
        if (!Double.isFinite(bodyYaw))
        {
            bodyYaw = desiredBodyYaw;
        }
        else
        {
            double dt = Math.max(0.001D, (now - previousSampleNanos) / 1_000_000_000D);
            double difference = wrapDegrees(desiredBodyYaw - bodyYaw);
            double alpha = 1D - Math.exp(-dt / HEAD_SMOOTHING_SECONDS);
            double change = difference * alpha;
            double maxChange = MAX_BODY_TURN_DEGREES_PER_SECOND * dt;
            bodyYaw += clamp(change, -maxChange, maxChange);
        }
        sample.bodyYaw = bodyYaw;
        sample.frame = constrainTrackedHands(player, sample, frame);
        sample.headHeight = frame.headPosition().y - sample.y;
        sample.seated = frame.seated();

        if (!samples.isEmpty())
        {
            VrSample previous = samples.get(samples.size() - 1);
            double dx = sample.x - previous.x;
            double dz = sample.z - previous.z;
            double distance = Math.sqrt(dx * dx + dz * dz);
            double deltaTicks = Math.max(0.001D, sample.tick - previous.tick);
            sample.horizontalSpeed = distance / deltaTicks;
            gaitPhase += distance * 8.5D;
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
            current.headYaw(), current.headPitch(),
            smooth(previous.headRotation(), current.headRotation()),
            smooth(previous.leftHand(), current.leftHand()),
            smooth(previous.leftHandRotation(), current.leftHandRotation()),
            smooth(previous.rightHand(), current.rightHand()),
            smooth(previous.rightHandRotation(), current.rightHandRotation()),
            smooth(previous.leftElbow(), current.leftElbow()),
            smooth(previous.rightElbow(), current.rightElbow()),
            smooth(previous.leftFoot(), current.leftFoot()),
            smooth(previous.rightFoot(), current.rightFoot()),
            smooth(previous.leftFootRotation(), current.leftFootRotation()),
            smooth(previous.rightFootRotation(), current.rightFootRotation()),
            smooth(previous.leftKnee(), current.leftKnee()),
            smooth(previous.rightKnee(), current.rightKnee()),
            smooth(previous.waist(), current.waist()),
            smooth(previous.waistRotation(), current.waistRotation()),
            current.waistYaw(), current.seated()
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
        if (previous == null) return new Quaternionf(current);
        Quaternionf result = new Quaternionf(previous);
        if (result.dot(current) < 0F)
        {
            Quaternionf aligned = new Quaternionf(-current.x, -current.y, -current.z, -current.w);
            return result.slerp(aligned, POSITION_SMOOTHING).normalize();
        }
        return result.slerp(current, POSITION_SMOOTHING).normalize();
    }

    private static VrFrame constrainTrackedHands(ClientPlayerEntity player, VrSample sample, VrFrame frame)
    {
        Vec3d left = constrainHand(player, sample, frame.leftHand(), true);
        Vec3d right = constrainHand(player, sample, frame.rightHand(), false);
        return new VrFrame(
            frame.headPosition(), frame.headYaw(), frame.headPitch(), frame.headRotation(),
            left, frame.leftHandRotation(), right, frame.rightHandRotation(),
            frame.leftElbow(), frame.rightElbow(), frame.leftFoot(), frame.rightFoot(),
            frame.leftFootRotation(), frame.rightFootRotation(),
            frame.leftKnee(), frame.rightKnee(), frame.waist(), frame.waistRotation(), frame.waistYaw(), frame.seated()
        );
    }

    private static Vec3d constrainHand(ClientPlayerEntity player, VrSample sample, Vec3d hand, boolean left)
    {
        if (hand == null) return null;
        Vec3d shoulder = shoulder(sample, left, yawRotation(sample.bodyYaw));
        Vec3d delta = hand.subtract(shoulder);
        double length = delta.length();
        if (length > MAX_ARM_REACH)
        {
            hand = shoulder.add(delta.multiply(MAX_ARM_REACH / length));
        }

        BlockHitResult hit = player.getWorld().raycast(new RaycastContext(
            shoulder, hand, RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE, player
        ));
        if (hit.getType() == HitResult.Type.BLOCK)
        {
            Vec3d ray = hand.subtract(shoulder);
            double rayLength = ray.length();
            double hitDistance = shoulder.distanceTo(hit.getPos());
            if (rayLength > 1.0E-4D && hitDistance > 0.08D)
            {
                hand = shoulder.add(ray.multiply(Math.max(0D, hitDistance - WALL_SKIN) / rayLength));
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
        if (!(root instanceof ModelForm modelForm))
        {
            throw new IllegalStateException("The selected replay no longer has a BBS Model form");
        }

        final VrSample anchor = data.get(0);
        /* Keep a real standing reference even when the take begins already crouched. */
        final double standingHeadHeight = Math.max(1.62D,
            data.stream().mapToDouble(s -> s.headHeight).max().orElse(1.62D));
        /* Store the initial headset offset in the initial character-root frame, not world axes. */
        final Vec3d anchorHeadWorldOffset = data.get(0).frame.headPosition()
            .subtract(new Vec3d(anchor.x, anchor.y, anchor.z));
        Vector3f anchorHeadLocalVector = new Vector3f((float) anchorHeadWorldOffset.x,
            (float) anchorHeadWorldOffset.y, (float) anchorHeadWorldOffset.z)
            .rotate(new Quaternionf(yawRotation((float) anchor.bodyYaw)).invert());
        final Vec3d anchorHeadLocal = new Vec3d(anchorHeadLocalVector.x, anchorHeadLocalVector.y,
            anchorHeadLocalVector.z);

        BaseValue.edit(target.properties, (properties) ->
        {
            KeyframeChannel transform = properties.getOrCreate(root, TrackId.property("", TRANSFORM_PROPERTY));
            KeyframeChannel pose = properties.getOrCreate(root, TrackId.property("", POSE_PROPERTY));
            if (transform == null || pose == null)
            {
                throw new IllegalStateException("BBS could not create the Transform or Pose property tracks");
            }

            KeyframeChannel leftArmIk = style == Style.ARTICULATED
                ? properties.getOrCreate(root, TrackId.ikTarget("", "controller_left_arm")) : null;
            KeyframeChannel rightArmIk = style == Style.ARTICULATED
                ? properties.getOrCreate(root, TrackId.ikTarget("", "controller_right_arm")) : null;
            KeyframeChannel leftArmPole = style == Style.ARTICULATED
                ? properties.getOrCreate(root, TrackId.poleTarget("", "controller_left_arm")) : null;
            KeyframeChannel rightArmPole = style == Style.ARTICULATED
                ? properties.getOrCreate(root, TrackId.poleTarget("", "controller_right_arm")) : null;
            KeyframeChannel leftLegIk = style == Style.ARTICULATED
                ? properties.getOrCreate(root, TrackId.ikTarget("", "controller_left_leg")) : null;
            KeyframeChannel rightLegIk = style == Style.ARTICULATED
                ? properties.getOrCreate(root, TrackId.ikTarget("", "controller_right_leg")) : null;
            KeyframeChannel leftLegPole = style == Style.ARTICULATED
                ? properties.getOrCreate(root, TrackId.poleTarget("", "controller_left_leg")) : null;
            KeyframeChannel rightLegPole = style == Style.ARTICULATED
                ? properties.getOrCreate(root, TrackId.poleTarget("", "controller_right_leg")) : null;

            boolean leftArmIK = supportsTargetValue(leftArmIk) && supportsTargetValue(leftArmPole);
            boolean rightArmIK = supportsTargetValue(rightArmIk) && supportsTargetValue(rightArmPole);
            boolean leftLegIK = supportsTargetValue(leftLegIk) && supportsTargetValue(leftLegPole);
            boolean rightLegIK = supportsTargetValue(rightLegIk) && supportsTargetValue(rightLegPole);

            Quaternionf previousRootRotation = null;
            Pose previousPose = null;
            Pose basePose = modelForm.pose.get();

            for (VrSample sample : data)
            {
                Transform rootTransform = rootTransform(sample, anchor);
                if (previousRootRotation != null && rootTransform.quat.dot(previousRootRotation) < 0F)
                {
                    rootTransform.quat.set(-rootTransform.quat.x, -rootTransform.quat.y,
                        -rootTransform.quat.z, -rootTransform.quat.w);
                }
                previousRootRotation = new Quaternionf(rootTransform.quat);

                double crouch = clamp((standingHeadHeight - sample.headHeight - 0.16D) / 0.56D, 0D, 1D);
                if (sample.seated) crouch = Math.max(crouch, 0.85D);
                sample.crouch = crouch;

                Pose bodyPose = basePose == null ? new Pose() : basePose.copy();
                if (style == Style.BLOCKY)
                {
                    buildBlockyPose(bodyPose, sample, anchorHeadLocal, crouch);
                }
                else
                {
                    buildArticulatedPose(bodyPose, sample, crouch);
                }
                alignPoseQuaternionSigns(bodyPose, previousPose);
                previousPose = bodyPose.copy();

                transform.insert(sample.tick, rootTransform);
                pose.insert(sample.tick, bodyPose);

                if (style == Style.ARTICULATED)
                {
                    writeIkTarget(leftArmIk, leftArmPole, sample, true, true, leftArmIK);
                    writeIkTarget(rightArmIk, rightArmPole, sample, false, true, rightArmIK);
                    writeIkTarget(leftLegIk, leftLegPole, sample, true, false, leftLegIK);
                    writeIkTarget(rightLegIk, rightLegPole, sample, false, false, rightLegIK);
                }
            }

            transform.simplify();
            pose.simplify();
            simplify(leftArmIk); simplify(rightArmIk); simplify(leftArmPole); simplify(rightArmPole);
            simplify(leftLegIk); simplify(rightLegIk); simplify(leftLegPole); simplify(rightLegPole);
        });

        /* Replay entity movement stays at the first captured anchor; all root travel is Form.transform. */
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
            if (panel != null && panel.replayEditor != null) panel.replayEditor.updateChannelsList();
        }
        catch (RuntimeException ignored)
        {
            /* The editor refreshes its channel list when reopened. */
        }

        if (style == Style.BLOCKY)
        {
            return "Blocky cube rig: 6 rigid body parts in Pose; root travel/heading in Transform.";
        }

        int writableTargets = 0;
        if (leftArmIK) writableTargets += 2;
        if (rightArmIK) writableTargets += 2;
        if (leftLegIK) writableTargets += 2;
        if (rightLegIK) writableTargets += 2;
        if (writableTargets == 0)
        {
            return "Articulated FK pose written; no writable BBS IK target/pole channels. Check this BBS build and rig controller names. FK keys remain as fallback.";
        }
        return "Articulated FK pose + " + writableTargets
            + " BBS IK/pole channels written. This confirms track channels, not a matching solver chain; FK keys remain as fallback.";
    }

    private static Transform rootTransform(VrSample sample, VrSample anchor)
    {
        Transform transform = new Transform();
        transform.translate.set((float) (sample.x - anchor.x),
            (float) (sample.y - anchor.y), (float) (sample.z - anchor.z));
        transform.rotationMode = Transform.RotationMode.QUATERNION;
        transform.quat.set(yawRotation((float) sample.bodyYaw));
        return transform;
    }

    private static void buildBlockyPose(Pose pose, VrSample sample, Vec3d anchorHeadLocal, double crouch)
    {
        VrFrame frame = sample.frame;
        Quaternionf rootRotation = yawRotation((float) sample.bodyYaw);
        Quaternionf inverseRoot = new Quaternionf(rootRotation).invert();

        Quaternionf bodyRotation = torsoRotation(sample, inverseRoot, crouch, true);
        setBone(pose, "body", bodyRotation);
        PoseTransform body = pose.getOrCreate("body");
        body.translate.set(0F, (float) (-2.2D * crouch - (sample.seated ? 3.5D : 0D)),
            (float) (sample.seated ? -0.8D : 0D));

        Quaternionf headWorld = frame.headRotation() == null
            ? new Quaternionf() : new Quaternionf(inverseRoot).mul(frame.headRotation()).normalize();
        setBone(pose, "head", relativeRotation(bodyRotation, headWorld));
        PoseTransform head = pose.getOrCreate("head");
        Vec3d currentHeadRelative = frame.headPosition().subtract(new Vec3d(sample.x, sample.y, sample.z));
        Vector3f currentHeadLocal = new Vector3f((float) currentHeadRelative.x,
            (float) currentHeadRelative.y, (float) currentHeadRelative.z).rotate(inverseRoot);
        Vector3f headDelta = currentHeadLocal.sub((float) anchorHeadLocal.x,
            (float) anchorHeadLocal.y, (float) anchorHeadLocal.z)
            .rotate(new Quaternionf(bodyRotation).invert());
        limitVector(headDelta, 0.22F);
        head.translate.set(headDelta.x * 16F, headDelta.y * 16F, headDelta.z * 16F);

        writeBlockyArm(pose, sample, true, rootRotation, inverseRoot, bodyRotation);
        writeBlockyArm(pose, sample, false, rootRotation, inverseRoot, bodyRotation);
        writeBlockyLeg(pose, sample, true, rootRotation, inverseRoot, bodyRotation, crouch);
        writeBlockyLeg(pose, sample, false, rootRotation, inverseRoot, bodyRotation, crouch);
    }

    private static void writeBlockyArm(Pose pose, VrSample sample, boolean left,
                                       Quaternionf rootRotation, Quaternionf inverseRoot,
                                       Quaternionf bodyRotation)
    {
        Vec3d hand = left ? sample.frame.leftHand() : sample.frame.rightHand();
        if (hand == null) return;
        Vec3d shoulder = shoulder(sample, left, rootRotation);
        String bone = left ? "left_arm" : "right_arm";
        Quaternionf armWorld = directionRotation(shoulder, hand, inverseRoot);
        setBone(pose, bone, relativeRotation(bodyRotation, armWorld));
        PoseTransform part = pose.getOrCreate(bone);
        float side = left ? -1F : 1F;
        /* Small pivot offset creates the characteristic separated-cube shoulder silhouette. */
        part.translate.set(side * 1.35F, 0F, 0.30F);
    }

    private static void writeBlockyLeg(Pose pose, VrSample sample, boolean left,
                                       Quaternionf rootRotation, Quaternionf inverseRoot,
                                       Quaternionf bodyRotation, double crouch)
    {
        Vec3d foot = left ? sample.frame.leftFoot() : sample.frame.rightFoot();
        if (foot == null)
        {
            foot = estimatedFoot(sample, left, crouch, true);
        }
        Vec3d hip = hip(sample, left, crouch, sample.seated, true);
        if (!sample.seated) foot = groundClamp(sample, foot);
        String bone = left ? "left_leg" : "right_leg";
        Quaternionf legWorld = directionRotation(hip, foot, inverseRoot);
        setBone(pose, bone, relativeRotation(bodyRotation, legWorld));
        PoseTransform part = pose.getOrCreate(bone);
        part.translate.set(left ? -0.45F : 0.45F, (float) (-0.25D * crouch), 0F);
    }

    private static void buildArticulatedPose(Pose pose, VrSample sample, double crouch)
    {
        VrFrame frame = sample.frame;
        Quaternionf rootRotation = yawRotation((float) sample.bodyYaw);
        Quaternionf inverseRoot = new Quaternionf(rootRotation).invert();

        Quaternionf bodyRotation = torsoRotation(sample, inverseRoot, crouch, false);
        setBone(pose, "body", bodyRotation);
        PoseTransform torso = pose.getOrCreate("body");
        torso.translate.set(0F, (float) (-1.6D * crouch - (sample.seated ? 2.8D : 0D)),
            (float) (sample.seated ? -0.6D : 0D));

        if (frame.headRotation() != null)
        {
            Quaternionf headWorld = new Quaternionf(inverseRoot).mul(frame.headRotation()).normalize();
            setBone(pose, "head", relativeRotation(bodyRotation, headWorld));
        }

        writeArticulatedArm(pose, sample, true, rootRotation, inverseRoot, bodyRotation);
        writeArticulatedArm(pose, sample, false, rootRotation, inverseRoot, bodyRotation);
        writeArticulatedLeg(pose, sample, true, inverseRoot, bodyRotation, crouch);
        writeArticulatedLeg(pose, sample, false, inverseRoot, bodyRotation, crouch);
    }

    private static void writeArticulatedArm(Pose pose, VrSample sample, boolean left,
                                             Quaternionf rootRotation, Quaternionf inverseRoot,
                                             Quaternionf bodyRotation)
    {
        Vec3d hand = left ? sample.frame.leftHand() : sample.frame.rightHand();
        if (hand == null) return;
        Vec3d shoulder = shoulder(sample, left, rootRotation);
        Vec3d elbow = left ? sample.frame.leftElbow() : sample.frame.rightElbow();
        if (elbow == null) elbow = estimateJoint(shoulder, hand, left, rootRotation, ARM_BEND_DISTANCE);

        Quaternionf upperWorld = directionRotation(shoulder, elbow, inverseRoot);
        Quaternionf lowerWorld = directionRotation(elbow, hand, inverseRoot);
        setBone(pose, left ? "left_arm" : "right_arm", relativeRotation(bodyRotation, upperWorld));
        setBone(pose, left ? "left_forearm" : "right_forearm", relativeRotation(upperWorld, lowerWorld));

        Quaternionf handRotation = left ? sample.frame.leftHandRotation() : sample.frame.rightHandRotation();
        if (handRotation != null)
        {
            Quaternionf handWorld = new Quaternionf(inverseRoot).mul(handRotation).normalize();
            setBone(pose, left ? "left_hand" : "right_hand", relativeRotation(lowerWorld, handWorld));
        }
    }

    private static void writeArticulatedLeg(Pose pose, VrSample sample, boolean left,
                                             Quaternionf inverseRoot, Quaternionf bodyRotation,
                                             double crouch)
    {
        Vec3d hip = hip(sample, left, crouch, sample.seated, false);
        Vec3d foot = left ? sample.frame.leftFoot() : sample.frame.rightFoot();
        Vec3d knee = left ? sample.frame.leftKnee() : sample.frame.rightKnee();

        if (foot == null) foot = estimatedFoot(sample, left, crouch, false);
        if (!sample.seated) foot = groundClamp(sample, foot);
        if (knee == null) knee = estimateKnee(hip, foot, left, sample.bodyYaw, crouch, sample.seated);

        Quaternionf thighWorld = directionRotation(hip, knee, inverseRoot);
        Quaternionf shinWorld = directionRotation(knee, foot, inverseRoot);
        setBone(pose, left ? "left_leg" : "right_leg", relativeRotation(bodyRotation, thighWorld));
        setBone(pose, left ? "left_shin" : "right_shin", relativeRotation(thighWorld, shinWorld));

        Quaternionf footRotation = left ? sample.frame.leftFootRotation() : sample.frame.rightFootRotation();
        if (footRotation != null)
        {
            Quaternionf footWorld = new Quaternionf(inverseRoot).mul(footRotation).normalize();
            setBone(pose, left ? "left_foot" : "right_foot", relativeRotation(shinWorld, footWorld));
        }
    }

    private static Quaternionf torsoRotation(VrSample sample, Quaternionf inverseRoot, double crouch, boolean blocky)
    {
        if (sample.frame.waistRotation() != null)
        {
            return new Quaternionf(inverseRoot).mul(sample.frame.waistRotation()).normalize();
        }

        Vec3d head = sample.frame.headPosition();
        if (head == null) return new Quaternionf();
        Vec3d root = new Vec3d(sample.x, sample.y, sample.z);
        Vector3f offset = new Vector3f((float) (head.x - root.x), (float) (head.y - root.y),
            (float) (head.z - root.z)).rotate(inverseRoot);
        float pitch = clamp((float) (-offset.z * (blocky ? 0.13D : 0.20D) + crouch * (blocky ? 0.08D : 0.15D)), -0.32F, 0.34F);
        float roll = clamp((float) (offset.x * 0.10D), -0.18F, 0.18F);
        if (sample.seated) pitch -= blocky ? 0.10F : 0.07F;
        return new Quaternionf().rotationXYZ(pitch, 0F, roll);
    }

    private static Vec3d shoulder(VrSample sample, boolean left, Quaternionf rootRotation)
    {
        float side = left ? -1F : 1F;
        double shoulderHeight = sample.headHeight > 0.35D
            ? clamp(sample.headHeight - 0.27D, 0.58D, SHOULDER_HEIGHT)
            : SHOULDER_HEIGHT;
        Vector3f offset = new Vector3f(side * (float) SHOULDER_OFFSET, (float) shoulderHeight, 0F)
            .rotate(rootRotation);
        return new Vec3d(sample.x + offset.x, sample.y + offset.y, sample.z + offset.z);
    }

    private static Vec3d hip(VrSample sample, boolean left, double crouch, boolean seated, boolean blocky)
    {
        float side = left ? -1F : 1F;
        float localY = (float) (HIP_HEIGHT - crouch * (blocky ? 0.08D : 0.16D) - (seated ? 0.20D : 0D));
        Vector3f offset = new Vector3f(side * 0.12F, 0F, 0F).rotate(yawRotation((float) sample.bodyYaw));
        Vec3d center = sample.frame.waist() == null
            ? new Vec3d(sample.x, sample.y + localY, sample.z)
            : sample.frame.waist();
        return new Vec3d(center.x + offset.x, center.y + (sample.frame.waist() == null ? 0D : localY - HIP_HEIGHT), center.z + offset.z);
    }

    private static Vec3d estimatedFoot(VrSample sample, boolean left, double crouch, boolean blocky)
    {
        double phase = sample.gaitPhase + (left ? 0D : Math.PI);
        double stride = clamp(sample.horizontalSpeed * (blocky ? 0.72D : 0.92D), 0D, blocky ? 0.20D : 0.24D);
        double forward;
        double lift;
        if (sample.seated)
        {
            forward = blocky ? 0.48D : 0.66D;
            lift = 0D;
        }
        else
        {
            forward = crouch * (blocky ? 0.18D : 0.23D) + Math.sin(phase) * stride;
            lift = Math.max(0D, Math.sin(phase)) * stride * (blocky ? 0.34D : 0.48D);
        }

        float side = left ? -1F : 1F;
        double footHeight = sample.seated ? (blocky ? 0.45D : 0.50D) : 0.07D + lift;
        Vector3f offset = new Vector3f(side * 0.13F, (float) footHeight, (float) forward)
            .rotate(yawRotation((float) sample.bodyYaw));
        return new Vec3d(sample.x + offset.x, sample.y + offset.y, sample.z + offset.z);
    }

    private static Vec3d groundClamp(VrSample sample, Vec3d foot)
    {
        ClientPlayerEntity player = MinecraftClient.getInstance().player;
        if (player == null) return foot;
        Vec3d from = new Vec3d(foot.x, foot.y + 0.45D, foot.z);
        Vec3d to = new Vec3d(foot.x, foot.y - 0.65D, foot.z);
        BlockHitResult hit = player.getWorld().raycast(new RaycastContext(
            from, to, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, player
        ));
        if (hit.getType() == HitResult.Type.BLOCK)
        {
            return new Vec3d(foot.x, hit.getPos().y + 0.055D, foot.z);
        }
        return new Vec3d(foot.x, Math.max(sample.y + 0.055D, foot.y), foot.z);
    }

    private static Vec3d estimateJoint(Vec3d start, Vec3d end, boolean left,
                                       Quaternionf rootRotation, double bendDistance)
    {
        Vector3f direction = new Vector3f((float) (end.x - start.x), (float) (end.y - start.y),
            (float) (end.z - start.z));
        float length = direction.length();
        if (length < 1.0E-4F) return start.lerp(end, 0.5D);
        direction.div(length);
        float side = left ? 1F : -1F;
        Vector3f bend = new Vector3f(side * 0.8F, 0F, -0.6F).rotate(rootRotation);
        bend.fma(-bend.dot(direction), direction);
        if (bend.lengthSquared() < 1.0E-4F) bend.set(0F, 0F, -1F).rotate(rootRotation);
        bend.normalize();
        Vector3f middle = new Vector3f((float) ((start.x + end.x) * 0.5D),
            (float) ((start.y + end.y) * 0.5D), (float) ((start.z + end.z) * 0.5D));
        middle.fma((float) bendDistance, bend);
        return new Vec3d(middle.x, middle.y, middle.z);
    }

    private static Vec3d estimateKnee(Vec3d hip, Vec3d foot, boolean left, double bodyYaw,
                                      double crouch, boolean seated)
    {
        Vector3f forward = new Vector3f(0F, 0F, 1F).rotate(yawRotation((float) bodyYaw));
        double kneeForward = seated ? 0.42D : 0.10D + crouch * 0.22D;
        double kneeLift = seated ? 0.035D : 0.015D + crouch * 0.045D;
        Vector3f lateral = new Vector3f(left ? -0.02F : 0.02F, 0F, 0F)
            .rotate(yawRotation((float) bodyYaw));
        return new Vec3d(
            (hip.x + foot.x) * 0.5D + forward.x * kneeForward + lateral.x,
            (hip.y + foot.y) * 0.5D + kneeLift,
            (hip.z + foot.z) * 0.5D + forward.z * kneeForward + lateral.z
        );
    }

    private static Quaternionf directionRotation(Vec3d start, Vec3d end, Quaternionf inverseRoot)
    {
        Vector3f direction = new Vector3f((float) (end.x - start.x), (float) (end.y - start.y),
            (float) (end.z - start.z));
        if (direction.lengthSquared() < 1.0E-8F) return new Quaternionf();
        direction.rotate(inverseRoot).normalize();
        return new Quaternionf().rotationTo(new Vector3f(0F, -1F, 0F), direction);
    }

    /** Convert a desired root-space orientation into the local orientation under a parent bone. */
    private static Quaternionf relativeRotation(Quaternionf parentRootRotation, Quaternionf childRootRotation)
    {
        return new Quaternionf(parentRootRotation).invert().mul(childRootRotation).normalize();
    }

    private static void setBone(Pose pose, String name, Quaternionf rotation)
    {
        PoseTransform transform = pose.getOrCreate(name);
        transform.rotationMode = Transform.RotationMode.QUATERNION;
        transform.quat.set(rotation).normalize();
    }

    private static void alignPoseQuaternionSigns(Pose current, Pose previous)
    {
        if (previous == null) return;
        for (Map.Entry<String, PoseTransform> entry : current.transforms.entrySet())
        {
            PoseTransform before = previous.transforms.get(entry.getKey());
            PoseTransform now = entry.getValue();
            if (before == null || before.rotationMode != Transform.RotationMode.QUATERNION
                || now.rotationMode != Transform.RotationMode.QUATERNION)
            {
                continue;
            }
            if (before.quat.dot(now.quat) < 0F)
            {
                now.quat.set(-now.quat.x, -now.quat.y, -now.quat.z, -now.quat.w);
            }
        }
    }

    private static void writeIkTarget(KeyframeChannel target, KeyframeChannel pole, VrSample sample,
                                      boolean left, boolean arm, boolean supported)
    {
        if (!supported || target == null || pole == null) return;
        Vec3d end;
        Vec3d middle;
        if (arm)
        {
            end = left ? sample.frame.leftHand() : sample.frame.rightHand();
            if (end == null) return;
            Vec3d start = shoulder(sample, left, yawRotation((float) sample.bodyYaw));
            middle = left ? sample.frame.leftElbow() : sample.frame.rightElbow();
            if (middle == null) middle = estimateJoint(start, end, left,
                yawRotation((float) sample.bodyYaw), ARM_BEND_DISTANCE);
        }
        else
        {
            end = left ? sample.frame.leftFoot() : sample.frame.rightFoot();
            if (end == null) end = estimatedFoot(sample, left, sample.crouch, false);
            if (!sample.seated) end = groundClamp(sample, end);
            Vec3d start = hip(sample, left, sample.crouch, sample.seated, false);
            middle = left ? sample.frame.leftKnee() : sample.frame.rightKnee();
            if (middle == null) middle = estimateKnee(start, end, left, sample.bodyYaw, sample.crouch, sample.seated);
        }
        insertTargetValue(target, sample.tick, toModelLocal(sample, end));
        insertTargetValue(pole, sample.tick, toModelLocal(sample, middle));
    }

    private static Vec3d toModelLocal(VrSample sample, Vec3d worldPosition)
    {
        Vec3d relative = worldPosition.subtract(new Vec3d(sample.x, sample.y, sample.z));
        Vector3f local = new Vector3f((float) relative.x, (float) relative.y, (float) relative.z);
        local.rotate(new Quaternionf(yawRotation((float) sample.bodyYaw)).invert());
        local.mul(16F);
        return new Vec3d(local.x, local.y, local.z);
    }

    private static boolean supportsTargetValue(KeyframeChannel channel)
    {
        /* FormProperties.getOrCreate uses BBS TrackBehaviours.factory for IK/Pole kinds. */
        return channel != null && channel.getFactory() != null;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void insertTargetValue(KeyframeChannel channel, float tick, Vec3d value)
    {
        if (channel != null && supportsTargetValue(channel))
        {
            channel.insert(tick, new Vector3f((float) value.x, (float) value.y, (float) value.z));
        }
    }

    private static Quaternionf yawRotation(float yawDegrees)
    {
        /* Minecraft yaw 0 faces +Z; positive entity yaw turns toward -X. */
        return new Quaternionf().rotationY((float) Math.toRadians(-yawDegrees));
    }

    private static double unwrap(double previous, double angle)
    {
        if (!Double.isFinite(previous)) return angle;
        return previous + wrapDegrees(angle - previous);
    }

    private static double wrapDegrees(double value)
    {
        value %= 360D;
        if (value >= 180D) value -= 360D;
        if (value < -180D) value += 360D;
        return value;
    }

    private static void limitVector(Vector3f vector, float maxLength)
    {
        float length = vector.length();
        if (length > maxLength && length > 1.0E-6F) vector.mul(maxLength / length);
    }

    private static double clamp(double value, double min, double max)
    {
        return Math.max(min, Math.min(max, value));
    }

    private static float clamp(float value, float min, float max)
    {
        return Math.max(min, Math.min(max, value));
    }

    private static void simplify(KeyframeChannel channel)
    {
        if (channel != null) channel.simplify();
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
