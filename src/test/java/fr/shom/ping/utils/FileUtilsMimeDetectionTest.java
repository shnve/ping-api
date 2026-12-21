package fr.shom.ping.utils;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

// PISAC (spec-006 D-3 / CA-A4): linea base ("golden test") de la deteccion MIME por contenido con Apache Tika.
// Los fixtures se generan en memoria (sin binarios versionados). El MIME detectado y el veredicto de validateMimeType
// deben ser identicos antes (Tika 2.9.3 + standard-package) y despues (Tika 3.x acotado a 4 modulos) de la subida.
class FileUtilsMimeDetectionTest {

    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final String PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation";
    private static final String ODT = "application/vnd.oasis.opendocument.text";
    private static final String ODS = "application/vnd.oasis.opendocument.spreadsheet";

    private static FileUtils fileUtils;

    @TempDir
    static Path tempDir;

    @BeforeAll
    static void initMimeTypeUtils() throws IOException {
        final MimeTypeUtils mimeTypeUtils = new MimeTypeUtils();
        ReflectionTestUtils.setField(mimeTypeUtils, "resourceFile", new ClassPathResource("mime/mime.types"));
        mimeTypeUtils.init();
        fileUtils = new FileUtils();
        ReflectionTestUtils.setField(fileUtils, "mimeTypeUtils", mimeTypeUtils);
    }

    static Stream<Arguments> fixtures() throws IOException {
        return Stream.of(
            // --- Positivos: formatos Office/ODF (dependen de los detectores de contenedor de los modulos de parsers) ---
            Arguments.of("documento.docx", docx(), DOCX, true),
            Arguments.of("hoja.xlsx", xlsx(), XLSX, true),
            Arguments.of("presentacion.pptx", pptx(), PPTX, true),
            Arguments.of("documento.doc", ole2("WordDocument"), "application/msword", true),
            Arguments.of("hoja.xls", xls(), "application/vnd.ms-excel", true),
            Arguments.of("presentacion.ppt", ole2("PowerPoint Document"), "application/vnd.ms-powerpoint", true),
            Arguments.of("texto.odt", odf(ODT), ODT, true),
            Arguments.of("calculo.ods", odf(ODS), ODS, true),
            // --- Positivos: PDF e imagenes (magia de tika-core) ---
            Arguments.of("boletin.pdf", pdf(), "application/pdf", true),
            Arguments.of("foto.png", image("png"), "image/png", true),
            Arguments.of("foto.jpg", image("jpg"), "image/jpeg", true),
            Arguments.of("foto.gif", image("gif"), "image/gif", true),
            Arguments.of("carta.tiff", image("tiff"), "image/tiff", true),
            // --- Positivos: contenedores y comprimidos ---
            Arguments.of("paquete.zip", zip("dato.txt", "contenido"), "application/zip", true),
            Arguments.of("datos.gz", gzip(), "application/gzip", true),
            Arguments.of("datos.tar", tar(), "application/x-tar", true),
            Arguments.of("datos.7z", magic(new byte[] {'7', 'z', (byte) 0xBC, (byte) 0xAF, 0x27, 0x1C, 0x00, 0x04}),
                "application/x-7z-compressed", true),
            Arguments.of("datos.rar", magic(new byte[] {'R', 'a', 'r', '!', 0x1A, 0x07, 0x00}),
                "application/x-rar-compressed; version=4", true),
            // --- Positivos: texto / XML ---
            Arguments.of("datos.xml", text("<?xml version=\"1.0\" encoding=\"UTF-8\"?><root><a>1</a></root>"), "application/xml", true),
            Arguments.of("notas.txt", text("Aviso a los Navegantes en vigencia\n"), "text/plain", true),
            // --- Negativos: suplantacion de extension ---
            Arguments.of("ejecutable.pdf", executable(), "application/x-msdownload; format=pe", false),
            Arguments.of("script.png", text("<html><head><script>alert(1)</script></head><body></body></html>"), "text/html", false),
            Arguments.of("zip-plano.docx", zip("dato.txt", "contenido"), "application/zip", false),
            Arguments.of("pdf-disfrazado.docx", pdf(), "application/pdf", false)
        );
    }

    @ParameterizedTest(name = "{0} -> {2} (valido={3})")
    @MethodSource("fixtures")
    void detectsMimeFromContentAndKeepsValidationVerdict(String filename, byte[] content, String expectedMime, boolean expectedValid)
        throws IOException {
        final File file = Files.write(tempDir.resolve(filename), content).toFile();

        assertThat(FileUtils.getRealMimeType(file)).as("MIME detectado por contenido para %s", filename).isEqualTo(expectedMime);
        assertThat(fileUtils.validateMimeType(file)).as("veredicto validateMimeType para %s", filename).isEqualTo(expectedValid);
    }

    private static byte[] docx() throws IOException {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText("Advertencia Nautica");
            doc.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] xlsx() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("avisos").createRow(0).createCell(0).setCellValue("NAVAREA IV");
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] pptx() throws IOException {
        try (XMLSlideShow ppt = new XMLSlideShow(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ppt.createSlide();
            ppt.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] xls() throws IOException {
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("avisos").createRow(0).createCell(0).setCellValue("NAVAREA IV");
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] ole2(String entryName) throws IOException {
        try (POIFSFileSystem fs = new POIFSFileSystem(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            fs.createDocument(new ByteArrayInputStream(new byte[512]), entryName);
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }

    private static byte[] odf(String mimeType) throws IOException {
        final byte[] mimeBytes = mimeType.getBytes(StandardCharsets.US_ASCII);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream(); ZipOutputStream zip = new ZipOutputStream(out)) {
            final ZipEntry mimeEntry = new ZipEntry("mimetype");
            mimeEntry.setMethod(ZipEntry.STORED);
            mimeEntry.setSize(mimeBytes.length);
            mimeEntry.setCompressedSize(mimeBytes.length);
            final CRC32 crc = new CRC32();
            crc.update(mimeBytes);
            mimeEntry.setCrc(crc.getValue());
            zip.putNextEntry(mimeEntry);
            zip.write(mimeBytes);
            zip.closeEntry();
            putEntry(zip, "content.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<office:document-content xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\"/>");
            putEntry(zip, "META-INF/manifest.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<manifest:manifest xmlns:manifest=\"urn:oasis:names:tc:opendocument:xmlns:manifest:1.0\">"
                + "<manifest:file-entry manifest:full-path=\"/\" manifest:media-type=\"" + mimeType + "\"/></manifest:manifest>");
            zip.finish();
            return out.toByteArray();
        }
    }

    private static byte[] zip(String entryName, String content) throws IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream(); ZipOutputStream zip = new ZipOutputStream(out)) {
            putEntry(zip, entryName, content);
            zip.finish();
            return out.toByteArray();
        }
    }

    private static void putEntry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static byte[] gzip() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write("x;y;z\n10.5;-66.9;12\n".getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    private static byte[] tar() throws IOException {
        final byte[] content = "contenido".getBytes(StandardCharsets.UTF_8);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(out)) {
            final TarArchiveEntry entry = new TarArchiveEntry("dato.txt");
            entry.setSize(content.length);
            tar.putArchiveEntry(entry);
            tar.write(content);
            tar.closeArchiveEntry();
            tar.finish();
        }
        return out.toByteArray();
    }

    private static byte[] pdf() {
        return text("%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n"
            + "trailer\n<< /Root 1 0 R >>\n%%EOF\n");
    }

    private static byte[] image(String format) throws IOException {
        final BufferedImage img = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        img.setRGB(1, 1, 0x0033AA);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(img, format, out)).as("ImageIO soporta %s", format).isTrue();
        return out.toByteArray();
    }

    private static byte[] executable() {
        final byte[] exe = new byte[256];
        exe[0] = 'M';
        exe[1] = 'Z';
        // Desplazamiento a la cabecera PE (0x80) y firma "PE\0\0"
        exe[0x3C] = (byte) 0x80;
        exe[0x80] = 'P';
        exe[0x81] = 'E';
        return exe;
    }

    private static byte[] magic(byte[] header) {
        return Arrays.copyOf(header, 512);
    }

    private static byte[] text(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
