package ec.yawar.analytics.interfaces.rest;

import ec.yawar.analytics.application.model.TrainingRequests;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.TrainingRun;
import java.net.URI;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** The trainings of the forecast model, as docs/openapi/ms-analytics.yaml describes them. The roles are in the security configuration. */
@RestController
@RequestMapping("/api/v1/analytics/models")
class ModelsController {

    static final String RUNS = "/api/v1/analytics/models/runs/";
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{8,64}");

    private final TrainingRequests requests;

    ModelsController(TrainingRequests requests) {
        this.requests = requests;
    }

    /** Accepts a training and answers at once: it runs in the background, one at a time. */
    @PostMapping("/train")
    ResponseEntity<TrainingRun> train(@RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody JsonNode body) {
        if (key == null || key.isBlank()) {
            throw new IdempotencyKeyException(IdempotencyKeyException.Reason.REQUIRED);
        }
        if (!KEY.matcher(key).matches()) {
            throw new IdempotencyKeyException(IdempotencyKeyException.Reason.INVALID);
        }
        Parameters parameters = new Parameters();
        Dataset dataset = parameters.dataset(body, "dataset");
        parameters.check();
        TrainingRun run = requests.request(key, dataset);
        return ResponseEntity.accepted().location(URI.create(RUNS + run.id())).body(run);
    }

    @GetMapping("/runs/{id}")
    TrainingRun run(@PathVariable String id) {
        Parameters parameters = new Parameters();
        UUID runId = parameters.uuid("id", id);
        parameters.check();
        return requests.find(runId).orElseThrow(TrainingRunNotFoundException::new);
    }
}
