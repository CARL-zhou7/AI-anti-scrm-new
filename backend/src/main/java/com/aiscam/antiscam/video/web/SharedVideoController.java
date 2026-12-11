package com.aiscam.antiscam.video.web;

import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.video.service.VideoService;
import java.util.Set;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

/**
 * Anonymous link endpoints. The token is the only capability: it authorizes one sanitized final cut of one video
 * revision and nothing else, and every read (page or byte range) rechecks it against the live share state.
 */
@RestController
@RequestMapping("/anti.scam/v1/shared-videos")
public class SharedVideoController {
    private final VideoService service;

    public SharedVideoController(VideoService service) {
        this.service = service;
    }

    @GetMapping("/{token}")
    public ResponseEntity<ApiResponse<VideoViews.PublicVideo>> view(@PathVariable String token,
            @RequestParam MultiValueMap<String, String> query) {
        PageQuerySupport.reject(query);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.ok(service.publicView(token)));
    }

    @GetMapping("/{token}/media")
    public ResponseEntity<Resource> media(@PathVariable String token, @RequestParam MultiValueMap<String, String> query,
            @RequestHeader(value = "Range", required = false) String range) {
        PageQuerySupport.reject(query);
        VideoService.MediaFile media = service.publicMedia(token);
        return VideoMedia.response(media.path(), range);
    }

    private static final class PageQuerySupport {
        private PageQuerySupport() {}

        static void reject(MultiValueMap<String, String> query) {
            if (!query.isEmpty()) throw new com.aiscam.antiscam.common.error.ApiException(422, "VALIDATION_FAILED",
                    "不支持此查询参数");
        }
    }
}
