package fr.shom.ping.model;

import fr.shom.ping.model.enums.DistributionDeliveryFormat;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;

// PISAC (spec-009): destinatario institucional o externo de distribucion automatica por correo (PDF / S-124 en ingles)
@Entity
@Table(name = "distribution_recipient")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DistributionRecipient implements Serializable {

    @Serial
    private static final long serialVersionUID = 7182936451092837412L;

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "email", nullable = false, unique = true, length = 255)
    private String email;

    @Enumerated(EnumType.STRING)
    @Column(name = "delivery_format", nullable = false, length = 16)
    private DistributionDeliveryFormat deliveryFormat;

    @Column(name = "active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "created_at_utc", nullable = false, updatable = false)
    private Instant createdAtUtc;

    @Column(name = "updated_at_utc", nullable = false)
    private Instant updatedAtUtc;

    @Column(name = "created_by", length = 255)
    private String createdBy;

    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(
        name = "distribution_recipient_serie",
        joinColumns = @JoinColumn(name = "recipient_id"),
        inverseJoinColumns = @JoinColumn(name = "serie_id")
    )
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    @Builder.Default
    private Set<Serie> series = new LinkedHashSet<>();

    @PrePersist
    public void prePersist() {
        if (this.id == null) {
            this.id = UUID.randomUUID();
        }
        final Instant now = Instant.now();
        if (this.createdAtUtc == null) {
            this.createdAtUtc = now;
        }
        if (this.updatedAtUtc == null) {
            this.updatedAtUtc = now;
        }
    }
}
