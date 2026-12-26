package fr.shom.ping.controller;

import fr.shom.ping.model.dto.BulletinItemSummaryDto;
import fr.shom.ping.model.dto.BulletinPeriodsSummaryDto;
import fr.shom.ping.service.BulletinPdfService;
import fr.shom.ping.service.BulletinPdfService.RenderedBulletinFile;
import fr.shom.ping.service.BulletinService;
import io.github.resilience4j.ratelimiter.annotation.RateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// PISAC: controlador publico de solo lectura para Boletines Mensuales y Anuales (/api/bulletins)
@RestController
@RequestMapping("/api/bulletins")
@RequiredArgsConstructor
@Tag(name = "Bulletins", description = "Public Monthly and Annual Bulletins API")
public class BulletinController {

    private final BulletinService bulletinService;
    private final BulletinPdfService bulletinPdfService;

    @GetMapping("/periods")
    @Operation(summary = "List available monthly and annual bulletin periods with publication counts", tags = "Bulletins")
    public BulletinPeriodsSummaryDto getAvailablePeriods(
        @RequestParam(required = false) UUID serieId
    ) {
        return bulletinService.getAvailablePeriods(serieId);
    }

    @GetMapping("/items")
    @Operation(summary = "Get paginated published and cancelled warnings/notices for a bulletin period", tags = "Bulletins")
    public Page<BulletinItemSummaryDto> getBulletinItems(
        @RequestParam int year,
        @RequestParam(required = false) Integer month,
        @RequestParam(required = false) UUID serieId,
        @RequestParam(required = false) String status,
        Pageable pageable
    ) {
        return bulletinService.getBulletinItems(year, month, serieId, status, pageable);
    }

    @GetMapping(value = "/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @RateLimiter(name = "rateLimiterBulletinPdfAPI")
    @Operation(summary = "Download compiled monthly or annual bulletin PDF with cover page and 1/4 maps", tags = "Bulletins")
    public void downloadBulletinPdf(
        @RequestParam int year,
        @RequestParam(required = false) Integer month,
        @RequestParam(required = false) UUID serieId,
        @RequestParam(defaultValue = "es") String lang,
        HttpServletResponse response
    ) throws IOException {
        final RenderedBulletinFile rendered = bulletinPdfService.getOrRenderBulletinPdf(year, month, serieId, lang);
        response.setContentType(MediaType.APPLICATION_PDF_VALUE);
        response.setContentLengthLong(Files.size(rendered.pdfPath()));
        response.setHeader("Content-Disposition", "attachment; filename=\"" + rendered.downloadFilename() + "\"");
        response.setHeader("filename", rendered.downloadFilename());
        Files.copy(rendered.pdfPath(), response.getOutputStream());
    }
}
