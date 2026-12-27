package fr.shom.ping.model.enums;

// PISAC (spec-009): formato de adjuntos en ingles para distribucion automatica externa por correo
public enum DistributionDeliveryFormat {
    PDF,
    S124,
    BOTH;

    public boolean includesPdf() {
        return this == PDF || this == BOTH;
    }

    public boolean includesS124() {
        return this == S124 || this == BOTH;
    }
}
