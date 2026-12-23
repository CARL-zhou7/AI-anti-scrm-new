package com.aiscam.antiscam.community;

import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.simulation.domain.SimulationMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/anti.scam/v1/admin/scenarios/community")
public class AdminCommunityExperienceController {
    private final CommunityExperienceService experiences;

    public AdminCommunityExperienceController(CommunityExperienceService experiences) {
        this.experiences = experiences;
    }

    @GetMapping
    public ApiResponse<List<CommunityExperienceService.ManagedExperience>> list() {
        return ApiResponse.ok(experiences.managedCatalog());
    }

    public record ModeUpdate(@NotNull Boolean enabled) {}

    @PutMapping("/{branchId}/modes/{mode}")
    public ApiResponse<CommunityExperienceService.ManagedExperience> update(@PathVariable String branchId,
            @PathVariable SimulationMode mode, @Valid @RequestBody ModeUpdate update) {
        return ApiResponse.ok(experiences.setMode(CommunityService.parseId(branchId), mode, update.enabled()));
    }
}
