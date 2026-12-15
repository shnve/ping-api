package fr.shom.ping.properties;

import java.util.ArrayList;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Data
@Configuration
@ConfigurationProperties(prefix = "ping")
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PingProperties {
    private String uploadFolder;
    private String generatedShapefileFolder;
    private String generatedGpxFolder;
    private String generatedNavtexFolder;
    private String generatedS124Folder;
    private String s124sanitizeRegex;
    private String s100RootFolderName;
    private String s124FolderName;
    private String datasetFilesFolderName;
    private Long georegulationMaxGlobalPeriodDurationInDays;
    private Integer maxUploadFileSizeInMegabytes;
    private List<String> uploadExtensions;
    private Integer maxUploadFileSizeInGigabytesForSurvey;
    private List<String> uploadExtensionsForSurveyMisc;
    private List<String> uploadExtensionsForSurveyBathy;
    private String tempFolderForArchiveFiles;
    private Integer surveyFileAnalysisLineCompliantHeaderReadOffset;
    private Integer maxPolygonVerticesForIsBathy;
    private KeyStoreConfiguration keystore;
    private Integer secomPageSizeMax;

    @Builder.Default
    private Integer secomMaxWktLength = 8192;

    @Builder.Default
    private Integer secomMaxWktVertices = 500;

    @Builder.Default
    private boolean bypassExternalAnalysisFingerprint = false;

    @Builder.Default
    private boolean bypassExternalSearchFingerprint = false;

    @Builder.Default
    private List<String> authorizedCertificateFingerprints = new ArrayList<>();

    private String cartonautSftp;

    private String surveysWorkingDir;

    private String generatedSurveyZipArchiveFolder;

    private String cartonautSftpRootRelativePath;

    @Builder.Default
    private boolean enableBathyDangersIntegration = false;

    private ShomOrganizationInfo shomOrganizationInfo;

    @Getter
    @Setter
    @Builder
    public static class KeyStoreConfiguration {
        /** Ruta relativa: recurso del classpath. Ruta absoluta o con prefijo "file:": archivo del servidor. */
        private String path;
        /** Tipo de almacén (JKS o PKCS12). Si no se define, JKS. */
        private String type;
        private String password;
        private S100CertificateConfiguration s100;
        private SECOMCertificateConfiguration secom;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class S100CertificateConfiguration {
        private String aliasCa;
        private String aliasShom;
        @Builder.Default
        private String signingAlgorithm = "SHA384withECDSA";
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class SECOMCertificateConfiguration {
        private String aliasCa;
        private String aliasSecom;
        /** Algoritmo DigitalSignatureAlgorithmEnum de IEC 63173-2 (por defecto SHA2_384_WITH_ECDSA -> SHA384withECDSA). */
        @Builder.Default
        private String digitalSignatureAlgorithm = "SHA2_384_WITH_ECDSA";
        @Builder.Default
        private boolean compressionFlag = false;
    }

    @Getter
    @Builder
    @Setter
    public static class ShomOrganizationInfo {
        private String name;
        private String address;
        private String country;
        private String electronicMailAddress;
        private String function;
        private String linkage;
        private String resourceName;
    }
}
