package com.bbsvr.mocap;

/** One tick of captured world-space motion, before it is converted to BBS tracks. */
public class VrSample
{
    public int tick;

    public double x;
    public double y;
    public double z;
    public float yaw;

    public double gaitPhase;
    public double horizontalSpeed;
    public VrFrame frame;
}
