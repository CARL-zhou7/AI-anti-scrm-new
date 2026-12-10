package com.aiscam.antiscam.video.web;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.content.page.PageQuery;
import com.aiscam.antiscam.video.service.VideoService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

/** Owner-only video endpoints. Anonymous access goes through {@link SharedVideoController} and its token. */
@RestController
@RequestMapping("/anti.scam/v1")
public class VideoController {
    private final VideoService service;
    private final ObjectMapper objectMapper;

    public VideoController(VideoService service, ObjectMapper objectMapper) {
        this.service = service;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/simulations/{id}/videos")
    public ResponseEntity<ApiResponse<VideoViews.Video>> generate(@PathVariable String id,
            @RequestBody(required = false) String body, @RequestParam MultiValueMap<String, String> query,
            Authentication auth) {
        PageQuery.validate(query, Set.of());
        String requestKey = VideoRequests.requestKey(body, objectMapper);
        VideoService.VideoResult result = service.generate(userId(auth), id, requestKey);
        return ResponseEntity.status(result.httpStatus()).header("Cache-Control", "no-store")
                .body(ApiResponse.ok(result.video()));
    }

    @GetMapping("/videos/{id}")
    public ResponseEntity<ApiResponse<VideoViews.Video>> view(@PathVariable String id,
            @RequestParam MultiValueMap<String, String> query, Authentication auth) {
        PageQuery.validate(query, Set.of());
        return noStore(ResponseEntity.ok(), ApiResponse.ok(service.view(userId(auth), id)));
    }

    @GetMapping("/videos/{id}/media")
    public ResponseEntity<Resource> media(@PathVariable String id,
            @RequestHeader(value = "Range", required = false) String range, Authentication auth) {
        VideoService.MediaFile media = service.ownerMedia(userId(auth), id);
        return VideoMedia.response(media.path(), range);
    }

    @PostMapping("/videos/{id}/retry")
    public ResponseEntity<ApiResponse<VideoViews.Video>> retry(@PathVariable String id,
            @RequestBody(required = false) String body, @RequestParam MultiValueMap<String, String> query,
            Authentication auth) {
        PageQuery.validate(query, Set.of());
        if (body != null && !body.isBlank()) throw VideoRequests.invalid("重试请求不需要请求体");
        VideoService.VideoResult result = service.retry(userId(auth), id);
        return ResponseEntity.status(result.httpStatus()).header("Cache-Control", "no-store")
                .body(ApiResponse.ok(result.video()));
    }

    @PostMapping("/videos/{id}/upgrade-layout")
    public ResponseEntity<ApiResponse<VideoViews.Video>> upgradeLayout(@PathVariable String id,
            @RequestParam MultiValueMap<String, String> query, Authentication auth) {
        PageQuery.validate(query, Set.of());
        VideoService.VideoResult result = service.upgradeLayout(userId(auth), id);
        return noStore(ResponseEntity.status(result.httpStatus()), ApiResponse.ok(result.video()));
    }

    @PostMapping("/videos/{id}/shares")
    public ResponseEntity<ApiResponse<Object>> share(@PathVariable String id,
            @RequestBody(required = false) String body, @RequestParam MultiValueMap<String, String> query,
            Authentication auth) {
        PageQuery.validate(query, Set.of());
        String requestKey = VideoRequests.requestKey(body, objectMapper);
        VideoService.ShareResult result = service.share(userId(auth), id, requestKey);
        return ResponseEntity.status(result.httpStatus()).header("Cache-Control", "no-store")
                .body(ApiResponse.ok(result.payload()));
    }

    @DeleteMapping("/videos/{id}/shares/{shareId}")
    public ResponseEntity<ApiResponse<VideoViews.Ok>> revokeShare(@PathVariable String id,
            @PathVariable String shareId, @RequestParam MultiValueMap<String, String> query, Authentication auth) {
        PageQuery.validate(query, Set.of());
        boolean applied = service.revokeShare(userId(auth), id, shareId);
        return noStore(ResponseEntity.ok(), ApiResponse.ok(new VideoViews.Ok(applied)));
    }

    @DeleteMapping("/videos/{id}")
    public ResponseEntity<ApiResponse<VideoViews.Ok>> delete(@PathVariable String id,
            @RequestParam MultiValueMap<String, String> query, Authentication auth) {
        PageQuery.validate(query, Set.of());
        boolean applied = service.delete(userId(auth), id);
        return noStore(ResponseEntity.ok(), ApiResponse.ok(new VideoViews.Ok(applied)));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(ResponseEntity.BodyBuilder builder, ApiResponse<T> body) {
        return builder.header("Cache-Control", "no-store").body(body);
    }

    private static long userId(Authentication auth) {
        return Long.parseLong(((Account) auth.getPrincipal()).id());
    }
}
