package fr.shom.ping.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import fr.shom.ping.exception.ForbiddenException;
import fr.shom.ping.exception.NotFoundException;
import fr.shom.ping.model.dto.GetResponseObjectDto;
import fr.shom.ping.model.dto.GetSummaryResponseObjectDto;
import fr.shom.ping.model.dto.PingResponseObjectDto;
import fr.shom.ping.model.dto.SummaryObjectDto;
import fr.shom.ping.model.predicate.SecomGetResponseObjectSearchCriteria;
import fr.shom.ping.model.predicate.SecomSummarySearchCriteria;
import fr.shom.ping.properties.PingProperties;
import fr.shom.ping.service.SecomService;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.grad.secom.core.models.CapabilityObject;
import org.grad.secom.core.models.CapabilityResponseObject;
import org.grad.secom.core.models.GetResponseObject;
import org.grad.secom.core.models.GetSummaryResponseObject;
import org.grad.secom.core.models.ImplementedInterfaces;
import org.grad.secom.core.models.PaginationObject;
import org.grad.secom.core.models.PingResponseObject;
import org.grad.secom.core.models.enums.ContainerTypeEnum;
import org.grad.secom.core.models.enums.InfoStatusEnum;
import org.grad.secom.core.models.enums.SECOM_DataProductType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// PISAC (spec-004 V11-06..08): contrato HTTP público M2M, esquemas JSON SECOMLib y validación de errores 400/403/404
@WebMvcTest(controllers = SecomController.class)
@Import(PingProperties.class)
@TestPropertySource(properties = {
    "ping.secom-page-size-max=40",
    "ping.secom-max-wkt-length=8192",
    "ping.secom-max-wkt-vertices=500"
})
class SecomControllerWebMvcTest extends AbstractPingWebMvcTest {

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private SecomService secomService;

    @Test
    void pingEndpointReturnsJsonDeserializableBySecomLibAnd404WhenMissing() throws Exception {
        when(secomService.ping("advertencia_local_ve_es")).thenReturn(new PingResponseObjectDto());
        when(secomService.ping("instancia_inexistente_es")).thenThrow(new NotFoundException("not found"));

        final String okJson = mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/ping"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andReturn()
            .getResponse()
            .getContentAsString();

        assertThat(okJson).isEqualTo("{}");
        final PingResponseObject parsed = objectMapper.readValue(okJson, PingResponseObject.class);
        assertThat(parsed).isNotNull();
        assertThat(parsed.getLastPrivateInteractionTime()).isNull();

        mockMvc.perform(get("/secom/instancia_inexistente_es/v1/ping"))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
    }

    @Test
    void capabilityEndpointExposesGetSummaryTruePublicly() throws Exception {
        final ImplementedInterfaces interfaces = new ImplementedInterfaces();
        interfaces.setGet(true);
        interfaces.setGetSummary(true);
        final CapabilityObject capObj = new CapabilityObject();
        capObj.setContainerType(ContainerTypeEnum.S100_ExchangeSet);
        capObj.setDataProductType(SECOM_DataProductType.S124);
        capObj.setServiceVersion("1.0.0");
        capObj.setProductSchemaUrl(URI.create("https://registry.iho.int/productspec/list.do").toURL());
        capObj.setImplementedInterfaces(interfaces);
        final CapabilityResponseObject capResponse = new CapabilityResponseObject();
        capResponse.setCapability(List.of(capObj));

        when(secomService.getCapability("advertencia_costera_ve_en")).thenReturn(capResponse);

        final String json = mockMvc.perform(get("/secom/advertencia_costera_ve_en/v1/capability"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.capability[0].implementedInterfaces.getSummary").value(true))
            .andExpect(jsonPath("$.capability[0].implementedInterfaces.get").value(true))
            .andReturn()
            .getResponse()
            .getContentAsString();

        final CapabilityResponseObject deserialized = objectMapper.readValue(json, CapabilityResponseObject.class);
        assertThat(deserialized.getCapability()).hasSize(1);
        assertThat(deserialized.getCapability().get(0).getImplementedInterfaces().getGetSummary()).isTrue();
    }

    @Test
    void summaryEndpointSerializesSecomSummaryAndEmptyResultCleanly() throws Exception {
        final UUID warningId = UUID.fromString("98514269-7b05-4623-ad29-b2875ec049a3");
        final SummaryObjectDto item = new SummaryObjectDto();
        item.setDataReference(warningId);
        item.setDataProtection(false);
        item.setDataCompression(false);
        item.setContainerType(ContainerTypeEnum.S100_ExchangeSet);
        item.setDataProductType(SECOM_DataProductType.S124);
        item.setInfo_identifier("124VE00C000526E");
        item.setInfo_name("COASTAL WARNING VE 5/26");
        item.setInfo_status(InfoStatusEnum.PRESENT.getValue());
        item.setInfo_productVersion("2.0.0");
        item.setInfo_size(4182L);
        item.setInfo_lastModifiedDate(LocalDateTime.of(2026, 12, 14, 10, 15, 30));

        final GetSummaryResponseObjectDto dto = new GetSummaryResponseObjectDto();
        dto.setSummaryObject(List.of(item));
        dto.setPagination(new PaginationObject(1, 40));

        when(secomService.getSummary(eq("advertencia_costera_ve_en"), any(SecomSummarySearchCriteria.class)))
            .thenReturn(dto);

        final String json = mockMvc.perform(get("/secom/advertencia_costera_ve_en/v1/object/summary")
                .param("containerType", "1")
                .param("dataProductType", "S124")
                .param("productVersion", "2.0.0")
                .param("geometry", "POLYGON((-67.2 10.5, -66.7 10.5, -66.7 10.8, -67.2 10.8, -67.2 10.5))")
                .param("validFrom", "2026-12-01T00:00:00Z")
                .param("validTo", "2026-12-31T23:59:59Z")
                .param("page", "1")
                .param("pageSize", "10"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.summaryObject[0].dataReference").value(warningId.toString()))
            .andExpect(jsonPath("$.summaryObject[0].containerType").value(1))
            .andExpect(jsonPath("$.summaryObject[0].dataProductType").value("S124"))
            .andExpect(jsonPath("$.summaryObject[0].info_status").value("present"))
            .andExpect(jsonPath("$.summaryObject[0].info_productVersion").value("2.0.0"))
            .andExpect(jsonPath("$.summaryObject[0].info_size").value(4182))
            .andExpect(jsonPath("$.pagination.totalItems").value(1))
            .andExpect(jsonPath("$.pagination.maxItemsPerPage").value(40))
            .andReturn()
            .getResponse()
            .getContentAsString();

        assertThat(json).doesNotContain(":null");
        final GetSummaryResponseObject parsed = objectMapper.readValue(json, GetSummaryResponseObject.class);
        assertThat(parsed.getSummaryObject()).hasSize(1);
        assertThat(parsed.getSummaryObject().get(0).getInfo_lastModifiedDate())
            .isEqualTo(LocalDateTime.of(2026, 12, 14, 10, 15, 30));

        // Sin resultados -> 200 OK lista vacia
        final GetSummaryResponseObjectDto emptyDto = new GetSummaryResponseObjectDto();
        emptyDto.setSummaryObject(List.of());
        emptyDto.setPagination(new PaginationObject(0, 40));
        when(secomService.getSummary(eq("advertencia_costera_ve_es"), any(SecomSummarySearchCriteria.class)))
            .thenReturn(emptyDto);

        mockMvc.perform(get("/secom/advertencia_costera_ve_es/v1/object/summary")
                .param("geometry", "POLYGON((-30 30, -29 30, -29 31, -30 31, -30 30))"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.summaryObject").isArray())
            .andExpect(jsonPath("$.summaryObject").isEmpty())
            .andExpect(jsonPath("$.pagination.totalItems").value(0));
    }

    @Test
    void rejectsInvalidParametersWith400SecomJsonAndMaps403And404() throws Exception {
        // 1) Parametro desconocido o dataReference en /v1/object/summary -> 400
        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary").param("unknownParam", "1"))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.responseText").value("Invalid parameter: unknownParam"));

        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary")
                .param("dataReference", UUID.randomUUID().toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.responseText").value("Invalid parameter: dataReference"));

        // 2) Parametro duplicado (anti-HPP) -> 400
        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary")
                .param("page", "1").param("page", "2"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.responseText").value("Duplicate parameter: page"));

        // 3) WKT corrupto, rango temporal invertido, unlocode, containerType/dataProductType/productVersion/pageSize invalidos -> 400
        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary").param("geometry", "POLYGON((INVALID))"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.responseText").isNotEmpty());

        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary")
                .param("validFrom", "2026-12-20T00:00:00Z")
                .param("validTo", "2026-12-10T00:00:00Z"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.responseText").isNotEmpty());

        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary").param("unlocode", "VELAG"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.responseText").isNotEmpty());

        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary").param("containerType", "0"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary").param("dataProductType", "S101"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary").param("productVersion", "1.0.0"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary").param("page", "-1"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary").param("pageSize", "0"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object/summary").param("pageSize", "41"))
            .andExpect(status().isBadRequest());

        final String errJson = mockMvc.perform(get("/secom/advertencia_local_ve_es/v1/object")
                .param("dataReference", UUID.randomUUID().toString())
                .param("page", "2"))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andReturn()
            .getResponse()
            .getContentAsString();
        final GetResponseObject errObj = objectMapper.readValue(errJson, GetResponseObject.class);
        assertThat(errObj.getResponseText()).contains("page");

        verifyNoInteractions(secomService);

        // 4) 403 Forbidden cuando la serie no tiene identificador S-124 y 404 cuando la instancia no existe
        when(secomService.getSummary(eq("aviso_general_ve_es"), any(SecomSummarySearchCriteria.class)))
            .thenThrow(new ForbiddenException("not allowed to produce S124"));
        mockMvc.perform(get("/secom/aviso_general_ve_es/v1/object/summary"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.responseText").isNotEmpty());

        when(secomService.getResponseObject(eq("inexistente_es"), any(SecomGetResponseObjectSearchCriteria.class)))
            .thenThrow(new NotFoundException("does not exist"));
        mockMvc.perform(get("/secom/inexistente_es/v1/object"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.responseText").isNotEmpty());
    }
}
