package com.aiscam.antiscam.simulation.web;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.content.domain.FraudScenarioRepository;
import com.aiscam.antiscam.content.domain.ScammerProfileRepository;
import com.aiscam.antiscam.content.domain.VictimProfileRepository;
import com.aiscam.antiscam.content.web.dto.*;
import com.aiscam.antiscam.simulation.service.ReverseEducation;
import java.util.Comparator;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReverseCatalogController {
    private final FraudScenarioRepository scenarios;
    private final ScammerProfileRepository scammers;
    private final VictimProfileRepository victims;

    public ReverseCatalogController(FraudScenarioRepository scenarios, ScammerProfileRepository scammers,
            VictimProfileRepository victims) {
        this.scenarios = scenarios;
        this.scammers = scammers;
        this.victims = victims;
    }

    public record Catalog(List<ScenarioView> scenarios, List<ReverseEducation.Portrait> scammers,
            List<VictimView> victims) {}

    @GetMapping("/anti.scam/v1/simulations/reverse/catalog")
    @Transactional(readOnly = true)
    public ResponseEntity<ApiResponse<Catalog>> catalog(Authentication auth) {
        if (((Account) auth.getPrincipal()).role() != UserRole.USER) throw ApiException.notFound();
        var sceneList = scenarios.findByDeletedAtIsNullAndReverseEnabledTrueOrderByIdAsc().stream()
                .map(s -> ReverseEducation.scenario(s.getId().toString(), s.getScenarioCode())).toList();
        var scammerList = scammers.findByEnabled((byte) 1).stream().sorted(Comparator.comparing(p -> p.getId()))
                .map(ScammerView::from).map(ReverseEducation::publicPortrait).toList();
        var victimList = victims.findByEnabled((byte) 1).stream().sorted(Comparator.comparing(p -> p.getId()))
                .map(VictimView::from).map(ReverseEducation::portrait).toList();
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(ApiResponse.ok(new Catalog(sceneList, scammerList, victimList)));
    }
}
