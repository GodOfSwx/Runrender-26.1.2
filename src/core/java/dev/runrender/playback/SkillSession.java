package dev.runrender.playback;

import dev.runrender.model.*;
import dev.runrender.presentation.FrameInterpolator;
import dev.runrender.presentation.RenderSnapshot;
import dev.runrender.simulation.SkillSimulator;
import dev.runrender.simulation.SpaceTransform;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Top-level runtime playback session orchestrating phase transitions, phase isolation,
 * signals, deterministic seeking, error containment, and zero-alloc double-buffered snapshots.
 */
public final class SkillSession {
    public enum State { CREATED, RUNNING, PAUSED, COMPLETED, FAILED }

    private static final double EPSILON = Epsilons.TIME;

    // Scheduled controls have no visit constraint (liveVisit == 0).
    private record Input(double time, SignalPayload signal, String parameter, double value,
                         Vec3 origin, Vec3 forward, int liveVisit, boolean movingAnchor,
                         Consumer<SpaceTransform> anchorChange) {
        Input(double time, SignalPayload signal, String parameter, double value,
              Vec3 origin, Vec3 forward, int liveVisit, boolean movingAnchor) {
            this(time, signal, parameter, value, origin, forward, liveVisit, movingAnchor, null);
        }
        Input(double time, SignalPayload signal, String parameter, double value) {
            this(time, signal, parameter, value, null, null, 0, false);
        }
    }

    @FunctionalInterface
    public interface AnchorHandoffListener {
        void onAnchorHandoff(String fromPhase, String toPhase, String anchorElement,
                             double worldX, double worldY, double worldZ);
    }

    private final SkillDefinition definition;
    private final SpaceTransform space;
    private final SkillSimulator simulator;
    private final PhaseClock clock = new PhaseClock();
    private final FrameInterpolator interpolator = new FrameInterpolator();

    private final RenderSnapshot.Layout snapshotLayout;
    private RenderSnapshot prevSnapshot;
    private RenderSnapshot currSnapshot;

    private final String[] paramNames;
    private final double[] paramValues;
    private final double[] startingParams;
    private final double[] anchorTmp = new double[3];
    private final List<Input> inputs = new ArrayList<>();
    private int nextInput;
    private double cachedEffectTimeline = -1.0;
    private String startPhase;

    private State state = State.CREATED;
    private SkillDefinition.PhaseSpec currentPhase;
    private boolean lockPhase;
    private boolean loopIsolatedPhase;
    private boolean holdIsolatedEnd;
    private boolean trailingDrainOnly;
    private int tickCount;
    private VdfException failure;
    private AnchorHandoffListener anchorListener;

    private SkillSession(SkillDefinition definition, SpaceTransform space) {
        this.definition = definition;
        this.space = space;
        this.simulator = new SkillSimulator(definition, space);
        this.snapshotLayout = RenderSnapshot.Layout.forDefinition(definition);
        this.prevSnapshot = newRenderSnapshot();
        this.currSnapshot = newRenderSnapshot();

        Map<String, SkillDefinition.ParamSpec> defs = definition.params();
        this.paramNames = new String[defs.size()];
        this.paramValues = new double[defs.size()];
        this.startingParams = new double[defs.size()];
        int idx = 0;
        for (Map.Entry<String, SkillDefinition.ParamSpec> e : defs.entrySet()) {
            paramNames[idx] = e.getKey();
            Double bound = definition.boundParams().get(e.getKey());
            paramValues[idx] = e.getValue().clamp(bound != null ? bound : e.getValue().defaultValue());
            idx++;
        }
        System.arraycopy(paramValues, 0, startingParams, 0, paramValues.length);
        this.currentPhase = definition.phase(definition.initialPhase());
        this.clock.reset(currentPhase.effectiveDuration());
    }

    public static SkillSession create(SkillDefinition definition) {
        return new SkillSession(definition, new SpaceTransform.MutableOrigin());
    }

    public static SkillSession create(SkillDefinition definition, SpaceTransform space) {
        return new SkillSession(definition, space);
    }

    public static SkillSession createAtPhase(
            SkillDefinition definition, SpaceTransform space, String phaseId, boolean lockPhase) {
        SkillSession session = new SkillSession(definition, space);
        session.startAtPhase(phaseId, lockPhase);
        return session;
    }

    public void setAnchorHandoffListener(AnchorHandoffListener listener) {
        this.anchorListener = listener;
    }

    public void setLoopIsolatedPhase(boolean loop) {
        this.loopIsolatedPhase = loop;
    }

    /** Keep sampling the isolated phase's final pose against its moving anchor until stopped. */
    public void holdIsolatedEnd() {
        if (!lockPhase || loopIsolatedPhase) throw new IllegalStateException("Expected a non-looping isolated phase");
        holdIsolatedEnd = true;
    }

    public void setParam(String name, double value) {
        if (definition.params().containsKey(name) && (state == State.RUNNING || state == State.PAUSED)) {
            recordLiveParam(clock.effectTime(), name, value);
        }
        applyParam(name, value);
    }

    /** Records a live parameter change and discards scheduled future timeline events after the current cursor. */
    public void setParamAndTruncateFuture(String name, double value) {
        if (definition.params().containsKey(name) && (state == State.RUNNING || state == State.PAUSED)) {
            if (nextInput < inputs.size()) cachedEffectTimeline = -1.0;
            inputs.subList(nextInput, inputs.size()).clear();
            recordLiveParam(clock.effectTime(), name, value);
        }
        applyParam(name, value);
    }

    int recordedInputCount() {
        return inputs.size();
    }

    /** Sets a live parameter that also survives seeks, without adding to the input timeline. */
    public void setSyncedParam(String name, double value) {
        int index = applyParam(name, value);
        if (index >= 0) startingParams[index] = paramValues[index];
    }

    private int applyParam(String name, double value) {
        SkillDefinition.ParamSpec spec = definition.params().get(name);
        if (spec == null) return -1;
        double clamped = spec.clamp(value);
        for (int i = 0; i < paramNames.length; i++) {
            if (paramNames[i].equals(name)) {
                paramValues[i] = clamped;
                return i;
            }
        }
        return -1;
    }

    public double param(String name) {
        for (int i = 0; i < paramNames.length; i++) {
            if (paramNames[i].equals(name)) return paramValues[i];
        }
        return 0.0;
    }

    public void start() {
        startAtPhase(definition.initialPhase(), false);
    }

    public void startAtPhase(String phaseId, boolean lockPhase) {
        this.currentPhase = definition.phase(phaseId);
        this.startPhase = phaseId;
        this.lockPhase = lockPhase;
        this.holdIsolatedEnd = false;
        inputs.clear();
        cachedEffectTimeline = -1.0;
        System.arraycopy(paramValues, 0, startingParams, 0, paramValues.length);
        resetPlayback();
    }

    private void resetPlayback() {
        this.currentPhase = definition.phase(startPhase);
        this.nextInput = 0;
        this.trailingDrainOnly = false;
        this.failure = null;
        this.tickCount = 0;
        this.state = State.RUNNING;

        space.resetForReplay();
        simulator.resetAll();
        prevSnapshot.clearAll();
        currSnapshot.clearAll();
        clock.reset(currentPhase.effectiveDuration());

        evaluateCurrentTick(0.0);
        prevSnapshot.copyFrom(currSnapshot);
    }

    public void setPaused(boolean paused) {
        if (state == State.RUNNING && paused) {
            state = State.PAUSED;
        } else if (state == State.PAUSED && !paused) {
            state = State.RUNNING;
        }
    }

    public void stop() {
        if (state == State.COMPLETED || state == State.FAILED) return;
        state = State.COMPLETED;
        trailingDrainOnly = false;
        simulator.resetAll();
        prevSnapshot.clearAll();
        currSnapshot.clearAll();
    }

    public boolean signal(String name) {
        return signal(SignalPayload.of(name));
    }

    public boolean signal(SignalPayload payload) {
        if (payload == null || state != State.RUNNING || trailingDrainOnly) return false;
        if (signalTransition(payload.name()) == null) {
            // Overrides still take effect on an unmatched signal, but no transition
            // means no timeline branch: keep any pending signals and anchors.
            for (var entry : payload.params().entrySet()) setParam(entry.getKey(), entry.getValue());
            return false;
        }
        recordImmediate(new Input(clock.effectTime(), payload, null, 0.0, null, null, clock.phaseVisit(), false));
        return applySignal(payload);
    }

    /** Schedules an input on the effect clock. Replay to consume an input added at a past time. */
    public void scheduleSignal(double effectTime, SignalPayload payload) {
        if (payload == null) throw new IllegalArgumentException("Signal payload is required");
        schedule(new Input(effectTime, payload, null, 0.0));
    }

    /** Schedules a parameter change on the same clock as signals. */
    public void scheduleParam(double effectTime, String name, double value) {
        if (definition.params().containsKey(name)) schedule(new Input(effectTime, null, name, value));
    }

    private void schedule(Input input) {
        if (!Double.isFinite(input.time()) || input.time() < 0.0) {
            throw new IllegalArgumentException("Input time must be finite and non-negative");
        }
        int index = inputs.size();
        while (index > 0 && inputs.get(index - 1).time() > input.time()) index--;
        inputs.add(index, input);
        if (input.signal() != null) cachedEffectTimeline = -1.0;
        // A late control belongs to replay history, even if there were no
        // other consumed inputs. Keep the pending suffix at or after the cursor.
        // The tick loop treats times within EPSILON as the same boundary.
        if (index < nextInput || input.time() < clock.effectTime() - EPSILON) nextInput++;
    }

    /** Rotates a running flight path at a contact without restarting the phase or its trail. */
    public void scheduleAnchor(double effectTime, Vec3 origin, Vec3 forward) {
        scheduleAnchor(effectTime, origin, forward, false);
    }

    public void scheduleAnchor(double effectTime, Vec3 origin, Vec3 forward, boolean movingAnchor) {
        if (origin == null || forward == null) throw new IllegalArgumentException("Missing flight pose");
        schedule(new Input(effectTime, null, null, 0, origin, forward, 0, movingAnchor));
    }

    /**
     * Replayable change of motion source at a simulation boundary, in insertion order
     * with signals and parameters. Apply only to the supplied transform: replay may
     * run more than once and on another session. Never fire transient cues here.
     */
    public void scheduleAnchorChange(double effectTime, Consumer<SpaceTransform> change) {
        if (change == null) throw new IllegalArgumentException("Missing anchor change");
        schedule(new Input(effectTime, null, null, 0, null, null, 0, false, change));
    }

    private void recordLiveParam(double effectTime, String name, double value) {
        Input edit = new Input(effectTime, null, name, value, null, null, clock.phaseVisit(), false);
        // Only coalesce consecutive live edits at this exact cursor. A signal or
        // scheduled input between edits may have observed the earlier value.
        for (int i = nextInput - 1; i >= 0; i--) {
            Input existing = inputs.get(i);
            if (existing.parameter() == null || existing.liveVisit() != edit.liveVisit()
                    || existing.time() != effectTime) break;
            if (name.equals(existing.parameter())) {
                inputs.set(i, edit);
                return;
            }
        }
        // This edit was applied immediately. It belongs in the consumed prefix,
        // not among future events discarded by the next branch edit.
        inputs.add(nextInput++, edit);
    }

    private void recordImmediate(Input input) {
        cachedEffectTimeline = -1.0;
        inputs.subList(nextInput, inputs.size()).clear();
        inputs.add(input);
        nextInput++;
    }

    private boolean applySignal(SignalPayload payload) {
        if (trailingDrainOnly || state != State.RUNNING) return false;
        for (Map.Entry<String, Double> p : payload.params().entrySet()) {
            applyParam(p.getKey(), p.getValue());
        }
        var transition = signalTransition(payload.name());
        if (transition == null) return false;
        performTransition(transition, payload);
        return true;
    }

    private SkillDefinition.TransitionSpec signalTransition(String name) {
        return lockPhase ? null : signalTransition(currentPhase, name);
    }

    private static SkillDefinition.TransitionSpec signalTransition(SkillDefinition.PhaseSpec phase, String name) {
        var transitions = phase.transitions();
        for (int i = 0; i < transitions.size(); i++) {
            var tr = transitions.get(i);
            if (tr.trigger() == SkillDefinition.TransitionTrigger.SIGNAL && tr.signal().equals(name)) return tr;
        }
        return null;
    }

    public void tick(double dt) {
        tick(dt, false);
    }

    /**
     * Same simulation as tick, for callers that consume snapshot data before the next step.
     * The current and previous buffers may exchange roles. Never retain either across calls.
     */
    public void tickBuffered(double dt) {
        tick(dt, true);
    }

    private void tick(double dt, boolean rotate) {
        if (state != State.RUNNING || !Double.isFinite(dt) || dt < 0.0) return;

        double end = clock.effectTime() + dt;
        if (!Double.isFinite(end)) throw new IllegalArgumentException("Playback time overflow");
        // Rotate only if this step will overwrite all channels in the current phase.
        // Zero-time edits, queued inputs, boundaries and trailing drain can retain old data.
        if (rotate && end > clock.effectTime() && !trailingDrainOnly && !holdIsolatedEnd
                && (nextInput == inputs.size() || inputs.get(nextInput).time() > end + EPSILON)
                && clock.phaseTime() + dt + EPSILON < automaticBoundaryTime()) {
            RenderSnapshot scratch = prevSnapshot;
            prevSnapshot = currSnapshot;
            currSnapshot = scratch;
        } else {
            prevSnapshot.copyFrom(currSnapshot);
        }
        tickCount++;
        int transitionsAtSameTime = 0;
        while (state == State.RUNNING) {
            boolean anchorChanged = false;
            boolean transitioned = false;
            while (nextInput < inputs.size() && inputs.get(nextInput).time() <= clock.effectTime() + EPSILON
                    && state == State.RUNNING) {
                Input input = inputs.get(nextInput);
                // A live edit or signal observed after entering a visit at this clock
                // cannot preempt that entry on replay. Scheduled controls still win ties.
                if (input.liveVisit() > clock.phaseVisit() && !trailingDrainOnly && checkAutomaticTransitions()) {
                    transitioned = true;
                    break;
                }
                if (state != State.RUNNING) return;
                nextInput++;
                if (input.signal() != null) {
                    if (applySignal(input.signal())) anchorChanged = false; // New phase already sampled.
                } else if (input.anchorChange() != null) {
                    input.anchorChange().accept(space);
                    anchorChanged = true;
                } else if (input.origin() != null) {
                    Vec3 p = input.origin();
                    if (input.movingAnchor()) space.beginWorldMotion(p, input.forward());
                    else space.anchorToWorld(p.x(), p.y(), p.z(), input.forward());
                    anchorChanged = true;
                } else applyParam(input.parameter(), input.value());
            }
            if (state != State.RUNNING) return;

            if (transitioned || (!trailingDrainOnly && checkAutomaticTransitions())) {
                if (++transitionsAtSameTime > definition.phases().size()) {
                    fail(new VdfException("PLAYBACK_TRANSITION_LOOP", currentPhase.id(),
                            "Automatic transitions did not advance the effect clock"));
                }
                continue;
            }
            if (state != State.RUNNING || clock.effectTime() >= end) {
                // A redirect at the endpoint has no remaining step to publish its pose.
                // Sample once at zero elapsed time, after the original step's births and bursts.
                if (anchorChanged) refreshSnapshot();
                return;
            }
            double inputTime = nextInput < inputs.size() ? inputs.get(nextInput).time() : Double.POSITIVE_INFINITY;
            double next = Math.min(end, inputTime);
            double rateBoundary = Double.POSITIVE_INFINITY;
            if (!trailingDrainOnly && !holdIsolatedEnd) {
                double boundary = automaticBoundaryTime();
                double boundaryTime = clock.effectTime() + (boundary - clock.phaseTime());
                next = Math.min(next, boundaryTime);
                if (boundaryTime <= inputTime) rateBoundary = boundary;
            }
            double step = next - clock.effectTime();
            if (step <= 0.0) return;
            double simulationStep = step;
            if (holdIsolatedEnd) {
                simulationStep = Math.min(step, clock.phaseDuration() - clock.phaseTime());
                clock.advanceHeld(step);
            } else {
                clock.advance(step);
            }
            transitionsAtSameTime = 0;
            if (trailingDrainOnly) {
                simulator.stepTrailingOnly(clock.effectTime(), step, currSnapshot);
                if (!simulator.hasTrailingActivity()) state = State.COMPLETED;
            } else {
                // The automatic transition consumes this visit within TIME tolerance. Close only
                // the rate interval; keep the sampled pose, elapsed physics and input times intact.
                double through = clock.phaseTime();
                if (through < rateBoundary && through + EPSILON >= rateBoundary) through = rateBoundary;
                evaluateCurrentTick(simulationStep, through);
            }
        }
    }

    /**
     * Prepare an isolated session to replay another session's recorded route on its own space.
     * The caller supplies the fixed steps and decides when the rebuilt state is safe to publish.
     */
    public void prepareReplayFrom(SkillSession source) {
        if (source == this || source.definition != definition) {
            throw new IllegalArgumentException("Replay needs a separate session for the same definition");
        }
        startPhase = source.startPhase != null ? source.startPhase : definition.initialPhase();
        lockPhase = source.lockPhase;
        loopIsolatedPhase = source.loopIsolatedPhase;
        holdIsolatedEnd = source.holdIsolatedEnd;
        inputs.clear();
        inputs.addAll(source.inputs);
        cachedEffectTimeline = source.cachedEffectTimeline;
        System.arraycopy(source.startingParams, 0, startingParams, 0, startingParams.length);
        System.arraycopy(startingParams, 0, paramValues, 0, paramValues.length);
        resetPlayback();
    }

    public void seekTo(double targetSeconds, double fixedStepDt) {
        if (!Double.isFinite(targetSeconds) || targetSeconds < 0.0 || !Double.isFinite(fixedStepDt) || fixedStepDt <= 0.0) {
            throw new IllegalArgumentException("seekTo requires non-negative targetSeconds and positive fixedStepDt");
        }
        if (startPhase == null) startPhase = definition.initialPhase();
        System.arraycopy(startingParams, 0, paramValues, 0, paramValues.length);
        resetPlayback();
        int steps = (int) Math.floor(targetSeconds / fixedStepDt);
        double rem = targetSeconds - steps * fixedStepDt;
        for (int i = 0; i < steps && state == State.RUNNING; i++) {
            tick(fixedStepDt);
        }
        if (rem > EPSILON && state == State.RUNNING) {
            tick(rem);
        } else if (targetSeconds == 0.0) {
            tick(0.0);
        }
    }

    public void sample(double partialTick, RenderSnapshot out) {
        interpolator.interpolate(prevSnapshot, currSnapshot, partialTick, out);
    }

    /** Samples changed live parameters or anchors without advancing the playback clock. */
    public void refreshSnapshot() {
        if (!trailingDrainOnly && (state == State.RUNNING || state == State.PAUSED)) evaluateCurrentTick(0.0);
    }

    public void sampleBetween(RenderSnapshot prev, RenderSnapshot curr, double partialTick, RenderSnapshot out) {
        interpolator.interpolate(prev, curr, partialTick, out);
    }

    /** Rebuild a local preview on an edited definition, keeping its inputs and time within the same visit. */
    public boolean restorePreviewFrom(SkillSession previous, double fixedStepDt) {
        if (!definition.phases().containsKey(previous.currentPhaseId())
                || !definition.phases().containsKey(previous.startPhase)) return false;
        for (int i = 0; i < previous.paramNames.length; i++) {
            String name = previous.paramNames[i];
            double original = previous.definition.boundParams().getOrDefault(name, previous.definition.params().get(name).defaultValue());
            if (previous.startingParams[i] != original) applyParam(name, previous.startingParams[i]);
        }
        startAtPhase(previous.startPhase, previous.lockPhase);
        setLoopIsolatedPhase(previous.loopIsolatedPhase);
        inputs.addAll(previous.inputs);

        // Find the new entry time even when a preceding phase was lengthened or shortened.
        while (clock.phaseVisit() < previous.phaseVisit() && state == State.RUNNING && !trailingDrainOnly) {
            int visit = clock.phaseVisit();
            tick(Math.max(0.0, phaseTimelineDuration() - clock.phaseTime()));
            if (clock.phaseVisit() == visit) return false;
        }
        if (state != State.RUNNING || clock.phaseVisit() != previous.phaseVisit()
                || !currentPhaseId().equals(previous.currentPhaseId())) return false;
        double start = clock.effectTime() - clock.phaseTime();
        double maxAge = Math.max(0.0, phaseTimelineDuration() - 2.0 * EPSILON);
        double age = previous.trailingDrainOnly ? previous.phaseTime() : Math.min(previous.phaseTime(), maxAge);
        seekTo(start + age, fixedStepDt);
        if (state != State.RUNNING || !currentPhaseId().equals(previous.currentPhaseId())
                || clock.phaseVisit() != previous.phaseVisit()) return false;
        setPaused(previous.state == State.PAUSED);
        return true;
    }

    private void evaluateCurrentTick(double dt) {
        evaluateCurrentTick(dt, clock.phaseTime());
    }

    private void evaluateCurrentTick(double dt, double ratePhaseTime) {
        try {
            simulator.stepPhaseTick(currentPhase, clock.phaseVisit(), clock.phaseTime(), clock.effectTime(), dt,
                    paramNames, paramValues, paramNames.length, currSnapshot, ratePhaseTime);
        } catch (VdfException ex) {
            fail(ex);
        }
    }

    private void fail(VdfException ex) {
        this.failure = ex;
        this.state = State.FAILED;
        simulator.resetAll();
        prevSnapshot.clearAll();
        currSnapshot.clearAll();
    }

    private double automaticBoundaryTime() {
        double boundary = clock.phaseDuration();
        if (!lockPhase) {
            List<SkillDefinition.TransitionSpec> transitions = currentPhase.transitions();
            for (int i = 0; i < transitions.size(); i++) {
                var tr = transitions.get(i);
                if (tr.trigger() == SkillDefinition.TransitionTrigger.TIME) {
                    boundary = Math.min(boundary, tr.atSeconds());
                }
            }
        }
        return boundary;
    }

    /** Duration reachable on this visit, including any already recorded signal that ends it early. */
    public double phaseTimelineDuration() {
        double start = clock.effectTime() - clock.phaseTime();
        double duration = automaticBoundaryTime();
        double end = start + duration;
        for (int i = nextInput; i < inputs.size(); i++) {
            Input input = inputs.get(i);
            if (input.time() >= end || (input.liveVisit() > clock.phaseVisit() && input.time() + EPSILON >= end)) break;
            if (input.signal() != null && signalTransition(input.signal().name()) != null) {
                return Math.max(0.0, input.time() - start);
            }
        }
        return duration;
    }

    public double effectTimeAtPhaseFraction(double fraction) {
        double start = Math.max(0.0, clock.effectTime() - clock.phaseTime());
        double duration = phaseTimelineDuration();
        // The exact end belongs to the next visit. Keep the last slider position inside this one.
        double last = Math.max(0.0, duration - 2.0 * EPSILON);
        return start + Math.min(Math.clamp(fraction, 0.0, 1.0) * duration, last);
    }

    /**
     * Authored span of the replay route from its first phase, not counting residual particle/trail drain.
     * Recorded signals on that route still count after seeking backward. An automatic cycle exposes one traversal
     * until the same phase is encountered again without an intervening signal transition.
     */
    public double effectTimelineDuration() {
        if (lockPhase) return phaseTimelineDuration();
        if (cachedEffectTimeline >= 0.0) return cachedEffectTimeline;
        var phase = definition.phase(startPhase == null ? definition.initialPhase() : startPhase);
        var visited = new HashSet<String>();
        double start = 0.0;
        int cursor = 0;
        int visit = 1;
        while (visited.add(phase.id())) {
            var transitions = phase.transitions();
            double boundary = Math.max(0.05, phase.effectiveDuration());
            for (var tr : transitions) {
                if (tr.trigger() == SkillDefinition.TransitionTrigger.TIME) boundary = Math.min(boundary, tr.atSeconds());
            }
            double end = start + boundary;
            SkillDefinition.TransitionSpec next = null;
            // Like tick(), consume same-time scheduled inputs first, but leave edits
            // that were made in a later visit at the boundary for that visit.
            while (cursor < inputs.size() && inputs.get(cursor).time() <= end + EPSILON) {
                var input = inputs.get(cursor);
                if (input.liveVisit() > visit && input.time() + EPSILON >= end) break;
                cursor++;
                if (input.signal() == null) continue;
                next = signalTransition(phase, input.signal().name());
                if (next != null) {
                    end = Math.clamp(input.time(), start, end);
                    visited.clear();
                    break;
                }
            }
            if (next == null) {
                for (var tr : transitions) {
                    if (tr.trigger() == SkillDefinition.TransitionTrigger.TIME && tr.atSeconds() <= boundary + EPSILON) {
                        next = tr;
                        break;
                    }
                }
            }
            if (next == null) {
                for (var tr : transitions) {
                    if (tr.trigger() == SkillDefinition.TransitionTrigger.COMPLETE) {
                        next = tr;
                        break;
                    }
                }
            }
            start = end;
            if (next == null) break;
            phase = definition.phase(next.targetPhase());
            visit++;
        }
        return cachedEffectTimeline = start;
    }

    public double effectTimeAtEffectFraction(double fraction) {
        if (lockPhase) return effectTimeAtPhaseFraction(fraction);
        double duration = effectTimelineDuration();
        // Preserve the last sample instead of stepping past the terminal boundary.
        return Math.min(Math.clamp(fraction, 0.0, 1.0) * duration, Math.max(0.0, duration - 2.0 * EPSILON));
    }

    private boolean checkAutomaticTransitions() {
        if (holdIsolatedEnd) return false;
        if (lockPhase) {
            if (clock.isPhaseEnded()) {
                if (loopIsolatedPhase) {
                    clock.rewindPhase();
                    evaluateCurrentTick(0.0);
                    return true;
                }
                enterTrailingOrComplete();
            }
            return false;
        }
        List<SkillDefinition.TransitionSpec> transitions = currentPhase.transitions();
        int n = transitions.size();
        double pTime = clock.phaseTime();
        for (int i = 0; i < n; i++) {
            SkillDefinition.TransitionSpec tr = transitions.get(i);
            if (tr.trigger() == SkillDefinition.TransitionTrigger.TIME && pTime + 1e-9 >= tr.atSeconds()) {
                performTransition(tr, null);
                return true;
            }
        }
        if (clock.isPhaseEnded()) {
            for (int i = 0; i < n; i++) {
                SkillDefinition.TransitionSpec tr = transitions.get(i);
                if (tr.trigger() == SkillDefinition.TransitionTrigger.COMPLETE) {
                    performTransition(tr, null);
                    return true;
                }
            }
            enterTrailingOrComplete();
        }
        return false;
    }

    private void enterTrailingOrComplete() {
        simulator.stepTrailingOnly(clock.effectTime(), 0.0, currSnapshot);
        if (simulator.hasTrailingActivity()) {
            trailingDrainOnly = true;
        } else {
            state = State.COMPLETED;
        }
    }

    private void performTransition(SkillDefinition.TransitionSpec tr, SignalPayload payload) {
        String fromPhaseId = currentPhase.id();
        String anchorEl = tr.anchorElement();
        Vec3 target = payload == null ? null : payload.targetPoint();
        if (target != null) {
            if (anchorListener != null) {
                anchorListener.onAnchorHandoff(fromPhaseId, tr.targetPhase(), anchorEl, target.x(), target.y(), target.z());
            }
            space.anchorToWorld(target.x(), target.y(), target.z(), payload.worldForward());
        } else if (anchorEl != null && anchorListener != null && simulator.readAnchor(anchorEl, anchorTmp)) {
            anchorListener.onAnchorHandoff(fromPhaseId, tr.targetPhase(), anchorEl,
                    anchorTmp[0], anchorTmp[1], anchorTmp[2]);
        }
        SkillDefinition.PhaseSpec nextPhase = definition.phase(tr.targetPhase());
        if (nextPhase == null) {
            fail(new VdfException("PLAYBACK_UNKNOWN_PHASE", fromPhaseId,
                    "Transition targets unknown phase: " + tr.targetPhase()));
            return;
        }
        currentPhase = nextPhase;
        clock.enterPhase(currentPhase.effectiveDuration(), true);
        evaluateCurrentTick(0.0);
    }

    public SkillDefinition definition() { return definition; }
    public State state() { return state; }
    public VdfException failure() { return failure; }
    public String currentPhaseId() { return currentPhase.id(); }
    public int phaseVisit() { return clock.phaseVisit(); }
    public double effectTime() { return clock.effectTime(); }
    public double phaseTime() { return clock.phaseTime(); }
    public double phaseDuration() { return clock.phaseDuration(); }
    public boolean isPhaseLocked() { return lockPhase; }
    public boolean isTrailingDrain() { return trailingDrainOnly; }
    public int tickCount() { return tickCount; }

    /** Creates an independent substep or interpolation buffer sized for this session's definition. */
    public RenderSnapshot newRenderSnapshot() { return snapshotLayout.create(); }

    public RenderSnapshot currentSnapshot() { return currSnapshot; }
    public RenderSnapshot previousSnapshot() { return prevSnapshot; }
}
