package fr.shom.ping.properties;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

// PISAC: configuración del envío automático del manual PDF a usuarios institucionales asociados
@Data
@Configuration
@ConfigurationProperties(prefix = "ping.user-manual")
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserManualProperties {

    @Builder.Default
    private boolean enabled = true;

    @Builder.Default
    private String pdfPath = "classpath:manual/manual-usuario-institucional-pisac.pdf";

    @Builder.Default
    private String attachmentFilename = "Manual_Usuario_Institucional_PISAC_SHOMAR.pdf";

    @Builder.Default
    private long pollDelayMs = 60000L;
}
