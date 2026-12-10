package com.aiscam.antiscam.video.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VideoShareRepository extends JpaRepository<VideoShare, Long> {
    Optional<VideoShare> findByTokenHash(byte[] tokenHash);

    List<VideoShare> findByVideoIdAndStatus(long videoId, ShareStatus status);

    List<VideoShare> findByVideoIdAndStatusIn(long videoId, List<ShareStatus> statuses);

    Optional<VideoShare> findByIdAndVideoId(long id, long videoId);
}
