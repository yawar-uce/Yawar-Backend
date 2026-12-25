package ec.yawar.analytics.interfaces.rest;

import ec.yawar.analytics.application.report.Report;
import ec.yawar.analytics.application.report.ReportService;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.report.ReportFormat;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The reports, as docs/openapi/ms-analytics.yaml describes them. The roles are in the security configuration. */
@RestController
@RequestMapping("/api/v1/analytics")
class ReportsController {

    private final ReportService reports;

    ReportsController(ReportService reports) {
        this.reports = reports;
    }

    @GetMapping("/reports")
    ResponseEntity<byte[]> report(@RequestParam(required = false) String format,
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String dataset) {
        Parameters parameters = new Parameters();
        String type = parameters.oneOf("format", parameters.required("format", format), List.of("csv", "pdf"));
        LocalDate first = parameters.date("from", parameters.required("from", from));
        LocalDate last = parameters.date("to", parameters.required("to", to));
        Dataset chosen = parameters.dataset(dataset);
        parameters.check();
        Report report = reports.report("pdf".equals(type) ? ReportFormat.PDF : ReportFormat.CSV, chosen, first, last);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(report.contentType()))
                .header("Content-Disposition",
                        ContentDisposition.attachment().filename(report.fileName()).build().toString())
                .cacheControl(CacheControl.noStore())
                .body(report.content());
    }
}
