package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.OutreachStockItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OutreachStockItemRepository extends JpaRepository<OutreachStockItem, Long> {
    List<OutreachStockItem> findByAppClientIdOrderByNameAsc(String appClientId);
    Optional<OutreachStockItem> findByIdAndAppClientId(Long id, String appClientId);
}
