package dev.runrender.engine.rules;

import dev.runrender.engine.model.StatusReactionSpec;
import dev.runrender.engine.model.StatusSpec;

import java.util.List;

/**
 * Pure deterministic evaluator matching an incoming {@link StatusSpec.Entry} against existing active statuses.
 * Enforces priority ordering, lexicographical tie-breaks, and re-entry / ICD gating.
 */
public final class StatusReactionResolver {
    @FunctionalInterface
    public interface GateCheck {
        boolean allow(String reactionId, int icdTicks);
    }

    public record ReactionMatch(
            StatusReactionSpec reaction,
            String existingStatusId,
            long existingVfxId,
            boolean consumesExisting,
            boolean consumesIncoming
    ) {}

    private StatusReactionResolver() {}

    public static ReactionMatch selectBestMatch(
            List<StatusReactionSpec> catalog,
            List<StatusTracker.StatusSnapshot> existingStatuses,
            StatusSpec.Entry incoming,
            GateCheck gate
    ) {
        if (catalog == null || catalog.isEmpty() || existingStatuses == null || existingStatuses.isEmpty() || incoming == null) {
            return null;
        }
        ReactionMatch best = null;
        for (int i = 0; i < catalog.size(); i++) {
            StatusReactionSpec spec = catalog.get(i);
            if (!spec.enabled()) continue;
            if (gate != null && !gate.allow(spec.id(), spec.icdTicks())) continue;

            StatusTracker.StatusSnapshot matchedExisting = findMatchingExisting(spec, existingStatuses, incoming);
            if (matchedExisting == null) continue;

            boolean consumesExisting = spec.consume() == StatusReactionSpec.ConsumeMode.EXISTING
                    || spec.consume() == StatusReactionSpec.ConsumeMode.BOTH;
            boolean consumesIncoming = spec.consume() == StatusReactionSpec.ConsumeMode.INCOMING
                    || spec.consume() == StatusReactionSpec.ConsumeMode.BOTH;

            if (best == null || isHigherPrecedence(spec, best.reaction())) {
                best = new ReactionMatch(
                        spec,
                        matchedExisting.id(),
                        matchedExisting.vfxInstanceId(),
                        consumesExisting,
                        consumesIncoming);
            }
        }
        return best;
    }

    private static StatusTracker.StatusSnapshot findMatchingExisting(
            StatusReactionSpec spec,
            List<StatusTracker.StatusSnapshot> existingStatuses,
            StatusSpec.Entry incoming
    ) {
        // Forward order: existing matches spec.existing AND incoming matches spec.incoming
        if (spec.incoming().matches(incoming.id(), incoming.tags(), 1)) {
            for (int j = 0; j < existingStatuses.size(); j++) {
                StatusTracker.StatusSnapshot snap = existingStatuses.get(j);
                if (snap.id().equals(incoming.id())) continue;
                if (spec.existing().matches(snap.id(), snap.tags(), snap.stacks())) {
                    return snap;
                }
            }
        }
        // Reverse order (only when unordered): existing matches spec.incoming (with spec.existing.minStacks!) AND incoming matches spec.existing identity
        if (!spec.ordered() && spec.existing().matchesIdentity(incoming.id(), incoming.tags())) {
            int requiredStacks = spec.existing().minStacks();
            for (int j = 0; j < existingStatuses.size(); j++) {
                StatusTracker.StatusSnapshot snap = existingStatuses.get(j);
                if (snap.id().equals(incoming.id())) continue;
                if (spec.incoming().matches(snap.id(), snap.tags(), snap.stacks()) && snap.stacks() >= requiredStacks) {
                    return snap;
                }
            }
        }
        return null;
    }

    private static boolean isHigherPrecedence(StatusReactionSpec candidate, StatusReactionSpec current) {
        if (candidate.priority() != current.priority()) {
            return candidate.priority() > current.priority();
        }
        return candidate.id().compareTo(current.id()) < 0;
    }
}
