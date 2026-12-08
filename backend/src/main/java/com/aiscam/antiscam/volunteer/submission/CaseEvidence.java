package com.aiscam.antiscam.volunteer.submission;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "case_evidence")
class CaseEvidence {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    long versionId;
    long ownerId;
    String sourceType;
    @Column(columnDefinition = "text") String locator;
    @Column(columnDefinition = "text") String privateQuote;
    String status;
    @Column(columnDefinition = "datetime(3)") Instant createdAt;

    protected CaseEvidence() {}

    CaseEvidence(CaseVersion version, CaseInput.Source source) {
        versionId = version.id;
        ownerId = version.createdBy;
        sourceType = source.type();
        locator = source.locator();
        privateQuote = source.quote();
        status = "ACTIVE";
        createdAt = version.createdAt;
    }
}
