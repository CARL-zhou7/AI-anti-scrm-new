package com.aiscam.antiscam.history.web;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.history.service.PersonalActivityService;
import com.aiscam.antiscam.history.web.dto.HistoryViews.HistoryDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
public class HistoryVisitController {
    private final PersonalActivityService activity;
    public HistoryVisitController(PersonalActivityService activity) { this.activity = activity; }

    @PostMapping("/anti.scam/v1/history/{id}/visits")
    public ApiResponse<HistoryDetail> visit(@AuthenticationPrincipal Account account, @PathVariable String id) {
        return ApiResponse.ok(activity.openWatch(Long.parseLong(account.id()), id));
    }
}
