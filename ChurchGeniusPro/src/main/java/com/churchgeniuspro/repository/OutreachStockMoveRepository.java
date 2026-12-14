package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.OutreachStockMove;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OutreachStockMoveRepository extends JpaRepository<OutreachStockMove, Long> {
    List<OutreachStockMove> findByAppClientIdOrderByMovedOnDescIdDesc(String appClientId);
    List<OutreachStockMove> findByAppClientIdAndDistributionId(String appClientId, Long distributionId);
    Optional<OutreachStockMove> findByIdAndAppClientId(Long id, String appClientId);
    long countByAppClientIdAndItemId(String appClientId, Long itemId);
}
