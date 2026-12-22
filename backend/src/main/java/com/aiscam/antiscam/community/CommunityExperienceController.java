package com.aiscam.antiscam.community;

import com.aiscam.antiscam.common.api.ApiResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/anti.scam/v1/community-experiences")
public class CommunityExperienceController {
    private final CommunityExperienceService experiences;

    public CommunityExperienceController(CommunityExperienceService experiences) {
        this.experiences = experiences;
    }

    @GetMapping
    public ApiResponse<List<CommunityExperienceService.Experience>> catalog(@RequestParam(required = false) String topicId) {
        return ApiResponse.ok(experiences.catalog(topicId == null ? null : CommunityService.parseId(topicId)));
    }

    @GetMapping("/{id}")
    public ApiResponse<CommunityExperienceService.Experience> get(@PathVariable String id) {
        return ApiResponse.ok(experiences.get(CommunityService.parseId(id)));
    }
}
