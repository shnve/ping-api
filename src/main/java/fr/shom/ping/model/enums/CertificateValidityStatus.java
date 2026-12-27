package fr.shom.ping.model.enums;

// PISAC (spec-005 V11-09): estado de vigencia publica X.509 de un certificado en el almacen activo
public enum CertificateValidityStatus {
    VALID,
    EXPIRING_SOON,
    EXPIRED,
    NOT_YET_VALID,
    MISSING
}
