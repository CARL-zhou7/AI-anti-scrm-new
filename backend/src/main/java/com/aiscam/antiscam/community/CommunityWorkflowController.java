package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.submission.SubmissionAccess;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/anti.scam/v1")
public class CommunityWorkflowController {
    private final SubmissionAccess access;
    private final CommunityWorkflowRepository workflow;
    private final CommunityConfig.ReviewClock clock;
    private final CommunityRepository community;
    private final CommunityService service;
    private final com.aiscam.antiscam.common.web.SignedCursor cursors = new com.aiscam.antiscam.common.web.SignedCursor();
    public CommunityWorkflowController(SubmissionAccess access, CommunityWorkflowRepository workflow,
            CommunityConfig.ReviewClock clock, CommunityRepository community, CommunityService service) {
        this.access = access; this.workflow = workflow; this.clock = clock;
        this.community = community; this.service = service;
    }
    public record NoticePage(List<CommunityWorkflowRepository.Notice> items, String nextBefore) {}
    public record Page<T>(List<T> items, String nextCursor) {}

    @GetMapping("/community/notices")
    @Transactional(readOnly = true)
    public ApiResponse<NoticePage> notices(@AuthenticationPrincipal Account account, @RequestParam(required=false) String before) {
        long userId = access.account(account, false, true);
        var rows = workflow.notices(userId, before == null ? Long.MAX_VALUE : CommunityService.parseId(before));
        return ApiResponse.ok(new NoticePage(rows, rows.size() == 30 ? rows.getLast().noticeId() : null));
    }

    @PutMapping("/community/notices/{id}/read")
    @Transactional
    public ApiResponse<Void> read(@AuthenticationPrincipal Account account, @PathVariable String id) {
        long userId = access.account(account, true, true);
        if (!workflow.readNotice(userId, CommunityService.parseId(id), clock.now())) throw ApiException.notFound();
        return ApiResponse.ok(null);
    }

    @GetMapping("/cases/{id}/branches")
    @Transactional(readOnly = true)
    public ApiResponse<Page<CommunityWorkflowRepository.Branch>> branches(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        access.account(account, false, true);
        long topic = CommunityService.parseId(id);
        visible(topic);
        String scope = "COMMUNITY_BRANCHES|" + id;
        var rows = workflow.branches(topic, after(account, scope, cursor), pageSize(limit) + 1);
        return ApiResponse.ok(page(account, scope, rows, limit, CommunityWorkflowRepository.Branch::branchId));
    }

    @GetMapping("/branches/{id}/revisions")
    @Transactional(readOnly = true)
    public ApiResponse<Page<CommunityWorkflowRepository.Revision>> revisions(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        access.account(account, false, true);
        long branchId = CommunityService.parseId(id);
        var branch = workflow.branch(branchId);
        if (branch == null) throw ApiException.notFound();
        visible(CommunityService.parseId(branch.topicId()));
        String scope = "COMMUNITY_REVISIONS|" + id;
        var rows = workflow.revisions(branchId, after(account, scope, cursor), pageSize(limit) + 1);
        return ApiResponse.ok(page(account, scope, rows, limit, CommunityWorkflowRepository.Revision::revisionId));
    }

    @GetMapping("/community/revisions/{id}")
    @Transactional(readOnly = true)
    public ApiResponse<CommunityWorkflowRepository.Revision> revision(@AuthenticationPrincipal Account account, @PathVariable String id) {
        access.account(account, false, true);
        var row = workflow.revision(CommunityService.parseId(id));
        if (row == null) throw ApiException.notFound();
        visible(CommunityService.parseId(row.topicId()));
        return ApiResponse.ok(row);
    }

    @GetMapping("/contributions/{id}")
    public ApiResponse<CommunityViews.ContributionDetailView> contribution(@AuthenticationPrincipal Account account, @PathVariable String id) {
        return ApiResponse.ok(service.contribution(account, id));
    }

    @GetMapping("/contributions/{id}/comments")
    public ApiResponse<CommunityViews.CommentPage> comments(@AuthenticationPrincipal Account account, @PathVariable String id,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        var proposal = service.contribution(account,id);
        return ApiResponse.ok(service.comments(account, proposal.topicId(), cursor, limit, CommunityService.parseId(id)));
    }

    @PostMapping("/contributions/{id}/comments")
    public ApiResponse<CommunityViews.CommentView> comment(@AuthenticationPrincipal Account account, @PathVariable String id,
            @RequestBody com.fasterxml.jackson.databind.JsonNode body) {
        var proposal = service.contribution(account,id);
        if (!"SUCCEEDED".equals(proposal.status())) throw new ApiException(409,"STATE_CONFLICT","提议审核后开放讨论");
        return ApiResponse.ok(service.addComment(account, proposal.topicId(), body, CommunityService.parseId(id)));
    }

    private void visible(long topic) {
        community.admittedByTopic(topic).orElseThrow(ApiException::notFound);
    }

    private Long after(Account account, String scope, String cursor) {
        return cursor == null ? null : CommunityService.parseId(
                cursors.decode(scope, account.id(), cursor).orElseThrow(ApiException::invalidCursor));
    }

    private static int pageSize(int limit) {
        if (limit < 1 || limit > 100) throw new ApiException(400, "INVALID_REQUEST", "分页大小必须在 1 到 100 之间");
        return limit;
    }

    private <T> Page<T> page(Account account, String scope, List<T> rows, int limit, java.util.function.Function<T,String> key) {
        return new Page<>(rows.stream().limit(limit).toList(), rows.size() > limit
                ? cursors.encode(scope, account.id(), key.apply(rows.get(limit - 1))) : null);
    }
}
