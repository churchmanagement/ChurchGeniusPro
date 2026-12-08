package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.SmsInboxMessage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SmsInboxMessageRepository extends JpaRepository<SmsInboxMessage, Long> {

    List<SmsInboxMessage> findByAppClientIdAndPhoneNumberOrderByCreatedAtAscIdAsc(String appClientId, String phoneNumber);

    boolean existsByProviderSid(String providerSid);

    boolean existsByAppClientIdAndPhoneNumberAndDirection(String appClientId, String phoneNumber, String direction);
}
