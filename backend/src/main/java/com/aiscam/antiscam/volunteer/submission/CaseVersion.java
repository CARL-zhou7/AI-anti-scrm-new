package com.aiscam.antiscam.volunteer.submission;

import jakarta.persistence.*;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "case_version")
class CaseVersion {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    long topicId;
    int versionNo;
    Long parentId;
    long createdBy;
    @Column(columnDefinition = "text") String privateText;
    @Column(columnDefinition = "int unsigned") Long reportedAmountYuan;
    @Column(columnDefinition = "datetime(3)") Instant createdAt;

    protected CaseVersion() {}

    CaseVersion(CaseTopic topic, CaseVersion parent, CaseInput input, Instant now) {
        topicId = topic.id;
        createdBy = topic.authorId;
        versionNo = parent == null ? 1 : parent.versionNo + 1;
        parentId = topic.currentDraftId;
        privateText = input.text();
        reportedAmountYuan = input.amountSpecified() || parent == null
                ? input.reportedAmountYuan() : parent.reportedAmountYuan;
        createdAt = now;
    }
}
