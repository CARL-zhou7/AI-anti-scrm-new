package com.aiscam.antiscam.volunteer.submission;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "case_topic")
class CaseTopic {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    long authorId;
    String category;
    String status;
    Long currentDraftId;
    int followupCount;
    @Version int rowVersion;
    @Column(columnDefinition = "datetime(3)") Instant createdAt;
    @Column(columnDefinition = "datetime(3)") Instant updatedAt;

    protected CaseTopic() {}

    CaseTopic(long author, String category, Instant now) {
        authorId = author;
        this.category = category;
        status = "PRIVATE";
        createdAt = updatedAt = now;
    }
}
