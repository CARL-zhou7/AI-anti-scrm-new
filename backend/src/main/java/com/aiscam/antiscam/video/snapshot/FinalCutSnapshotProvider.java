package com.aiscam.antiscam.video.snapshot;

import com.aiscam.antiscam.simulation.domain.SimulationSession;
import com.aiscam.antiscam.video.domain.VideoKind;
import java.util.function.BooleanSupplier;

/**
 * Adapter seam between a module's final data and the video pipeline.
 *
 * <p>WATCH implements it today from the finalized session. When REVERSE is built it adds one more implementation that
 * supplies its own finalized lines/audio; the summary page, storage, permissions, jobs and sharing stay unchanged.
 */
public interface FinalCutSnapshotProvider {
    /** Stable module id written into the snapshot, for example {@code WATCH}. */
    String mode();

    /** Whether this provider owns the given session. The first supporting provider wins. */
    boolean supports(SimulationSession session);

    /** Builds the sanitized snapshot. Must be deterministic and must exclude internal notes/scores. */
    FinalCutSnapshot snapshot(SimulationSession session, VideoKind kind);

    /** Supplies presentation metadata for an existing verified cut, without changing its dialogue. */
    default FinalCutSnapshot forLayoutUpgrade(FinalCutSnapshot original) {
        throw new com.aiscam.antiscam.video.VideoException("LAYOUT_UPGRADE_UNSUPPORTED");
    }

    /** Produces real audio per snapshot line (synthesized now or resolved from stored references). */
    FinalCutDraft materialize(FinalCutSnapshot snapshot);

    default FinalCutDraft materialize(FinalCutSnapshot snapshot, BooleanSupplier leaseValid) {
        return materialize(snapshot);
    }

    /** Re-verifies a stored snapshot against the module's finalized data before a share check can pass. */
    boolean verify(FinalCutSnapshot snapshot);
}
