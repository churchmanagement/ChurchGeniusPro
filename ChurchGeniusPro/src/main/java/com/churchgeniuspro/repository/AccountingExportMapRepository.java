package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.AccountingExportMap;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AccountingExportMapRepository extends JpaRepository<AccountingExportMap, Long> {

    /** Every mapping line of one church for one export format. */
    List<AccountingExportMap> findByAppClientIdAndTarget(String appClientId, String target);
}
