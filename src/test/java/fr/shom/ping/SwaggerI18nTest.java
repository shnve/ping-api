package fr.shom.ping;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.tags.Tag;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SwaggerI18nTest {

    private static OpenAPI sampleOpenApi() {
        Operation nwIdentifiers = new Operation()
            .addParametersItem(new Parameter().name("version"))
            .addParametersItem(new Parameter().name("nameOfSeries"))
            .addParametersItem(new Parameter().name("lang"))
            .responses(new ApiResponses().addApiResponse("200", new ApiResponse()));

        Operation secomSummary = new Operation()
            .addParametersItem(new Parameter().name("serviceInstanceId"))
            .addParametersItem(new Parameter().name("geometry"))
            .addParametersItem(new Parameter().name("validFrom"))
            .addParametersItem(new Parameter().name("validTo"))
            .addParametersItem(new Parameter().name("unlocode"))
            .responses(new ApiResponses()
                .addApiResponse("200", new ApiResponse())
                .addApiResponse("400", new ApiResponse())
                .addApiResponse("403", new ApiResponse())
                .addApiResponse("404", new ApiResponse()));

        Operation secomObject = new Operation()
            .addParametersItem(new Parameter().name("serviceInstanceId"))
            .addParametersItem(new Parameter().name("dataReference"))
            .addParametersItem(new Parameter().name("geometry"))
            .responses(new ApiResponses()
                .addApiResponse("200", new ApiResponse())
                .addApiResponse("400", new ApiResponse()));

        return new OpenAPI()
            .tags(List.of(new Tag().name("S-124"), new Tag().name("Secom")))
            .paths(new Paths()
                .addPathItem("/nw/{version}/Get_in-force_NW_MessageIdentifiers", new PathItem().get(nwIdentifiers))
                .addPathItem("/secom/{serviceInstanceId}/v1/object/summary", new PathItem().get(secomSummary))
                .addPathItem("/secom/{serviceInstanceId}/v1/object", new PathItem().get(secomObject)));
    }

    @Test
    void spanishAndEnglishCustomizersLocalizeAllMetadataParametersAndResponses() {
        OpenAPI esApi = sampleOpenApi();
        SwaggerConfig.spanishDataServicesCustomizer().customise(esApi);

        assertThat(esApi.getInfo().getTitle()).contains("Servicios de datos (SHOMAR Venezuela)");
        assertThat(esApi.getInfo().getContact().getName()).isEqualTo("SHOMAR Venezuela");
        assertThat(esApi.getInfo().getDescription()).contains("shnayunav@shn.gob.ve");
        assertThat(esApi.getPaths().get("/nw/{version}/Get_in-force_NW_MessageIdentifiers").getGet().getSummary())
            .contains("Listar identificadores");
        assertThat(esApi.getPaths().get("/secom/{serviceInstanceId}/v1/object").getGet().getResponses().get("400").getDescription())
            .isEqualTo("Solicitud incorrecta");
        assertThat(esApi.getPaths().get("/secom/{serviceInstanceId}/v1/object/summary").getGet().getSummary())
            .contains("en vigencia")
            .doesNotContainIgnoringCase("en vigor");
        assertThat(esApi.getPaths().get("/secom/{serviceInstanceId}/v1/object/summary").getGet().getParameters().get(1).getExample())
            .isEqualTo("POLYGON((-67.2 10.5, -66.7 10.5, -66.7 10.8, -67.2 10.8, -67.2 10.5))");

        OpenAPI enApi = sampleOpenApi();
        SwaggerConfig.englishDataServicesCustomizer().customise(enApi);

        assertThat(enApi.getInfo().getTitle()).contains("Data Services (SHOMAR Venezuela)");
        assertThat(enApi.getInfo().getContact().getName()).isEqualTo("SHOMAR Venezuela");
        assertThat(enApi.getInfo().getDescription()).contains("shnayunav@shn.gob.ve");
        assertThat(enApi.getPaths().get("/nw/{version}/Get_in-force_NW_MessageIdentifiers").getGet().getSummary())
            .contains("List in-force");
        assertThat(enApi.getPaths().get("/nw/{version}/Get_in-force_NW_MessageIdentifiers").getGet().getParameters().get(1).getDescription())
            .contains("optional; leave empty to return all series");
        assertThat(enApi.getPaths().get("/secom/{serviceInstanceId}/v1/object").getGet().getResponses().get("400").getDescription())
            .isEqualTo("Incorrect request");
        assertThat(enApi.getPaths().get("/secom/{serviceInstanceId}/v1/object/summary").getGet().getSummary())
            .contains("in-force");
        assertThat(enApi.getPaths().get("/secom/{serviceInstanceId}/v1/object/summary").getGet().getParameters().get(1).getDescription())
            .contains("longitude latitude");
    }

    @Test
    void indexTransformerInjectsLanguageSelectorAndBothOpenApiEndpoints() {
        String sampleHtml = "<!DOCTYPE html><html><head><title>Swagger UI</title></head><body><div id=\"swagger-ui\"></div></body></html>";
        String transformed = PisacSwaggerIndexTransformer.injectLanguageSelector(sampleHtml);

        assertThat(transformed)
            .contains("id=\"pisac-swagger-bar\"")
            .contains("id=\"pisac-lang-es\"")
            .contains("id=\"pisac-lang-en\"")
            .contains("/v3/api-docs/datos")
            .contains("/v3/api-docs/datos-en")
            .contains("(SHOMAR - Venezuela)");
    }
}
