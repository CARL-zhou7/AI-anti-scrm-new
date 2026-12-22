-- A legacy review could still publish after the branch migration if it was already open.
-- Carry the visible, accepted publication into the empty main branch using the existing decision.
INSERT INTO community_revision(branch_id, parent_revision_id, base_revision_id, review_id, text, summary, modes_json, created_at)
SELECT b.id, NULL, NULL, r.id, ctx.candidate_text, '历史已采纳版本', JSON_ARRAY(), pub.published_at
FROM community_case_publication pub
JOIN community_case c ON c.source_version_id=pub.case_version_id AND c.status='VISIBLE'
JOIN community_branch b ON b.main_topic_id=c.topic_id AND b.status='DRAFT' AND b.head_revision_id IS NULL
JOIN review_item r ON r.id=pub.review_id AND r.case_version_id=pub.case_version_id AND r.kind='FACT'
    AND r.scope='CASE' AND r.status='PASSED'
JOIN review_decision d ON d.review_id=r.id AND d.decision='PASS'
JOIN material_proposal p ON p.id=r.proposal_id AND p.status='ACCEPTED'
JOIN community_review_context ctx ON ctx.review_id=r.id AND ctx.publication_status='PUBLISHED'
LEFT JOIN community_review_binding w ON w.review_id=r.id
LEFT JOIN community_revision existing ON existing.review_id=r.id
WHERE ctx.candidate_text IS NOT NULL AND w.review_id IS NULL AND existing.id IS NULL;

INSERT INTO community_review_binding(review_id, action, branch_id, base_text, application_status, result_revision_id)
SELECT r.review_id, 'AMEND', b.id, c.redacted_text, 'APPLIED', r.id
FROM community_case_publication pub
JOIN community_case c ON c.source_version_id=pub.case_version_id AND c.status='VISIBLE'
JOIN community_branch b ON b.main_topic_id=c.topic_id AND b.status='DRAFT' AND b.head_revision_id IS NULL
JOIN community_revision r ON r.branch_id=b.id AND r.review_id=pub.review_id
JOIN review_item item ON item.id=r.review_id AND item.case_version_id=pub.case_version_id AND item.kind='FACT'
    AND item.scope='CASE' AND item.status='PASSED'
JOIN review_decision d ON d.review_id=item.id AND d.decision='PASS'
JOIN material_proposal p ON p.id=item.proposal_id AND p.status='ACCEPTED'
JOIN community_review_context ctx ON ctx.review_id=item.id AND ctx.publication_status='PUBLISHED'
LEFT JOIN community_review_binding w ON w.review_id=pub.review_id
WHERE ctx.candidate_text IS NOT NULL AND w.review_id IS NULL;

UPDATE community_branch b
JOIN community_case c ON c.topic_id=b.main_topic_id AND c.status='VISIBLE'
JOIN community_case_publication pub ON pub.case_version_id=c.source_version_id
JOIN community_review_binding w ON w.review_id=pub.review_id AND w.branch_id=b.id AND w.application_status='APPLIED'
JOIN community_revision r ON r.id=w.result_revision_id AND r.branch_id=b.id AND r.review_id=pub.review_id
SET b.head_revision_id=r.id, b.status='ACTIVE'
WHERE b.status='DRAFT' AND b.head_revision_id IS NULL;
