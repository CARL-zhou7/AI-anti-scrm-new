package com.aiscam.antiscam.volunteer.submission;

/**
 * Read-only bridge from the private submission module to an admitted community version.
 *
 * <p>Module 1's own detail view stays private. When the caller is not the author, {@link SubmissionService}
 * asks the community module through this port whether the requested version is the frozen, admitted version
 * that a volunteer may read. Implemented by the community module so the dependency points one way only.</p>
 */
public interface CommunityCaseReadPort {
    /** @return the redacted community view, or {@code null} when the version is not admitted. */
    SubmissionService.Detail read(long viewerId, long topicId, String versionId);
}
