package com.churchgeniuspro.textinbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/** Deletes inbox texts older than twelve months, daily at 3:20 a.m. Central (2026-12-08). */
@Service
public class TextInboxRetentionScheduler {

    private static final Logger log = LoggerFactory.getLogger(TextInboxRetentionScheduler.class);

    private final TextInboxService service;

    @Value("${textinbox.retention.enabled:true}")
    boolean enabled = true;

    public TextInboxRetentionScheduler(TextInboxService service) { this.service = service; }

    @Scheduled(cron = "${scheduler.job.text-inbox-retention:0 20 3 * * *}", zone = "America/Chicago")
    public void run() {
        if (!enabled) return;
        try {
            int n = service.purge(LocalDateTime.now());
            if (n > 0) log.info("Text inbox retention: removed {} message(s) older than {} months", n, TextInboxService.RETENTION_MONTHS);
        } catch (Exception e) {
            log.warn("Text inbox retention failed ({})", e.getClass().getSimpleName());
        }
    }
}
