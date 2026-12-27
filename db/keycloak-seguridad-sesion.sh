#!/usr/bin/env bash
# =====================================================================================================================
# PISAC - Seguridad de sesión y de acceso en Keycloak (realms ping-pro y ping-public)
#
#   - Inactividad máxima: 10 min (ping-pro, operadores SHN) y 30 min (ping-public).
#   - Duración máxima de la sesión: 8 h (ping-pro) y 12 h (ping-public). Token de acceso: 5 min.
#   - Rotación del token de renovación (cada token de renovación sirve una sola vez).
#   - Protección contra fuerza bruta: bloqueo temporal tras 5 intentos fallidos (espera creciente, máx. 15 min).
#   - Política de contraseñas: 10 caracteres, mayúscula, minúscula, número y símbolo; distinta del usuario y del
#     correo; no repetir las 5 últimas.
#   - PKCE (S256) obligatorio en el cliente ping-web.
#   - Enlaces de un solo uso pedidos por el usuario: verificar correo 24 h y restablecer contraseña 30 min
#     (Keycloak trae 5 min para ambos; un usuario que se registraba y no abría el correo a tiempo quedaba bloqueado).
#   - Nombre visible del remitente SMTP (si el realm ya tiene smtpServer.from configurado): por defecto
#     «PISAC - SHOMAR Venezuela» (sobrescribible con KC_SMTP_DISPLAY_NAME, p. ej. «PISAC - SHOMAR Venezuela (DEV)»).
#
# El portal (ping-web) aplica la misma inactividad: avisa 2 min antes y cierra la sesión (ver session-activity.service.ts).
# Si se cambian los tiempos aquí, cambiar también environment.keycloak.idleTimeoutMinutes en ping-web.
#
# Idempotente: se puede ejecutar varias veces. Uso (en el servidor, desde ping-api/db):
#   KC_ADMIN_PASSWORD='***' ./keycloak-seguridad-sesion.sh                                                     # producción
#   KC_ADMIN_PASSWORD='***' KC_SMTP_DISPLAY_NAME='PISAC - SHOMAR Venezuela (DEV)' ./keycloak-seguridad-sesion.sh # desarrollo
#   KC_ADMIN_PASSWORD='***' ./keycloak-seguridad-sesion.sh otro_contenedor
# =====================================================================================================================
set -euo pipefail

CONTAINER="${1:-ping_keycloak}"
KC_ADMIN="${KC_ADMIN:-admin}"
: "${KC_ADMIN_PASSWORD:?Defina KC_ADMIN_PASSWORD con la contraseña del administrador de Keycloak}"
KCADM=(docker exec -i "$CONTAINER" /opt/keycloak/bin/kcadm.sh)

PASSWORD_POLICY='length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and regexPattern(^[A-Za-z0-9!@#$%^&*\x28\x29_=+.,?-]{10,128}$) and notUsername(undefined) and notEmail(undefined) and passwordHistory(5) and passwordBlacklist(pisac-blacklist.txt)'
VERIFY_EMAIL_LIFESPAN=86400        # 24 h
RESET_CREDENTIALS_LIFESPAN=1800    # 30 min
KC_SMTP_DISPLAY_NAME="${KC_SMTP_DISPLAY_NAME:-PISAC - SHOMAR Venezuela}"

KC_SERVER_URL="${KC_SERVER_URL:-http://localhost:8080/auth}"
"${KCADM[@]}" config credentials --server "$KC_SERVER_URL" --realm master --user "$KC_ADMIN" --password "$KC_ADMIN_PASSWORD"

# PISAC (spec-002 V11-15): lista negra offline (sin consultar HIBP) instalada de forma idempotente en el contenedor.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BLACKLIST_TARGET=/opt/keycloak/data/password-blacklists/pisac-blacklist.txt
# PISAC (spec-006 D-7): si la lista negra está montada :ro (docker-compose.prod.yml / docker-compose.keycloak-prod.yml),
# no se copia (docker cp fallaría contra un montaje de solo lectura y set -e abortaría el script). La detección se hace
# desde el host: la imagen UBI-micro de Keycloak no garantiza grep dentro del contenedor.
if docker inspect -f '{{range .Mounts}}{{println .Destination}}{{end}}' "$CONTAINER" | grep -qx "$BLACKLIST_TARGET"; then
  echo ">> Lista negra montada en solo lectura en $CONTAINER; se omite docker cp"
else
  # Respaldo seguro (contenedor sin el montaje): copia idempotente como en spec-002
  echo ">> Lista negra no montada en $CONTAINER; se copia con docker cp"
  docker exec -i -u 0 "$CONTAINER" mkdir -p /opt/keycloak/data/password-blacklists
  docker cp "$SCRIPT_DIR/keycloak-password-blacklist.txt" "$CONTAINER:$BLACKLIST_TARGET"
fi

for REALM in ping-pro ping-public; do
  if [ "$REALM" = "ping-pro" ]; then IDLE=600; MAX=28800; else IDLE=1800; MAX=43200; fi
  echo ">> $REALM: inactividad ${IDLE}s, máximo ${MAX}s, fuerza bruta, política de contraseñas y rotación de tokens"
  "${KCADM[@]}" update "realms/$REALM" \
    -s ssoSessionIdleTimeout=$IDLE \
    -s ssoSessionMaxLifespan=$MAX \
    -s accessTokenLifespan=300 \
    -s revokeRefreshToken=true \
    -s refreshTokenMaxReuse=0 \
    -s bruteForceProtected=true \
    -s permanentLockout=false \
    -s failureFactor=5 \
    -s waitIncrementSeconds=60 \
    -s maxFailureWaitSeconds=900 \
    -s maxDeltaTimeSeconds=43200 \
    -s minimumQuickLoginWaitSeconds=60 \
    -s quickLoginCheckMilliSeconds=1000 \
    -s "passwordPolicy=$PASSWORD_POLICY"

  CLIENT_ID=$("${KCADM[@]}" get clients -r "$REALM" -q clientId=ping-web --fields id --format csv --noquotes | tr -d '\r')
  echo ">> $REALM: PKCE S256 en ping-web ($CLIENT_ID)"
  echo '{"attributes":{"pkce.code.challenge.method":"S256"}}' | "${KCADM[@]}" update "clients/$CLIENT_ID" -r "$REALM" -f - --merge

  # PISAC (spec-002 V11-15): fullScopeAllowed=false en ping-web y ping-admin (scopes minimos en los JWT).
  # Antes de apagarlo se mapean los roles necesarios para no vaciar resource_access (idempotente).
  API_ID=$("${KCADM[@]}" get clients -r "$REALM" -q clientId=ping-api --fields id --format csv --noquotes | tr -d '\r')
  ADMIN_ID=$("${KCADM[@]}" get clients -r "$REALM" -q clientId=ping-admin --fields id --format csv --noquotes | tr -d '\r')
  RM_ID=$("${KCADM[@]}" get clients -r "$REALM" -q clientId=realm-management --fields id --format csv --noquotes | tr -d '\r')
  if [ -n "$API_ID" ] && [ -n "$CLIENT_ID" ]; then
    echo ">> $REALM: scope-mappings ping-api -> ping-web (functional-admin, service-user) y fullScopeAllowed=false"
    for ROLE in functional-admin service-user; do
      ROLE_JSON=$("${KCADM[@]}" get "clients/$API_ID/roles/$ROLE" -r "$REALM" 2>/dev/null || true)
      if [ -n "$ROLE_JSON" ]; then
        echo "[$ROLE_JSON]" | "${KCADM[@]}" create "clients/$CLIENT_ID/scope-mappings/clients/$API_ID" -r "$REALM" -f -
      fi
    done
    "${KCADM[@]}" update "clients/$CLIENT_ID" -r "$REALM" -s fullScopeAllowed=false
  fi
  if [ -n "$ADMIN_ID" ] && [ -n "$RM_ID" ]; then
    echo ">> $REALM: scope-mappings realm-management -> ping-admin y fullScopeAllowed=false"
    SA_ID=$("${KCADM[@]}" get "clients/$ADMIN_ID/service-account-user" -r "$REALM" --fields id --format csv --noquotes 2>/dev/null | tr -d '\r' || true)
    if [ -n "$SA_ID" ]; then
      "${KCADM[@]}" get "users/$SA_ID/role-mappings/clients/$RM_ID/composite" -r "$REALM" \
        | "${KCADM[@]}" create "clients/$ADMIN_ID/scope-mappings/clients/$RM_ID" -r "$REALM" -f -
      "${KCADM[@]}" update "clients/$ADMIN_ID" -r "$REALM" -s fullScopeAllowed=false
    else
      echo "!! $REALM: ping-admin sin service account; se omite scope-mappings y fullScopeAllowed=false para no vaciar sus roles"
    fi
  fi

  # Vigencia de los enlaces de un solo uso que pide el propio usuario (por defecto Keycloak: 5 min para todos).
  # Verificar correo (registro público): 24 h; restablecer contraseña: 30 min. Los de administración (alta de usuario
  # institucional) siguen en 12 h. El texto «expira en ...» de los correos toma el valor solo.
  echo ">> $REALM: enlaces de verificación de correo 24 h y de restablecer contraseña 30 min"
  echo "{\"attributes\":{\"actionTokenGeneratedByUserLifespan.verify-email\":\"$VERIFY_EMAIL_LIFESPAN\",\"actionTokenGeneratedByUserLifespan.reset-credentials\":\"$RESET_CREDENTIALS_LIFESPAN\"}}" \
    | "${KCADM[@]}" update "realms/$REALM" -f - --merge

  # PISAC: mantener alineado el nombre institucional del remitente SMTP (From y Reply-To) sin tocar credenciales SMTP
  # ni crear un bloque smtpServer incompleto en entornos locales donde el correo aún no se ha configurado.
  SMTP_FROM_CHECK=$("${KCADM[@]}" get "realms/$REALM" --fields smtpServer 2>/dev/null | grep -E '"from"\s*:' || true)
  if [ -n "$SMTP_FROM_CHECK" ]; then
    echo ">> $REALM: remitente SMTP -> $KC_SMTP_DISPLAY_NAME"
    "${KCADM[@]}" update "realms/$REALM" \
      -s "smtpServer.fromDisplayName=$KC_SMTP_DISPLAY_NAME" \
      -s "smtpServer.replyToDisplayName=$KC_SMTP_DISPLAY_NAME"
  fi
done

echo ">> Listo. Verificación:"
for REALM in ping-pro ping-public; do
  "${KCADM[@]}" get "realms/$REALM" --fields ssoSessionIdleTimeout,ssoSessionMaxLifespan,revokeRefreshToken,bruteForceProtected,failureFactor,passwordPolicy
  "${KCADM[@]}" get "realms/$REALM" | grep -E 'actionTokenGeneratedByUserLifespan\.|"fromDisplayName"|"replyToDisplayName"' || true
done
