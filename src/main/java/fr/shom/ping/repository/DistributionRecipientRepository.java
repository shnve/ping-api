package fr.shom.ping.repository;

import fr.shom.ping.model.DistributionRecipient;
import fr.shom.ping.model.enums.DistributionDeliveryFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

// PISAC (spec-009): repositorio JPA de destinatarios de distribucion automatica por correo
@Repository
public interface DistributionRecipientRepository extends JpaRepository<DistributionRecipient, UUID> {

    boolean existsByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCaseAndIdNot(String email, UUID id);

    @Query("""
        SELECT DISTINCT r
        FROM DistributionRecipient r
        JOIN r.series s
        WHERE r.active = true AND s.id = :serieId
        ORDER BY r.email ASC
        """)
    List<DistributionRecipient> findActiveBySerieId(@Param("serieId") UUID serieId);

    @Query("""
        SELECT r
        FROM DistributionRecipient r
        WHERE (:active IS NULL OR r.active = :active)
          AND (:deliveryFormat IS NULL OR r.deliveryFormat = :deliveryFormat)
          AND (
                :searchPattern IS NULL
                OR LOWER(r.name) LIKE :searchPattern
                OR LOWER(r.email) LIKE :searchPattern
              )
        ORDER BY r.name ASC, r.email ASC
        """)
    Page<DistributionRecipient> findFiltered(
        @Param("searchPattern") String searchPattern,
        @Param("active") Boolean active,
        @Param("deliveryFormat") DistributionDeliveryFormat deliveryFormat,
        Pageable pageable
    );
}
