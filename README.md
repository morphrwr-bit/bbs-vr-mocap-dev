# BBS VR Mocap — 0.3.0-dev

Client-side Vivecraft capture add-on for Minecraft 1.20.1 / Fabric and BBS FS 2.7.

## Two separate capture profiles

### Blocky / Mojang cube rig

For rigs with only six rigid parts: `head`, `body`, `left_arm`, `right_arm`, `left_leg`, `right_leg`.

- Writes rigid-part motion to the BBS `pose` track.
- Does not create forearm, hand, shin or knee bone tracks.
- Arms and legs are positioned as independent cube-like parts rather than deforming a jointed mesh.
- Bone rotations are converted from desired root-space directions into each part’s parent-local space.
- The initial headset offset is stored in the initial root-local frame to avoid yaw-dependent head drift.
- Uses a gait estimate and a ground ray test for foot placement.
- Uses a lowered body/shoulder position and forward legs in Vivecraft seated mode; crouch is estimated from headset height.

This profile is based on the rigid, independent cube-part approach described by Element Animation's rigging artist, not a claim that every official Minecraft animation uses the exact same rig.

### Articulated / BBS IK rig

For rigs with articulated bones and BBS IK chains.

- Writes head, torso, upper-arm, forearm, hand, thigh, shin and foot motion into the BBS `pose` track.
- Converts each articulated segment orientation into the local space of its parent bone, avoiding double application of upper-arm/thigh rotations.
- Writes root translation and heading into the BBS `transform` track.
- Writes BBS IK target and pole-target tracks for the standard controller names `controller_left_arm`, `controller_right_arm`, `controller_left_leg`, and `controller_right_leg`.
- Always keeps FK bone keys as a fallback. The presence of a vector keyframe channel is not treated as proof that an IK chain exists on the selected rig.
- IK target and pole positions are converted from world coordinates into root-local model coordinates and scaled to Blockbench model units.

The selected model must have corresponding bone names and IK controllers. BBS 2.6+ can generate `*_end`, `controller_*`, and `pole_*` helper bones with its **Create bones for IK** action. The target controller names must match the track names above. If a custom rig uses different names, its mapping must be added before IK can drive those chains.

## Capture input and limitations

- Head and both controller positions/rotations are read from Vivecraft's interpolated world-render pose.
- Render sampling is capped at 90 samples/second and written at fractional BBS timeline ticks.
- If Vivecraft FBT supplies elbow, knee, waist or foot data, that data is used. With a Quest headset and two controllers only, elbows, knees and feet are estimated. They are not real full-body tracking.
- Foot-grounding is a raycast approximation against Minecraft block collision shapes for standing/crouched motion. Seated estimates keep the feet raised rather than snapping them to the floor. This is not a full character physics or wall-collision solver.

## Controls

1. Select the BBS Model replay in the Film editor.
2. In the BBS VR Mocap controls, choose **Use Blocky / Mojang cube rig** or **Use Articulated / BBS IK rig** to match the model.
3. Click **Arm VR motion capture**.
4. Enter Vivecraft VR. Press **F8** to start capture and **F8** again to stop and write keyframes.

FK and IK are not user-facing switches in this build. The articulated profile writes FK fallback keys and BBS IK target/pole tracks together. The rig's own BBS IK setup determines whether the target tracks solve the limb.

## Build

- Java 17+ (GitHub Actions uses Temurin 21)
- Fabric Loader 0.16.14
- Fabric API 0.92.1+1.20.1
- BBS FS 2.7-1.20.1 (`tD7xHigj`)
- Vivecraft 1.20.1-1.3.15-fabric API (`DLbOrHoZ`)

Build with `./gradlew build` (Linux/macOS) or `build.bat` (Windows). The JAR is produced in `build/libs/`.

## Validation status

Source-level syntax parsing passes. A local Gradle build could not start in the authoring environment because it could not resolve `services.gradle.org`; GitHub Actions must perform the dependency-resolved compile. Runtime motion still requires in-game tests on the exact Blocky and Articulated BBS rigs. Do not treat a successful compile alone as proof that either rig is fully validated.
