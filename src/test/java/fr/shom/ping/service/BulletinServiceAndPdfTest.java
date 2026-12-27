package fr.shom.ping.service;

import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor;
import com.querydsl.core.types.Predicate;
import com.sun.net.httpserver.HttpServer;
import fr.shom.ping.PingApiTranslationsRegistry;
import fr.shom.ping.controller.BulletinController;
import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.ForbiddenException;
import fr.shom.ping.model.Feature;
import fr.shom.ping.model.FeaturePart;
import fr.shom.ping.model.GeneralArea;
import fr.shom.ping.model.LocalizedText;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.SubArea;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.dto.BulletinItemSummaryDto;
import fr.shom.ping.model.dto.BulletinPeriodsSummaryDto;
import fr.shom.ping.model.enums.SerieType;
import fr.shom.ping.model.enums.WarningHazardTypeDetails;
import fr.shom.ping.model.enums.WarningHazardTypeGeneral;
import fr.shom.ping.model.enums.WarningStatus;
import fr.shom.ping.properties.CartographyProperties;
import fr.shom.ping.properties.PingProperties;
import fr.shom.ping.repository.SerieRepository;
import fr.shom.ping.repository.WarningHazardTypeGeneralRepository;
import fr.shom.ping.repository.WarningRepository;
import fr.shom.ping.service.BulletinPdfService.RenderedBulletinFile;
import fr.shom.ping.service.BulletinService.BulletinDatasetSnapshot;
import fr.shom.ping.utils.WarningGpxUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.PrecisionModel;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BulletinServiceAndPdfTest {

    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 4326);

    @Mock
    private EntityManager entityManager;

    @Mock
    private WarningRepository warningRepository;

    @Mock
    private SerieRepository serieRepository;

    @Mock
    private PingApiTranslationsRegistry translationsRegistry;

    @Mock
    private CartographyService cartographyService;

    @TempDir
    Path tempCacheDir;

    @Test
    void publicFindOneAllowsOnlyPublishedAndCancelledWhileBlockingPendingApprovalDraftAndModel() {
        WarningHazardTypeGeneralRepository hazardRepo = mock(WarningHazardTypeGeneralRepository.class);
        PingProperties pingProperties = new PingProperties();
        WarningGpxUtil gpxUtil = mock(WarningGpxUtil.class);
        S124ExchangeSetLocator locator = mock(S124ExchangeSetLocator.class);
        WarningService warningService = new WarningService(
            entityManager, warningRepository, hazardRepo, pingProperties, gpxUtil, locator
        );

        for (WarningStatus forbiddenStatus : List.of(
            WarningStatus.DRAFT,
            WarningStatus.PENDING_APPROVAL,
            WarningStatus.MODEL
        )) {
            UUID id = UUID.randomUUID();
            Warning w = buildSampleWarning(id, 10, 2026, forbiddenStatus);
            when(warningRepository.findById(id)).thenReturn(Optional.of(w));

            assertThatThrownBy(() -> warningService.findOne(id))
                .isInstanceOf(ForbiddenException.class);
        }

        for (WarningStatus allowedStatus : List.of(WarningStatus.PUBLISHED, WarningStatus.CANCELLED)) {
            UUID id = UUID.randomUUID();
            Warning w = buildSampleWarning(id, 14, 2026, allowedStatus);
            when(warningRepository.findById(id)).thenReturn(Optional.of(w));
            when(locator.isDownloadZipPresent(w)).thenReturn(false);

            assertThat(warningService.findOne(id).getStatus()).isEqualTo(allowedStatus);
        }
    }

    @Test
    void bulletinServiceAggregatesPeriodsInUtcAndRejectsNonHistoricalStatuses() {
        BulletinService bulletinService = new BulletinService(entityManager, warningRepository, serieRepository);

        Query nativeQuery = mock(Query.class);
        when(entityManager.createNativeQuery(anyString())).thenReturn(nativeQuery);
        when(nativeQuery.getResultList()).thenReturn(List.of(
            new Object[]{2026, 12, 7L, 5L, 2L},
            new Object[]{2026, 11, 4L, 1L, 3L},
            new Object[]{2025, 10, 3L, 0L, 3L}
        ));

        BulletinPeriodsSummaryDto periods = bulletinService.getAvailablePeriods(null);
        assertThat(periods.getMonthly()).hasSize(3);
        assertThat(periods.getMonthly().get(0).getYear()).isEqualTo(2026);
        assertThat(periods.getMonthly().get(0).getMonth()).isEqualTo(12);
        assertThat(periods.getMonthly().get(0).getTotalCount()).isEqualTo(7L);
        assertThat(periods.getMonthly().get(0).getInForceCount()).isEqualTo(5L);
        assertThat(periods.getMonthly().get(0).getCancelledCount()).isEqualTo(2L);

        assertThat(periods.getAnnual()).hasSize(2);
        assertThat(periods.getAnnual().get(0).getYear()).isEqualTo(2026);
        assertThat(periods.getAnnual().get(0).getTotalCount()).isEqualTo(11L);
        assertThat(periods.getAnnual().get(0).getInForceCount()).isEqualTo(6L);
        assertThat(periods.getAnnual().get(0).getCancelledCount()).isEqualTo(5L);

        // Rechaza estrictamente filtros de estado internos (DRAFT, PENDING_APPROVAL, MODEL) y meses fuera de rango
        for (String badStatus : List.of("DRAFT", "PENDING_APPROVAL", "MODEL", "UNKNOWN")) {
            assertThatThrownBy(() -> bulletinService.getBulletinItems(2026, 12, null, badStatus, PageRequest.of(0, 20)))
                .isInstanceOf(BadRequestException.class);
        }
        assertThatThrownBy(() -> bulletinService.getBulletinItems(2026, 13, null, null, PageRequest.of(0, 20)))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> bulletinService.getBulletinItems(1980, 1, null, null, PageRequest.of(0, 20)))
            .isInstanceOf(BadRequestException.class);

        // Verifica predicado QueryDSL con PUBLISHED + CANCELLED
        Warning pub = buildSampleWarning(UUID.randomUUID(), 14, 2026, WarningStatus.PUBLISHED);
        Warning can = buildSampleWarning(UUID.randomUUID(), 15, 2026, WarningStatus.CANCELLED);
        ArgumentCaptor<Predicate> predicateCaptor = ArgumentCaptor.forClass(Predicate.class);
        when(warningRepository.findAll(predicateCaptor.capture(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(pub, can)));

        Page<BulletinItemSummaryDto> page = bulletinService.getBulletinItems(2026, 12, null, null, PageRequest.of(0, 20));
        assertThat(page.getContent()).hasSize(2);
        assertThat(page.getContent()).extracting(BulletinItemSummaryDto::getStatus)
            .containsExactly(WarningStatus.PUBLISHED, WarningStatus.CANCELLED);
        assertThat(predicateCaptor.getValue().toString())
            .contains("PUBLISHED")
            .contains("CANCELLED")
            .doesNotContain("DRAFT")
            .doesNotContain("PENDING_APPROVAL");
    }

    @Test
    void buildBulletinFilenameProducesSanitizedBilingualNames() {
        Serie serie = Serie.builder()
            .id(UUID.randomUUID())
            .name("ADVERTENCIA COSTERA (VE)")
            .internationalName("COASTAL WARNING VE")
            .type(SerieType.COASTAL_NAVIGATIONAL_WARNING)
            .build();

        assertThat(BulletinPdfService.buildBulletinFilename(2026, 12, "es", null))
            .isEqualTo("BOLETIN_MENSUAL_DICIEMBRE_2026.pdf");
        assertThat(BulletinPdfService.buildBulletinFilename(2026, 12, "en", null))
            .isEqualTo("MONTHLY_BULLETIN_DECEMBER_2026.pdf");
        assertThat(BulletinPdfService.buildBulletinFilename(2026, null, "es", null))
            .isEqualTo("BOLETIN_ANUAL_2026.pdf");
        assertThat(BulletinPdfService.buildBulletinFilename(2026, null, "en", null))
            .isEqualTo("ANNUAL_BULLETIN_2026.pdf");
        assertThat(BulletinPdfService.buildBulletinFilename(2026, 12, "es", serie))
            .isEqualTo("BOLETIN_MENSUAL_DICIEMBRE_2026_ADVERTENCIA_COSTERA_VE.pdf");
        assertThat(BulletinPdfService.buildBulletinFilename(2026, 12, "en", serie))
            .isEqualTo("MONTHLY_BULLETIN_DECEMBER_2026_COASTAL_WARNING_VE.pdf");

        assertThatThrownBy(() -> BulletinPdfService.normalizeAndValidateLanguage("fr"))
            .isInstanceOf(BadRequestException.class);
    }

    @Test
    void rendersBilingualBulletinPdfWithCoverWithoutQrQuarterWmsMapAndAutoInvalidatedDiskCache() throws Exception {
        BulletinService bulletinService = new BulletinService(entityManager, warningRepository, serieRepository);

        List<String> capturedWmsQueries = new CopyOnWriteArrayList<>();
        byte[] collarPng = createCollarPng(64, 64, 0.40);
        byte[] fullChartPng = createCollarPng(64, 64, 0.0);

        HttpServer wmsStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        wmsStub.createContext("/geoserver/pisac_shn/wms", exchange -> {
            String rawQuery = exchange.getRequestURI().getRawQuery();
            capturedWmsQueries.add(rawQuery);
            byte[] payload = rawQuery != null && rawQuery.contains("banda4") ? fullChartPng : collarPng;
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        wmsStub.start();

        try {
            int port = wmsStub.getAddress().getPort();
            CartographyProperties cartoProps = new CartographyProperties();
            cartoProps.setGeoserverUrl("http://127.0.0.1:" + port + "/geoserver");
            cartoProps.setGeoserverWorkspace("pisac_shn");
            cartoProps.setGeoserverPdfLayerGroup("cartografia_ve_pdf");

            when(cartographyService.getBandExtents()).thenReturn(List.<Number[]>of(
                new Number[]{5, -67.5, 10.0, -66.0, 11.0},
                new Number[]{4, -68.0, 9.5, -65.5, 11.5}
            ));
            when(translationsRegistry.getWarningHazardTypeGeneralByEnumNameAndLang("AIDS_TO_NAVIGATION", "es"))
                .thenReturn("Ayudas a la navegación");
            when(translationsRegistry.getWarningHazardTypeGeneralByEnumNameAndLang("AIDS_TO_NAVIGATION", "en"))
                .thenReturn("Aids to navigation");
            when(translationsRegistry.getWarningHazardTypeDetailsByEnumNameAndLang("AIS_TRANSMITTER_OUT_OF_SERVICE", "es"))
                .thenReturn("Transmisor AIS fuera de servicio");
            when(translationsRegistry.getWarningHazardTypeDetailsByEnumNameAndLang("AIS_TRANSMITTER_OUT_OF_SERVICE", "en"))
                .thenReturn("AIS transmitter out of service");

            BulletinPdfService pdfService = new BulletinPdfService(
                bulletinService, translationsRegistry, cartoProps, cartographyService
            );
            pdfService.setCustomCacheDirectory(tempCacheDir);

            Warning w1 = buildSampleWarning(UUID.randomUUID(), 17, 2026, WarningStatus.PUBLISHED);
            Warning w2 = buildSampleWarning(UUID.randomUUID(), 16, 2026, WarningStatus.CANCELLED);
            Warning w3 = buildSampleWarning(UUID.randomUUID(), 15, 2026, WarningStatus.PUBLISHED);
            Warning w4 = buildSampleWarning(UUID.randomUUID(), 14, 2026, WarningStatus.CANCELLED);
            when(warningRepository.findAll(any(Predicate.class), any(Sort.class)))
                .thenReturn(List.of(w1, w2, w3, w4));

            assertThat(BulletinPdfService.LAYOUT_VERSION).isEqualTo("v2");

            // 1) Primera descarga ES con 4 fichas: Portada (pag. 1) + 3 fichas completas (pag. 2) + 1 ficha completa (pag. 3)
            BulletinController controller = new BulletinController(bulletinService, pdfService);
            MockHttpServletResponse responseEs = new MockHttpServletResponse();
            controller.downloadBulletinPdf(2026, 12, null, "es", responseEs);

            assertThat(responseEs.getContentType()).isEqualTo("application/pdf");
            assertThat(responseEs.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"BOLETIN_MENSUAL_DICIEMBRE_2026.pdf\"");
            byte[] esBytes = responseEs.getContentAsByteArray();
            assertThat(esBytes).hasSizeGreaterThan(4096);

            // Verifica solicitudes WMS a 1/4 de superficie (460x300 px) y descenso de banda5 -> banda4 por collar
            assertThat(capturedWmsQueries).isNotEmpty();
            assertThat(capturedWmsQueries.get(0))
                .contains("WIDTH=460")
                .contains("HEIGHT=300")
                .contains("TRANSPARENT=true")
                .contains("LAYERS=pisac_shn%3Abanda5");
            assertThat(capturedWmsQueries.get(1))
                .contains("WIDTH=460")
                .contains("HEIGHT=300")
                .contains("LAYERS=pisac_shn%3Abanda4");

            // Inspecciona paginacion exacta (3 fichas por pagina sin cortes) y terminologia oficial "En vigencia"
            try (PdfDocument inspectEs = new PdfDocument(new PdfReader(new ByteArrayInputStream(esBytes)))) {
                assertThat(inspectEs.getNumberOfPages()).isEqualTo(3);
                String coverText = PdfTextExtractor.getTextFromPage(inspectEs.getPage(1));
                assertThat(coverText)
                    .contains("BOLETÍN MENSUAL DE ADVERTENCIAS NÁUTICAS")
                    .contains("PERÍODO: DICIEMBRE 2026")
                    .contains("Total de publicaciones")
                    .contains("En vigencia")
                    .contains("Canceladas")
                    .contains("Página 1 / 3")
                    .doesNotContainIgnoringCase("en vigor");

                String page2Text = PdfTextExtractor.getTextFromPage(inspectEs.getPage(2));
                assertThat(page2Text)
                    .contains("ADVERTENCIA COSTERA VE 17/26")
                    .contains("ADVERTENCIA COSTERA VE 16/26")
                    .contains("ADVERTENCIA COSTERA VE 15/26")
                    .doesNotContain("ADVERTENCIA COSTERA VE 14/26")
                    .contains("En vigencia")
                    .contains("ESTADO: CANCELADO")
                    .contains("Coordenadas (WGS-84)")
                    .contains("Página 2 / 3")
                    .doesNotContainIgnoringCase("en vigor");

                String page3Text = PdfTextExtractor.getTextFromPage(inspectEs.getPage(3));
                assertThat(page3Text)
                    .contains("ADVERTENCIA COSTERA VE 14/26")
                    .contains("ESTADO: CANCELADO")
                    .contains("Faro La Guaira temporalmente apagado.")
                    .contains("Coordenadas (WGS-84)")
                    .doesNotContain("ADVERTENCIA COSTERA VE 15/26")
                    .contains("Página 3 / 3")
                    .doesNotContainIgnoringCase("en vigor");
            }

            // 2) Segunda llamada con mismos datos: acierta cache en disco (0 llamadas WMS adicionales)
            int queriesAfterFirstRender = capturedWmsQueries.size();
            RenderedBulletinFile cachedHit = pdfService.getOrRenderBulletinPdf(2026, 12, null, "es");
            assertThat(cachedHit.downloadFilename()).isEqualTo("BOLETIN_MENSUAL_DICIEMBRE_2026.pdf");
            assertThat(capturedWmsQueries).hasSize(queriesAfterFirstRender);

            // 3) Si cambia lastUpdate o se cancela un aviso, el cache se autoinvalida y regenera
            w1.setLastUpdate(Instant.parse("2026-12-26T03:00:00Z"));
            RenderedBulletinFile invalidatedRender = pdfService.getOrRenderBulletinPdf(2026, 12, null, "es");
            assertThat(invalidatedRender.pdfPath()).isNotEqualTo(cachedHit.pdfPath());
            assertThat(capturedWmsQueries.size()).isGreaterThan(queriesAfterFirstRender);

            // 4) Renderizado en ingles ("en")
            BulletinDatasetSnapshot snapshotEn = bulletinService.loadDatasetForPdf(2026, null, null);
            byte[] enBytes = pdfService.generateBulletinPdfBytes(snapshotEn, "en");
            try (PdfDocument inspectEn = new PdfDocument(new PdfReader(new ByteArrayInputStream(enBytes)))) {
                String coverEn = PdfTextExtractor.getTextFromPage(inspectEn.getPage(1));
                assertThat(coverEn)
                    .contains("ANNUAL BULLETIN OF NAVIGATIONAL WARNINGS")
                    .contains("PERIOD: YEAR 2026")
                    .contains("In force")
                    .contains("Cancelled")
                    .contains("Page 1 / " + inspectEn.getNumberOfPages());
            }
        } finally {
            wmsStub.stop(0);
        }
    }

    private static Warning buildSampleWarning(UUID id, int number, int year, WarningStatus status) {
        Serie serie = Serie.builder()
            .id(UUID.fromString("11111111-2222-3333-4444-555555555555"))
            .name("ADVERTENCIA COSTERA VE")
            .internationalName("COASTAL WARNING VE")
            .type(SerieType.COASTAL_NAVIGATIONAL_WARNING)
            .build();

        SubArea subArea = new SubArea();
        subArea.setId(UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"));
        subArea.setName("Costa Central");
        subArea.setInternationalName("Central Coast");

        GeneralArea ga = new GeneralArea();
        ga.setId(UUID.randomUUID());
        ga.setSubArea(subArea);
        ga.setPosition(0);
        ga.setName("Costa Central");
        ga.setInternationalName("Central Coast");
        SortedSet<GeneralArea> areas = new TreeSet<>();
        areas.add(ga);

        Feature geomFeature = new Feature();
        geomFeature.setGeometry(GEOMETRY_FACTORY.createPoint(new Coordinate(-66.9375, 10.6083333)));

        FeaturePart part = new FeaturePart();
        part.setPosition(0);
        part.setWarningHazardTypeDetails(Set.of(WarningHazardTypeDetails.AIS_TRANSMITTER_OUT_OF_SERVICE));
        part.setGeometries(Set.of(geomFeature));
        part.setInformation(Set.of(
            LocalizedText.builder().language("es").text("<p>Faro La Guaira temporalmente apagado.</p>").build(),
            LocalizedText.builder().language("en").text("<p>La Guaira light temporarily unlit.</p>").build()
        ));
        SortedSet<FeaturePart> parts = new TreeSet<>();
        parts.add(part);

        Instant pubTime = Instant.parse("2026-12-15T14:30:00Z");
        Instant cancelTime = status == WarningStatus.CANCELLED ? Instant.parse("2026-12-20T18:00:00Z") : null;

        return Warning.builder()
            .id(id)
            .serie(serie)
            .nameOfSeries("ADVERTENCIA COSTERA VE")
            .productionAgency("SHN Venezuela")
            .warningNumber(number)
            .year(year)
            .status(status)
            .warningHazardTypeGeneral(WarningHazardTypeGeneral.AIDS_TO_NAVIGATION)
            .generalAreas(areas)
            .featureParts(parts)
            .creationDate(pubTime.minusSeconds(3600))
            .publicationTime(pubTime)
            .cancellationDate(cancelTime)
            .lastUpdate(cancelTime != null ? cancelTime : pubTime)
            .build();
    }

    private static byte[] createCollarPng(int width, int height, double transparentFraction) throws IOException {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int opaqueStartX = (int) Math.round(width * transparentFraction);
        if (opaqueStartX < width) {
            Graphics2D g = img.createGraphics();
            try {
                g.setColor(new Color(210, 232, 245, 255));
                g.fillRect(opaqueStartX, 0, width - opaqueStartX, height);
            } finally {
                g.dispose();
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }
}
