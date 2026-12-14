# BBS VR Mocap — development build

Client-side Vivecraft capture add-on for BBS FS.

## Target environment

- Minecraft Java 1.20.1
- Fabric Loader 0.16.14+
- Fabric API 0.92.1+1.20.1
- BBS FS 2.7-1.20.1
- Vivecraft 1.20.1-1.3.15-fabric
- Java 17+ (the mod targets Java 17 bytecode)

## What this development branch changes

- Captures the Vivecraft head and controller positions **and rotations**.
- Reads optional Vivecraft waist, elbow, knee and foot data when the active tracking mode provides it.
- Writes whole-character movement and yaw to the BBS `transform` property track.
- Writes skeletal movement to the BBS `pose` property track.
- Provides independent FK / BBS IK / Hybrid mode cycling for left and right arms and legs.
- Uses arm-reach limiting, a block raycast for hand targets, and pose smoothing.
- Estimates body lean and a basic walking cycle when only a headset and two controllers are available.

### Important tracking limits

With a Quest headset and only its two controllers, Vivecraft normally supplies the head and hands, not tracked feet, knees, waist or elbows. Those missing body parts are estimated; they are not genuine full-body motion capture. Actual foot and joint capture needs supported trackers and a Vivecraft full-body tracking mode.

BBS IK target/pole tracks are added only when their runtime keyframe factories expose the expected `Vector3f` value type. This is a type-safety check, **not** automatic proof that the replay model has a correctly configured IK chain. The model must already contain matching BBS controllers (the recorder looks for `controller_left_arm`, `controller_right_arm`, `controller_left_leg`, and `controller_right_leg`). The default **Hybrid** mode keeps FK Pose curves alongside IK targets; use it for the first tests. Pure IK mode can leave a limb without FK curves if its BBS controller chain is missing or named differently. The IK path still needs a successful build and in-game validation against the exact BBS 2.7 JAR.

The current bone mapping assumes common names such as `head`, `body`, `left_arm`, `left_forearm`, `right_arm`, `left_leg`, and `left_shin`. It does not yet introspect arbitrary custom skeletons or automatically map different bone names. A custom rig with different names needs a mapping step before it can be considered supported.

Sampling currently occurs once per client tick (nominally 20 samples/second), not once per VR render frame. Fast gestures may therefore be less detailed than render-rate capture. Hand raycasts constrain the captured hand endpoint before a solid block; they do not provide full character collision physics or guarantee that every bone/model will remain outside walls.

## Build on Windows

1. Install a JDK 17 or newer and confirm `java -version` works.
2. Extract the project folder.
3. Run `build.bat`, or run `gradlew.bat build` from Command Prompt in the project folder.
4. After a successful build, the candidate JAR should be at `build\libs\bbs-vr-mocap-0.2.0-dev.jar`.

The first build requires internet access because Gradle and the pinned mod dependencies are downloaded from their repositories.

## Build with GitHub Actions

Upload this project as a GitHub repository, open **Actions**, enable workflows if asked, then run **Build Fabric Mod JAR**. Download the artifact named `bbs-vr-mocap-fabric-1.20.1`; the JAR is inside the downloaded ZIP.

## Install

Only install a candidate JAR after the build completes successfully. Put it in the Fabric 1.20.1 `mods` folder together with the target versions listed above. Keep the previously tested JAR in a backup folder until the development build passes an in-game test.

## Recording workflow

1. Open a film and create/select a replay whose root form is a BBS Model form.
2. Set the playhead to the desired starting tick and press **Arm VR recording** in the replay actions.
3. Enter Vivecraft VR and bind **Start / stop VR recording** (F8 by default) to a controller button in Vivecraft's controls, or use F8 on the keyboard.
4. Press once to start and again to stop.
5. Reopen the replay editor and inspect the separate `transform` and `pose` tracks. IK tracks appear only when their target factories and configured model chains are supported.

Use a new/empty replay for the first test so old animation keys do not interfere with the captured result.

## Known validation blocker

This source checkout was edited in an environment that could not resolve external hosts, so Gradle 9.2.0 and the pinned dependencies could not be downloaded here. No compiled or tested JAR is included. The source and workflow are prepared, but the development build is not yet verified against the actual installed BBS FS 2.7 binary.
