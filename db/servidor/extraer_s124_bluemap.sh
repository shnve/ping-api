#!/usr/bin/env bash
# =============================================================================================
# PISAC (spec-008 V11-10): extractor y verificador criptográfico S-100 Parte 15 / SECOM v1
# para validación visual externa de paquetes S-124 v2.0.0 (.ZIP) en BLUEMAP.
#
# Uso:
#   BASE_URL="https://192.168.2.182" HOST_HEADER="pisac.shn.gob.ve" \
#     bash ping-api/db/servidor/extraer_s124_bluemap.sh [service_instance_id] [data_reference_uuid] [directorio_salida]
#
# Ejemplo rápido desde estación Linux/WSL o desde el propio 192.168.2.182:
#   bash extraer_s124_bluemap.sh
#   bash extraer_s124_bluemap.sh advertencia_costera_ve_es "" /tmp/bluemap_s124
# =============================================================================================
set -Eeuo pipefail

BASE_URL="${BASE_URL:-https://192.168.2.182}"
HOST_HEADER="${HOST_HEADER:-pisac.shn.gob.ve}"
REQ_INSTANCE="${1:-${SERVICE_INSTANCE_ID:-}}"
DATA_REFERENCE="${2:-${DATA_REFERENCE:-}}"
OUT_DIR="${3:-${OUT_DIR:-/tmp/bluemap_certificacion_v1.1.0}}"

for cmd in curl jq openssl unzip base64 xxd; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "ERROR: falta el utilitario requerido '$cmd'." >&2
    exit 1
  fi
done

mkdir -p "${OUT_DIR}"
CURL_OPTS=(-skf -H "Host: ${HOST_HEADER}" -H "Accept: application/json")

CANDIDATE_INSTANCES=()
if [[ -n "${REQ_INSTANCE}" ]]; then
  CANDIDATE_INSTANCES=("${REQ_INSTANCE}")
else
  CANDIDATE_INSTANCES=(
    "advertencia_costera_ve_es"
    "advertencia_local_ve_es"
    "advertencia_costera_ve_en"
    "advertencia_local_ve_en"
  )
fi

SELECTED_INSTANCE=""
SUMMARY_JSON="${OUT_DIR}/03_summary.json"

echo "=== [1/5] Descubrimiento SECOM v1 en ${BASE_URL} (Host: ${HOST_HEADER}) ==="
for inst in "${CANDIDATE_INSTANCES[@]}"; do
  PING_BODY=$(curl "${CURL_OPTS[@]}" "${BASE_URL}/secom/${inst}/v1/ping" || true)
  if [[ "${PING_BODY}" != "{}" ]]; then
    echo "  [aviso] /secom/${inst}/v1/ping no devolvió '{}' (respuesta: ${PING_BODY:-error})"
    continue
  fi

  CAP_JSON="${OUT_DIR}/02_capability_${inst}.json"
  curl "${CURL_OPTS[@]}" "${BASE_URL}/secom/${inst}/v1/capability" -o "${CAP_JSON}"
  GET_SUMMARY_FLAG=$(jq -r '.capability[0].implementedInterfaces.getSummary' "${CAP_JSON}")
  PROD_TYPE=$(jq -r '.capability[0].dataProductType' "${CAP_JSON}")
  if [[ "${GET_SUMMARY_FLAG}" != "true" || "${PROD_TYPE}" != "S124" ]]; then
    echo "ERROR: /v1/capability inválido en ${inst} (getSummary=${GET_SUMMARY_FLAG}, product=${PROD_TYPE})" >&2
    exit 1
  fi

  curl "${CURL_OPTS[@]}" "${BASE_URL}/secom/${inst}/v1/object/summary" -o "${SUMMARY_JSON}"
  TOTAL_ITEMS=$(jq -r '.pagination.totalItems // 0' "${SUMMARY_JSON}")
  echo "  OK ${inst}: /v1/ping={} | /v1/capability(getSummary=true, S124) | /v1/object/summary totalItems=${TOTAL_ITEMS}"
  if (( TOTAL_ITEMS > 0 )); then
    SELECTED_INSTANCE="${inst}"
    break
  fi
done

if [[ -z "${SELECTED_INSTANCE}" ]]; then
  echo "ERROR: ninguna instancia SECOM evaluada tiene avisos S-124 publicados en vigencia (totalItems=0)." >&2
  echo "Publique y apruebe al menos una advertencia náutica en ${BASE_URL} antes de extraer el paquete para BLUEMAP." >&2
  exit 1
fi

if [[ -z "${DATA_REFERENCE}" ]]; then
  DATA_REFERENCE=$(jq -r '.summaryObject[0].dataReference' "${SUMMARY_JSON}")
fi
INFO_ID=$(jq -r --arg ref "${DATA_REFERENCE}" '.summaryObject[] | select(.dataReference == $ref) | .info_identifier' "${SUMMARY_JSON}" | head -n 1)
if [[ -z "${INFO_ID}" || "${INFO_ID}" == "null" ]]; then
  INFO_ID="S124_EXCHANGE_SET_${DATA_REFERENCE}"
fi

echo "=== [2/5] Descarga de sobre firmado SECOM /v1/object (instancia=${SELECTED_INSTANCE}, dataReference=${DATA_REFERENCE}) ==="
OBJECT_JSON="${OUT_DIR}/04_object_${INFO_ID}.json"
curl "${CURL_OPTS[@]}" "${BASE_URL}/secom/${SELECTED_INSTANCE}/v1/object?dataReference=${DATA_REFERENCE}" -o "${OBJECT_JSON}"

COMPRESSION_FLAG=$(jq -r '.dataResponseObject[0].exchangeMetadata.compressionFlag' "${OBJECT_JSON}")
PROTECTION_FLAG=$(jq -r '.dataResponseObject[0].exchangeMetadata.dataProtection' "${OBJECT_JSON}")
SIG_ALG=$(jq -r '.dataResponseObject[0].exchangeMetadata.digitalSignatureReference' "${OBJECT_JSON}")
THUMBPRINT=$(jq -r '.dataResponseObject[0].exchangeMetadata.digitalSignatureValue.publicRootCertificateThumbprint' "${OBJECT_JSON}")

echo "  compressionFlag=${COMPRESSION_FLAG} | dataProtection=${PROTECTION_FLAG} | digitalSignatureReference=${SIG_ALG}"
echo "  publicRootCertificateThumbprint=${THUMBPRINT}"

if [[ "${COMPRESSION_FLAG}" != "false" || "${PROTECTION_FLAG}" != "false" ]]; then
  echo "ERROR: metadatos SECOM fuera de perfil S-124 sin cifrado/compresión adicional." >&2
  exit 1
fi

RAW_STAGE="${OUT_DIR}/${INFO_ID}.stage.bin"
ZIP_PATH="${OUT_DIR}/${INFO_ID}.ZIP"
jq -r '.dataResponseObject[0].data' "${OBJECT_JSON}" | base64 -d > "${RAW_STAGE}"
MAGIC_HEX=$(xxd -p -l 4 "${RAW_STAGE}")
if [[ "${MAGIC_HEX}" == "504b0304" ]]; then
  mv "${RAW_STAGE}" "${ZIP_PATH}"
else
  base64 -d "${RAW_STAGE}" > "${ZIP_PATH}"
  rm -f "${RAW_STAGE}"
fi

ZIP_MAGIC=$(xxd -p -l 4 "${ZIP_PATH}")
if [[ "${ZIP_MAGIC}" != "504b0304" ]]; then
  echo "ERROR: el contenido extraído no posee cabecera ZIP válida (magic=${ZIP_MAGIC})." >&2
  exit 1
fi

echo "=== [3/5] Verificación criptográfica del sobre SECOM (ECDSA P-384 sobre bytes crudos del .ZIP) ==="
SECOM_CERT_PEM="${OUT_DIR}/${INFO_ID}_secom_cert.pem"
SECOM_PUBKEY_PEM="${OUT_DIR}/${INFO_ID}_secom_pubkey.pem"
SECOM_SIG_DER="${OUT_DIR}/${INFO_ID}_secom.sig.der"

{
  echo "-----BEGIN CERTIFICATE-----"
  jq -r '.dataResponseObject[0].exchangeMetadata.digitalSignatureValue.publicCertificate' "${OBJECT_JSON}" | fold -w 64
  echo "-----END CERTIFICATE-----"
} > "${SECOM_CERT_PEM}"

openssl x509 -in "${SECOM_CERT_PEM}" -noout -subject -issuer -dates
openssl x509 -in "${SECOM_CERT_PEM}" -pubkey -noout > "${SECOM_PUBKEY_PEM}"
jq -r '.dataResponseObject[0].exchangeMetadata.digitalSignatureValue.digitalSignature' "${OBJECT_JSON}" | xxd -r -p > "${SECOM_SIG_DER}"
openssl dgst -sha384 -verify "${SECOM_PUBKEY_PEM}" -signature "${SECOM_SIG_DER}" "${ZIP_PATH}"

echo "=== [4/5] Extracción e inspección del S-100 Exchange Set (${ZIP_PATH}) ==="
UNPACK_DIR="${OUT_DIR}/unpacked_${INFO_ID}"
rm -rf "${UNPACK_DIR}"
mkdir -p "${UNPACK_DIR}"
unzip -q "${ZIP_PATH}" -d "${UNPACK_DIR}"

CATALOG_XML="${UNPACK_DIR}/S100_ROOT/CATALOG.XML"
CATALOG_SIGN="${UNPACK_DIR}/S100_ROOT/CATALOG.SIGN"
GML_FILE=$(find "${UNPACK_DIR}/S100_ROOT/S-124/DATASET_FILES" -maxdepth 1 -type f -name '124VE00*.gml' | head -n 1)

if [[ ! -f "${CATALOG_XML}" || ! -f "${CATALOG_SIGN}" || -z "${GML_FILE}" ]]; then
  echo "ERROR: estructura S100_ROOT incompleta dentro de ${ZIP_PATH}." >&2
  find "${UNPACK_DIR}" -maxdepth 4 >&2
  exit 1
fi

echo "  CATALOG.XML : ${CATALOG_XML}"
echo "  CATALOG.SIGN: ${CATALOG_SIGN}"
echo "  GML S-124   : ${GML_FILE}"

grep -o '<XC:version>[^<]*</XC:version>' "${CATALOG_XML}" | head -n 1
grep -o '<XC:issueDate>[^<]*</XC:issueDate>' "${CATALOG_XML}" | head -n 1

echo "=== [5/5] Verificación criptográfica S-100 Parte 15 (CATALOG.SIGN y firma DER del .gml) ==="
S100_CERT_PEM="${OUT_DIR}/${INFO_ID}_s100_cert.pem"
S100_PUBKEY_PEM="${OUT_DIR}/${INFO_ID}_s100_pubkey.pem"
CAT_SIG_DER="${OUT_DIR}/${INFO_ID}_catalog.sig.der"
GML_SIG_DER="${OUT_DIR}/${INFO_ID}_dataset.sig.der"

S100_CERT_B64=$(sed -n 's/.*<S100SE:certificate[^>]*>\([^<]*\)<\/S100SE:certificate>.*/\1/p' "${CATALOG_XML}" | head -n 1 | tr -d ' \r\n')
{
  echo "-----BEGIN CERTIFICATE-----"
  echo "${S100_CERT_B64}" | fold -w 64
  echo "-----END CERTIFICATE-----"
} > "${S100_CERT_PEM}"

openssl x509 -in "${S100_CERT_PEM}" -noout -subject -issuer -dates
openssl x509 -in "${S100_CERT_PEM}" -pubkey -noout > "${S100_PUBKEY_PEM}"

sed -n 's/.*<S100SE:digitalSignature[^>]*>\([^<]*\)<\/S100SE:digitalSignature>.*/\1/p' "${CATALOG_SIGN}" \
  | head -n 1 | tr -d ' \r\n' | base64 -d > "${CAT_SIG_DER}"
openssl dgst -sha384 -verify "${S100_PUBKEY_PEM}" -signature "${CAT_SIG_DER}" "${CATALOG_XML}"

sed -n 's/.*<S100SE:S100_SE_DigitalSignature[^>]*>\([^<]*\)<\/S100SE:S100_SE_DigitalSignature>.*/\1/p' "${CATALOG_XML}" \
  | head -n 1 | tr -d ' \r\n' | base64 -d > "${GML_SIG_DER}"
openssl dgst -sha384 -verify "${S100_PUBKEY_PEM}" -signature "${GML_SIG_DER}" "${GML_FILE}"

echo ""
echo "CERTIFICACIÓN CRIPTOGRÁFICA S-100 PARTE 15 + SECOM v1 COMPLETADA CON ÉXITO."
echo "Paquete .ZIP listo para abrir en BLUEMAP: ${ZIP_PATH}"
ls -lh "${ZIP_PATH}"
