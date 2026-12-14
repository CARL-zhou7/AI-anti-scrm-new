package com.aiscam.antiscam.video.web;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.content.page.PageQuery;
import com.aiscam.antiscam.history.service.PersonalActivityService;
import com.aiscam.antiscam.history.service.PersonalActivityService.Page;
import com.aiscam.antiscam.video.service.PersonalAssetLifecycle;
import com.aiscam.antiscam.video.service.PersonalAssetLifecycle.*;
import com.aiscam.antiscam.video.service.PersonalVideoAccess;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/anti.scam/v1")
public class PersonalAssetsController {
    public record Favorite(boolean active) {}

    private final PersonalAssetLifecycle lifecycle;
    private final PersonalActivityService activity;
    private final PersonalVideoAccess videos;

    public PersonalAssetsController(PersonalAssetLifecycle lifecycle, PersonalActivityService activity,
            PersonalVideoAccess videos) {
        this.lifecycle = lifecycle;
        this.activity = activity;
        this.videos = videos;
    }

    @GetMapping("/me/trash")
    public ApiResponse<Page<Trash>> trash(@AuthenticationPrincipal Account account,
            @RequestParam MultiValueMap<String, String> query) {
        PageQuery.validate(query, Set.of("kind", "cursor", "limit"));
        String filter = query.getFirst("kind");
        Kind kind;
        try {
            kind = filter == null ? null : Kind.valueOf(filter);
        } catch (IllegalArgumentException invalid) {
            throw new ApiException(400, "INVALID_REQUEST", "回收站分类无效");
        }
        return ApiResponse.ok(activity.trash(user(account), kind, query.getFirst("cursor"), PageQuery.limit(query)));
    }

    @DeleteMapping("/simulations/{id}")
    public ApiResponse<Trash> deleteSession(@AuthenticationPrincipal Account account, @PathVariable String id) {
        return ApiResponse.ok(lifecycle.delete(user(account), Kind.SESSION, id));
    }

    @DeleteMapping("/videos/{id}")
    public ApiResponse<Trash> deleteVideo(@AuthenticationPrincipal Account account, @PathVariable String id) {
        return ApiResponse.ok(lifecycle.delete(user(account), Kind.VIDEO, id));
    }

    @PostMapping("/simulations/{id}/restore")
    public ApiResponse<Recovered> restoreSession(@AuthenticationPrincipal Account account, @PathVariable String id,
            @RequestBody JsonNode body) {
        return restore(account, Kind.SESSION, id, body);
    }

    @PostMapping("/videos/{id}/restore")
    public ApiResponse<Recovered> restoreVideo(@AuthenticationPrincipal Account account, @PathVariable String id,
            @RequestBody JsonNode body) {
        return restore(account, Kind.VIDEO, id, body);
    }

    private ApiResponse<Recovered> restore(Account account, Kind kind, String id, JsonNode body) {
        if (!body.isObject() || body.size() != 2 || !body.path("deletedAt").isTextual()
                || !body.path("requestKey").isTextual()) {
            throw VideoRequests.invalid("请求体须包含 deletedAt 和 requestKey");
        }
        Instant deletedAt;
        try {
            deletedAt = OffsetDateTime.parse(body.get("deletedAt").asText()).toInstant();
            if (deletedAt.getNano() % 1_000_000 != 0) throw VideoRequests.invalid("删除时间精度最多为毫秒");
        } catch (DateTimeParseException invalid) {
            throw VideoRequests.invalid("删除时间必须带时区");
        }
        return ApiResponse.ok(lifecycle.restore(user(account), kind, id, deletedAt,
                VideoRequests.uuid(body.get("requestKey").asText())));
    }

    @PutMapping("/videos/{id}/favorite")
    public ApiResponse<Favorite> favorite(@AuthenticationPrincipal Account account, @PathVariable String id,
            @RequestBody JsonNode body) {
        JsonNode token = body.get("shareToken");
        if (!body.isObject() || body.size() > (token == null ? 0 : 1)
                || (token != null && (!token.isTextual() || token.asText().length() < 32 || token.asText().length() > 256))) {
            throw VideoRequests.invalid("收藏请求只能包含分享凭据");
        }
        return ApiResponse.ok(new Favorite(videos.favorite(user(account), id, token == null ? null : token.asText())));
    }

    @DeleteMapping("/videos/{id}/favorite")
    public ApiResponse<Favorite> unfavorite(@AuthenticationPrincipal Account account, @PathVariable String id) {
        return ApiResponse.ok(new Favorite(videos.unfavorite(user(account), id)));
    }

    @PostMapping("/videos/{id}/visits")
    public ApiResponse<PersonalVideoAccess.Visit> visitVideo(@AuthenticationPrincipal Account account,
            @PathVariable String id) {
        return ApiResponse.ok(videos.open(user(account), id));
    }

    @GetMapping("/videos/{id}/visits")
    public ApiResponse<PersonalVideoAccess.Visit> viewVideo(@AuthenticationPrincipal Account account,
            @PathVariable String id) {
        return ApiResponse.ok(videos.view(user(account), id));
    }

    @PostMapping("/shared-videos/{token}/visits")
    public ApiResponse<PersonalVideoAccess.Visit> visitShare(@AuthenticationPrincipal Account account,
            @PathVariable String token) {
        return ApiResponse.ok(videos.openShared(user(account), token));
    }

    @GetMapping("/shared-videos/{token}/visits")
    public ApiResponse<PersonalVideoAccess.Visit> viewShare(@AuthenticationPrincipal Account account,
            @PathVariable String token) {
        return ApiResponse.ok(videos.viewShared(user(account), token));
    }

    @GetMapping("/videos/{id}/saved-media")
    public ResponseEntity<Resource> savedMedia(@AuthenticationPrincipal Account account, @PathVariable String id,
            @RequestHeader(value = "Range", required = false) String range) {
        return VideoMedia.response(videos.savedMedia(user(account), id).path(), range);
    }

    private static long user(Account account) { return Long.parseLong(account.id()); }
}
