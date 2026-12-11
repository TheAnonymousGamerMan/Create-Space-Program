package com.spacemod.flight;

import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.planet.CubeSphere.Face;

import java.util.UUID;

/** Server-side flight state of one spacecraft (a Sable ship with a Flight Computer). */
public final class Craft {
    public enum Mode { PHYSICS, RAILS }

    public Mode mode = Mode.PHYSICS;
    /** In the space dimension: the name of its bubble's reference body (latest is about that body), else null. */
    public String spaceRef;

    /** Rails: the exact state at {@link #epoch} (inertial, s). */
    public Kepler.State railsState;
    public double epoch;

    // FlightStep bookkeeping (see FlightStep.In / Out), in the ship's frame coordinates
    public Face patch;
    public D3 bias = D3.ZERO;
    public D3 lastOmega = D3.ZERO;
    /** Frame turning still to be applied (rotation vector, frame coordinates): large turns are spread out. */
    public D3 pendingTurn = D3.ZERO;

    // controls (server-owned throttle, last pilot input)
    public double throttle;
    public float pitch, yaw, roll;
    /**
     * The turn the Flight Computer asked for last physics tick (Dec 10), ship axes, length 0..1 (1: its
     * full turning push): the Thrusters' gimbals swing their nozzles to help it.
     */
    public volatile double turnX, turnY, turnZ;
    public long lastInputTick = Long.MIN_VALUE;
    public UUID pilot;
    /** Chunk of this ship's pilot ticket (PilotTickets), or Long.MIN_VALUE. */
    public long ticketChunk = Long.MIN_VALUE;
    /** Ticks left during which attitude changes are the pilot's (steering, then SAS braking). */
    public int steerCooldown;
    // per-tick attitude trace (diagnostics): frame turn seen and spin injected in this tick's substeps
    public int traceSubsteps;
    public double traceMaxSubDeg;
    public com.spacemod.orbit.D3 traceFrameTurn = com.spacemod.orbit.D3.ZERO;
    public com.spacemod.orbit.D3 traceInjected = com.spacemod.orbit.D3.ZERO;
    public long traceUntil;
    public double lastProbeRot = -1;
    public Face tracePatch;

    // ---- guidance (Flight.guidance, FlightComputerBlockEntity hold steering)
    /** Attitude hold: which orbit direction the Flight Computer points the ship's thrust axis along. */
    public enum Hold { OFF, PROGRADE, RETROGRADE, NORMAL, ANTINORMAL, RADIAL_OUT, RADIAL_IN, MANEUVER }

    public Hold hold = Hold.OFF;
    /**
     * Auto burn (Dec 5, Flight.autoBurn): fly the maneuver node by itself. autoBurning once the
     * burn has started; autoState for the HUD: 0 off, 1 waiting for the node, 2 turning to it, 3 burning.
     */
    public boolean autoBurn, autoBurning;
    public byte autoState;
    /** The last auto burn, for /spacemod test autoburn: when it started, the node's delta-v and how far off it ended (m/s). */
    public double autoStartT = Double.NaN, autoDoneDv = Double.NaN, autoDoneOff = Double.NaN;
    /** Hold target as a unit world (grid) direction, refreshed every tick; null when there is none. */
    public D3 holdWorld;
    /** Thrust axis (else the Flight Computer's nose) as an inertial unit vector, and its angle to the hold target (deg, NaN without one). */
    public D3 headingInertial;
    /** The ship's up (for the navball's roll), inertial unit vector, or null. */
    public D3 topInertial;
    public double holdErrorDeg = Double.NaN;
    /** Thrust direction in the ship's own axes (sum of the engines' pushes), null without engines. */
    public D3 thrustLocal;
    /**
     * Fuel (Dec 11, see Fuel): what the engines burned on the physics tick (mB, taken from the tanks
     * on the server tick), what is owed below 1 mB, the tanks found, the Rocket Fuel in them and their
     * room for it (mB), whether the engines may fire, the thrust-weighted fuel use of the ship's
     * engines (1 = iron), and the delta-v left (m/s; infinite when fuel isn't needed).
     */
    public volatile double fuelThisTick;
    public double fuelDebt;
    public java.util.List<net.neoforged.neoforge.fluids.capability.IFluidHandler> fuelTanks;
    public long fuelScanTick = Long.MIN_VALUE / 2, fuel, fuelCapacity;
    public volatile boolean hasFuel = true;
    public double fuelFactor = 1.0, deltaV = Double.POSITIVE_INFINITY;
    /** Tests: the engines fire without fuel. */
    public boolean freeFuel;
    /** Reaction Wheels on the ship (Dec 11), counted by Flight each tick. */
    public volatile int wheels;
    public int engines;
    public double mass;
    /** Air drag in the last physics substep (Atmosphere): density there, speed relative to the air (m/s), drag acceleration (m/s^2), frontal area (m^2). */
    public double airDensity, airSpeed, dragAccel, dragArea;
    /** Full-throttle acceleration (m/s^2) from the engines' thrust and the ship's mass (0 without engines). */
    public double maxAccel;
    /** The one maneuver node: absolute orbital time and delta-v (prograde, normal, radial, m/s at the node). */
    public boolean nodeActive;
    public double nodeTime, nodePro, nodeNrm, nodeRad;
    /** The node's delta-v as an inertial vector, fixed when the node is set or edited. */
    public D3 nodeDv = D3.ZERO;
    /**
     * Where the node is: the direction from the body's centre at the node when it was set (inertial,
     * as the state), and the GM it was set with. NodeLock keeps a far node at this place on the
     * orbit (Dec 5), so it doesn't slide round as the orbit is worked out again every tick.
     */
    public D3 nodeDir;
    public double nodeMu;
    /** The body the node was set round (taken on the first tick after it is set): the Nether and the Overworld share a GM. */
    public String nodeRef;
    /** Game tick of the last "Jupiter pushes you back" message (Dec 6). */
    public long lastPushTell = Long.MIN_VALUE / 4;
    /** Delta-v the engines have applied since then (velocity change beyond a free coast, thrusting ticks only). */
    public D3 nodeApplied = D3.ZERO;
    /** The previous tick's state, for measuring the applied delta-v. */
    public Kepler.State guidePrev;
    public double guidePrevTime = Double.NaN;

    /** Ticks since the engines last pushed (rails need a quiet coast). */
    public int quietTicks;
    /** Set by engines during a tick when they produce thrust. */
    public boolean thrustThisTick;

    /** Latest inertial state (end of the last tick) and its time, for telemetry and saving. */
    public Kepler.State latest;
    public double latestTime;

    public boolean restoreChecked;
    public int telemetryCountdown;
    /** Bodies in this ship's group last tick (rails only for single-body ships). */
    public int groupSize = 1;

    // ---- diagnostics (see Flight: calibration, continuity probe, rails sessions)
    /** Engine impulse applied this tick (sum over engines and substeps, N s) and engines that fired. */
    public double impulseThisTick;
    public int enginesFired;
    /** Calibration window: impulse, ticks, and the inertial velocity at its start. */
    public double windowImpulse;
    public int windowTicks;
    public Kepler.State windowStart;
    public double windowStartTime;
    /** Continuity probe: the previous tick's state, attitude and what happened since. */
    public Kepler.State probePrev;
    public double probePrevTime;
    public org.joml.Matrix3d probePrevAttitude;
    public boolean teleportedThisTick;
    public Mode modeLastTick = Mode.PHYSICS;
    public Face patchLastTick;
    public final ProbeStats probe = new ProbeStats();
    /** Rails session: when it began, its worst position error and attitude drift, edge crossings. */
    public long railsSince;
    public double railsMaxOff;
    public org.joml.Matrix3d railsAttitude;
    public double railsMaxDrift;
    public int railsTeleports;
    // ---- repeated rails on/off test (/spacemod orbit cycle)
    public int cycleTicks, cycleLeft, cycleCounter;
    public boolean forcePhysics;
    /** Set when Sable moves this ship to a holding chunk (unloaded rather than destroyed). */
    public boolean unloaded;

    /** Worst and mean per-tick residuals against an exact coast, by what happened in the tick. */
    public static final class ProbeStats {
        public final double[] maxPos = new double[4], maxVel = new double[4], maxRot = new double[4], sumPos = new double[4];
        public final int[] n = new int[4];
        public static final String[] KIND = {"plain", "rails switch", "edge teleport", "patch change"};

        public void add(int kind, double pos, double vel, double rot) {
            maxPos[kind] = Math.max(maxPos[kind], pos);
            maxVel[kind] = Math.max(maxVel[kind], vel);
            maxRot[kind] = Math.max(maxRot[kind], rot);
            sumPos[kind] += pos;
            n[kind]++;
        }

        public void reset() {
            java.util.Arrays.fill(maxPos, 0);
            java.util.Arrays.fill(maxVel, 0);
            java.util.Arrays.fill(maxRot, 0);
            java.util.Arrays.fill(sumPos, 0);
            java.util.Arrays.fill(n, 0);
        }
    }
}
