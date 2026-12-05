package fr.shom.ping.model.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;
import java.io.Serial;
import java.io.Serializable;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

/**
 * Representación XML de {@code CATALOG.SIGN} conforme a OHI S-100 Parte 15 ({@code StandaloneDigitalSignature}).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(NON_NULL)
@JacksonXmlRootElement(localName = "S100SE:StandaloneDigitalSignature")
@JsonPropertyOrder({"S100SE:filename", "S100SE:certificates", "S100SE:digitalSignature"})
public class S100StandaloneDigitalSignature implements Serializable {
    @Serial
    private static final long serialVersionUID = 1948271635491028374L;

    @Builder.Default
    @JacksonXmlProperty(isAttribute = true, localName = "xmlns:S100SE")
    private String s100seNs = "http://www.iho.int/s100/se/5.0";

    @JacksonXmlProperty(localName = "S100SE:filename")
    private String filename;

    @JacksonXmlProperty(localName = "S100SE:certificates")
    private XcCertificates certificates;

    @JacksonXmlProperty(localName = "S100SE:digitalSignature")
    private XcDigitalSignatureValue.S100SEDigitalSignature digitalSignature;
}
