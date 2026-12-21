package fr.shom.ping;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.fasterxml.jackson.module.jakarta.xmlbind.JakartaXmlBindAnnotationModule;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSortedSet;
import fr.shom.ping.service.XssSanitizerService;
import fr.shom.ping.validation.NoHtmlValidator;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlRootElement;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.common.compress.Compression;
import org.apache.kafka.common.record.CompressionType;
import org.apache.kafka.common.utils.BufferSupplier;
import org.apache.kafka.common.utils.ByteBufferOutputStream;
import org.junit.jupiter.api.Test;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.Scheduler;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.quartz.QuartzAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import static org.assertj.core.api.Assertions.assertThat;

// PISAC (spec-006 Etapa 3D): validacion funcional de parches CVE en OWASP HTML Sanitizer 20260101.1, jsoup 1.23.2,
// Guava 33.7.2-jre, Jackson 2.18.11 (BOM + jakarta-xmlbind), Quartz 2.3.2 con mchange-commons-java 0.6.0 y
// Kafka 3.8.1 con lz4-java 1.8.1 (relocated at.yawk.lz4) y snappy-java 1.1.10.9.
class DependencyPatchRegressionTest {

    @Test
    void owaspHtmlSanitizerStripsPayloadsAndKeepsAllowedRichMarkup() {
        final XssSanitizerService sanitizer = new XssSanitizerService();
        final String dirty = "<p>Advertencia Náutica <strong>en vigencia</strong></p>"
            + "<script>alert('xss')</script>"
            + "<a href=\"https://pisac.shn.gob.ve/aviso\" target=\"_blank\" onclick=\"evil()\">Boletín</a>"
            + "<a href=\"javascript:alert(1)\">Malicioso</a>"
            + "<img src=\"data:image/png;base64,iVBORw0KGgo=\" onerror=\"alert(2)\" />"
            + "<details><summary>Coordenadas</summary><ul><li>10-29.40N 068-00.52W</li></ul></details>";

        final String clean = sanitizer.sanitize(dirty);

        assertThat(clean)
            .contains("<p>Advertencia Náutica <strong>en vigencia</strong></p>")
            .contains("href=\"https://pisac.shn.gob.ve/aviso\"")
            .contains("target=\"_blank\"")
            .contains("noopener")
            .contains("noreferrer")
            .contains("nofollow")
            .contains("<details><summary>Coordenadas</summary><ul><li>10-29.40N 068-00.52W</li></ul></details>")
            .contains("src=\"data:image/png;base64,iVBORw0KGgo")
            .doesNotContain("<script")
            .doesNotContain("onclick")
            .doesNotContain("onerror")
            .doesNotContain("javascript:");
    }

    @Test
    void jsoupNoHtmlValidatorAcceptsMaritimeTextAndRejectsHtmlTags() {
        final NoHtmlValidator validator = new NoHtmlValidator();

        assertThat(validator.isValid("Advertencia Náutica en vigencia\nPosición: 10-29.40N 068-00.52W (WGS-84)", null)).isTrue();
        assertThat(validator.isValid(Map.of("es", "Aviso a los Navegantes", "en", "Notice to Mariners"), null)).isTrue();
        assertThat(validator.isValid(List.of("Faro Punta Brava", "Carta VE-300"), null)).isTrue();

        assertThat(validator.isValid("<script>alert(1)</script>", null)).isFalse();
        assertThat(validator.isValid("Texto con <img src=x onerror=alert(1)> incrustado", null)).isFalse();
        assertThat(validator.isValid(Map.of("es", "<b>Negrita HTML no permitida</b>"), null)).isFalse();
    }

    @Test
    void guavaJreAndJacksonXmlBindModuleWorkInRuntime() throws Exception {
        assertThat(ImmutableList.of("S-124", "SECOM")).containsExactly("S-124", "SECOM");
        assertThat(ImmutableSortedSet.of("VE-303", "VE-300")).containsExactly("VE-300", "VE-303");

        final XmlMapper xmlMapper = new XmlMapper();
        xmlMapper.registerModule(new JakartaXmlBindAnnotationModule());
        final SampleXmlDto dto = new SampleXmlDto();
        dto.version = "2.0.0";
        final String xml = xmlMapper.writeValueAsString(dto);
        assertThat(xml).contains("<S124Sample>").contains("<XC_version>2.0.0</XC_version>");
    }

    @Test
    void quartzAutoConfigurationStartsAndExecutesJobWithMchange060() {
        ProbeQuartzJob.LATCH = new CountDownLatch(1);
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(QuartzAutoConfiguration.class))
            .withPropertyValues(
                "spring.quartz.job-store-type=memory",
                "spring.quartz.properties.org.quartz.scheduler.instanceName=pisacTestScheduler",
                "spring.quartz.properties.org.quartz.threadPool.threadCount=1")
            .run(context -> {
                assertThat(context).hasSingleBean(Scheduler.class);
                final Scheduler scheduler = context.getBean(Scheduler.class);
                final JobDetail job = JobBuilder.newJob(ProbeQuartzJob.class).withIdentity("probeJob").build();
                final Trigger trigger = TriggerBuilder.newTrigger().forJob(job).startNow().build();
                scheduler.scheduleJob(job, trigger);
                assertThat(ProbeQuartzJob.LATCH.await(5, TimeUnit.SECONDS)).isTrue();
            });
    }

    @Test
    void kafkaAutoConfigurationStartsAndLz4AndSnappyCodecsRoundTripPayload() throws Exception {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class, KafkaAutoConfiguration.class))
            .withUserConfiguration(JacksonConfig.class)
            .withPropertyValues("spring.kafka.bootstrap-servers=127.0.0.1:9092")
            .run(context -> {
                assertThat(context).hasSingleBean(ObjectMapper.class);
                assertThat(context).hasSingleBean(KafkaTemplate.class);
                assertThat(context).hasSingleBean(ConsumerFactory.class);
            });

        final byte[] payload = "PISAC S-124 v2.0.0 / SECOM v1 Kafka compression round-trip ".repeat(16)
            .getBytes(StandardCharsets.UTF_8);

        assertKafkaCodecRoundTrip(Compression.lz4().build(), CompressionType.LZ4, payload);
        assertKafkaCodecRoundTrip(Compression.snappy().build(), CompressionType.SNAPPY, payload);
    }

    private static void assertKafkaCodecRoundTrip(Compression compression, CompressionType expectedType, byte[] payload)
        throws Exception {
        assertThat(compression.type()).isEqualTo(expectedType);
        final ByteBufferOutputStream compressedBuffer = new ByteBufferOutputStream(256);
        try (OutputStream out = compression.wrapForOutput(compressedBuffer, (byte) 2)) {
            out.write(payload);
        }
        final ByteBuffer buffer = compressedBuffer.buffer();
        buffer.flip();

        final ByteArrayOutputStream decompressed = new ByteArrayOutputStream();
        try (InputStream in = compression.wrapForInput(buffer, (byte) 2, BufferSupplier.create())) {
            in.transferTo(decompressed);
        }
        assertThat(decompressed.toByteArray()).isEqualTo(payload);
    }

    @XmlRootElement(name = "S124Sample")
    static class SampleXmlDto {
        @XmlElement(name = "XC_version")
        public String version;
    }

    public static class ProbeQuartzJob implements Job {
        static volatile CountDownLatch LATCH = new CountDownLatch(1);

        @Override
        public void execute(JobExecutionContext context) {
            LATCH.countDown();
        }
    }
}
