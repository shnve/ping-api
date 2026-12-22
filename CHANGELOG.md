# Registro de Cambios (CHANGELOG) — `ping-api` (PISAC)

> **Aviso de atribución y modificaciones conforme al Artículo 5 de la licencia EUPL v1.2:**
> Este componente forma parte de **PISAC** (*Plataforma de Información de Seguridad Acuática*) y constituye una obra derivada del proyecto de código abierto **PING** (`shom-fr/ping-api`), cuyos derechos de autor originales pertenecen a **© Shom (*Service Hydrographique et Océanographique de la Marine*, Francia), 2020–2025**, distribuido bajo la **Licencia Pública de la Unión Europea (EUPL v1.2)**.
> Las modificaciones posteriores documentadas en este archivo han sido desarrolladas e integradas por **SHOMAR Venezuela** (*Servicio de Hidrografía, Oceanografía, Meteorología y Cartografiado Náutico*), conservando intactos el espacio de nombres `fr.shom.ping`, los avisos de autoría originales y las condiciones de distribución de la licencia **EUPL v1.2**.

Nota sobre numeración de artefacto: `pom.xml` conserva `<version>0.36.2</version>` para mantener invariable el nombre del binario ejecutable (`ping-api-0.36.2.jar`) en las unidades `systemd` y procedimientos de despliegue sin compilación en producción; el versionado institucional de lanzamiento se controla mediante etiquetas Git anotadas (`v1.1.0`) y este registro.

---

## [v1.1.0] — 2026-12-21 *(Modificaciones de SHOMAR Venezuela)*

### Interoperabilidad OHI S-100 Parte 15 y SECOM v1 (IEC 63173-2)
- **Descubrimiento ligero y filtros espaciales/temporales (`spec-004`):** implementación de `GET /secom/{serviceInstanceId}/v1/object/summary` (`SummaryObject` sin carga útil `.ZIP`), activación de `getSummary: true` en `/v1/capability`, serialización JSON limpia de `PingResponseObject` en `/v1/ping`, y filtrado espacial WKT (`EPSG:4326`, orden longitud/latitud) y temporal UTC (`validFrom`, `validTo`) delegado a PostGIS con parámetros enlazados y límites anti-DoS.
- **Gobernanza criptográfica OHI, rotación en caliente y bitácora (`spec-005`):** incorporación de `GET /admin-api/secom/certificates-status`, re-firma masiva atómica `POST /admin-api/secom/resign-published` mediante directorios temporales `.staging-*` fuera de transacciones largas, y tabla de auditoría `s100_signature_audit_log` consultable vía `GET /admin-api/secom/signature-audit` (restringidos exclusivamente a `functional-admin`).
- **Certificación cruzada automatizada (`spec-008`):** incorporación de la suite `S100SecomCertificationTest` (validación integral de contratos SECOMLib, cadenas X.509 ECDSA P-384 `secp384r1`, firmas `SHA2_384_WITH_ECDSA` y `SHA384withECDSA`, `<XC:version>2.0.0</XC:version>`, `<XC:issueDate>` en UTC y rotación de keystore) junto con el utilitario `db/servidor/extraer_s124_bluemap.sh`.
- **Distribución automática internacional por correo en inglés (`spec-009`):** API administrativa CRUD `/admin-api/distribution-recipients` exclusiva para `functional-admin`, migración aditiva `db.schemes-shomar-distribution-recipients.xml`, generación en servidor de boletines PDF en inglés (`WarningEnglishPdfService` con `iText 8.0.2`, código QR, captura WMS local `STYLES=raster` / `cartografia_ve_pdf` y *fallback* esquemático Java2D headless), plantilla institucional con pie SOLAS en inglés y despacho asíncrono post-commit (`AFTER_COMMIT` sobre pool dedicado sin interferir con `applicationTaskExecutor`) adjuntando PDF y/o `124VE00*E.ZIP` en `PUBLISHED` y boletín PDF de cancelación en `CANCELLED`.

### Seguridad Defensiva, Perímetro y Resiliencia Operativa
- **Endurecimiento de API, BD y correo (`spec-002`):** desactivación por defecto de rutas heredadas `/internal/**`, validación anti-SSRF con bloqueo de rangos privados/link-local en verificación de enlaces, configuración de `statement_timeout` (`30 s`) y `connection-timeout` en HikariCP, y reintentos resilientes por mensaje en notificaciones SMTP vía Kafka.
- **Política reforzada de contraseñas y sesión en Keycloak (`spec-002`, `spec-006`):** ajuste de `db/keycloak-seguridad-sesion.sh` con `fullScopeAllowed=false`, expresión regular estricta (`10–128` caracteres) y lista de bloqueo `keycloak-password-blacklist.txt` montada en solo lectura (`:ro`).
- **Validación estricta de idiomas obligatorios en advertencias:** cierre de vector `NullPointerException` en `S124v2Util` y validación obligatoria de texto no vacío para todos los `mandatoryLanguages` de la serie en `WarningAdminService` antes de solicitar aprobación o publicar, incluso cuando existan `typeDetails`.

### Parches CVE, Higiene de Artefacto y DevSecOps
- **Actualización de dependencias y cabeceras HTTP (`spec-006`):** actualización a Spring Boot `3.4.13`, Apache Tomcat `10.1.59`, Jackson BOM `2.18.11`, PostgreSQL JDBC `42.7.12`, Apache Tika `3.2.3`, Bouncy Castle `jdk18on` `1.86`, `snappy-java` `1.1.10.9`, `owasp-java-html-sanitizer` `20260101.1`, `jsoup` `1.23.2` y `junrar` `7.6.1`; exclusión de `querydsl-apt` y `querydsl-codegen` de `BOOT-INF/lib/`; escritura *eager* de cabeceras de seguridad en Spring Security coordinada con `proxy_hide_header` en `db/servidor/nginx-seguridad.conf`.
- **Fijación inmutable de contenedores (`spec-006`):** fijación por *digest* `@sha256` en `db/docker-compose.prod.yml`, `db/docker-compose.keycloak-prod.yml` y `clamav/docker-compose.yml` (Keycloak `26.8.2`, GeoServer `3.0.2`, PostGIS, PostgreSQL `16`, ClamAV `1.5`, Kafka, ZooKeeper y LibreTranslate).
- **Integración continua y SBOM (`spec-007`):** flujo `.github/workflows/ci.yml` con escaneo de secretos `gitleaks` (`v8.24.2`), ejecución de pruebas unitarias en UTC y generación de inventario **SBOM CycloneDX 1.6** (`target/bom.json`, perfil Maven `-Psbom`).

### Identidad Institucional y Onboarding (`v1.0.4` – `v1.0.5`)
- **Identidad visual y onboarding profesional:** alineación de marca institucional y remitente SMTP a **SHOMAR Venezuela** y envío automatizado de manual operativo institucional tras la validación del correo electrónico de usuarios profesionales elegibles.

---

## [v1.0.2] — 2026-11-26 *(Línea base productiva inicial de SHOMAR Venezuela sobre PING 0.36.2)*

- Adaptación integral al estándar **OHI S-124 v2.0.0** (*Navigational Warnings*) y catálogo **S-100 Parte 15** con firmas digitales **ECDSA P-384** (`secp384r1`, `SHA384withECDSA` y `SHA2_384_WITH_ECDSA` en SECOM v1).
- Flujo obligatorio de aprobación de cuatro ojos (`SERVICE_APPROVER` distinto del solicitante) para publicación y cancelación de advertencias náuticas.
- Procesamiento de cartografía náutica oficial hacia Cloud Optimized GeoTIFF (`EPSG:3395`) con GDAL nativo y publicación automática en GeoServer (`cartografia_ve` y `cartografia_ve_pdf`), junto con endpoint `/api/cartography/band-extents`.
- Sistema automatizado de respaldos diarios cifrados asimétricamente con `age` (`db/respaldos/pisac-respaldo.sh`) y PostgreSQL 16 dedicado para Keycloak.
- Bilingüismo oficial Español (`es`, terminología náutica *"en vigencia"*) / Inglés (`en`) y documentación OpenAPI pública segmentada (`/v3/api-docs/datos` y `/v3/api-docs/datos-en`).
