package ec.yawar.campaigns.interfaces.rest;

import ec.yawar.campaigns.application.CampaignService;
import ec.yawar.campaigns.application.CampaignService.EditCampaign;
import ec.yawar.campaigns.application.CampaignService.NewCampaign;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CampaignStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The campaigns, as docs/openapi/ms-campaigns.yaml describes them. Who may call each operation is decided in the
 * security configuration; no answer holds a donor.
 */
@RestController
@RequestMapping("/api/v1/campaigns")
class CampaignController {

    /**
     * Who reads the donors in the ledger of ms-traceability. A total between 1 and 4 next to that ledger could point
     * at one person, so they do not get it, whatever other role they have.
     */
    private static final Set<String> READ_THE_LEDGER = Set.of("ROLE_administrator", "ROLE_auditor");
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{8,64}");

    private final CampaignService campaigns;

    CampaignController(CampaignService campaigns) {
        this.campaigns = campaigns;
    }

    @PostMapping
    ResponseEntity<CampaignResponse> create(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateCampaignRequest request, Authentication caller) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw ProblemExceptionHandler.idempotencyKeyRequired();
        }
        if (!IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw ProblemExceptionHandler.idempotencyKeyInvalid();
        }
        Campaign campaign = campaigns.create(idempotencyKey, new NewCampaign(request.bloodType(), request.pointId(),
                request.templateId(),
                request.durationDays() == null ? Campaign.DEFAULT_DURATION_DAYS : request.durationDays()));
        return ResponseEntity.created(URI.create("/api/v1/campaigns/" + campaign.id()))
                .eTag(etag(campaign)).body(CampaignResponse.of(campaign, exactTotals(caller)));
    }

    @GetMapping
    CampaignPageResponse list(@RequestParam(required = false) CampaignStatus status,
                              @RequestParam(required = false) BloodType bloodType,
                              @RequestParam(required = false) UUID pointId,
                              @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
                              @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size,
                              Authentication caller) {
        return CampaignPageResponse.of(campaigns.list(new CampaignStore.Filter(status, bloodType, pointId), page, size),
                page, size, exactTotals(caller));
    }

    @GetMapping("/templates")
    TemplateListResponse templates() {
        return new TemplateListResponse(campaigns.templates());
    }

    @GetMapping("/{id}")
    ResponseEntity<CampaignResponse> get(@PathVariable UUID id, Authentication caller) {
        return one(campaigns.get(id), caller);
    }

    /** Totals only; between 1 and 4, only for who does not read the ledger. */
    @GetMapping("/{id}/results")
    CampaignResultsResponse results(@PathVariable UUID id, Authentication caller) {
        return CampaignResultsResponse.of(campaigns.results(id), exactTotals(caller));
    }

    /** False for a caller who must not learn a number between 1 and 4: the strictest of their roles decides. */
    private static boolean exactTotals(Authentication caller) {
        return caller.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .noneMatch(READ_THE_LEDGER::contains);
    }

    /** The ETag of this API: the strong single form {@code "<version>"} and nothing else. */
    private static String etag(Campaign campaign) {
        return "\"" + campaign.version() + "\"";
    }

    @PutMapping("/{id}")
    ResponseEntity<CampaignResponse> edit(@PathVariable UUID id,
                                          @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                          @Valid @RequestBody UpdateCampaignRequest request,
                                          Authentication caller) {
        return one(campaigns.edit(id, IfMatch.required(ifMatch), new EditCampaign(request.bloodType(),
                request.pointId(), request.templateId(), request.durationDays())), caller);
    }

    /** 202: the number arrives later; the campaign is read again to see it. */
    @PostMapping("/{id}/audience")
    ResponseEntity<CampaignResponse> recount(@PathVariable UUID id, Authentication caller) {
        return accepted(campaigns.recount(id), caller);
    }

    /** 202: the campaign is ACTIVE now and the invitations go out in the background. */
    @PostMapping("/{id}/launch")
    ResponseEntity<CampaignResponse> launch(@PathVariable UUID id,
                                            @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                            Authentication caller) {
        return accepted(campaigns.launch(id, IfMatch.required(ifMatch)), caller);
    }

    @PostMapping("/{id}/cancel")
    ResponseEntity<CampaignResponse> cancel(@PathVariable UUID id,
                                            @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                            Authentication caller) {
        return one(campaigns.cancel(id, IfMatch.required(ifMatch)), caller);
    }

    @PostMapping("/{id}/close")
    ResponseEntity<CampaignResponse> close(@PathVariable UUID id,
                                           @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                           Authentication caller) {
        return one(campaigns.close(id, IfMatch.required(ifMatch)), caller);
    }

    private static ResponseEntity<CampaignResponse> one(Campaign campaign, Authentication caller) {
        return ResponseEntity.ok().eTag(etag(campaign)).body(CampaignResponse.of(campaign, exactTotals(caller)));
    }

    private static ResponseEntity<CampaignResponse> accepted(Campaign campaign, Authentication caller) {
        return ResponseEntity.accepted().eTag(etag(campaign))
                .body(CampaignResponse.of(campaign, exactTotals(caller)));
    }
}
