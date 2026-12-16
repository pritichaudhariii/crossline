package dev.crossline.alerts;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface PriceAlertRepository extends JpaRepository<PriceAlert, Long> {
    List<PriceAlert> findByUserIdOrderById(long userId);

    long countByUserId(long userId);

    long deleteByIdAndUserId(long id, long userId);
}
