package com.bbsvr.mocap;

/** One high-frequency capture sample, mapped to fractional BBS timeline ticks. */
public class VrSample
{
    public float tick;
    public double x;
    public double y;
    public double z;
    public double bodyYaw;
    public double headYaw;
    public double headHeight;
    public double gaitPhase;
    public double horizontalSpeed;
    public double crouch;
    public boolean seated;
    public VrFrame frame;
}
