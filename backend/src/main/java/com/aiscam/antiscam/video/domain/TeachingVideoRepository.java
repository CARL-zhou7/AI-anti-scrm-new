package com.aiscam.antiscam.video.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeachingVideoRepository extends JpaRepository<TeachingVideo, Long> {
    Optional<TeachingVideo> findBySessionId(long sessionId);

    /** A video is visible only while it has not been soft-deleted. */
    Optional<TeachingVideo> findByIdAndDeletedAtIsNull(long id);

    Optional<TeachingVideo> findBySessionIdAndDeletedAtIsNull(long sessionId);

    List<TeachingVideo> findBySessionIdIn(List<Long> sessionIds);
}
