package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * A team member going on a mission trip, with their fundraising goal and what has come in
 * (2026-12-13). New table. These are the church's own team members, not people being helped.
 */
@Data
@Entity
@Table(name = "mission_trip_participant")
public class MissionTripParticipant {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    @Column(name = "trip_id", nullable = false)
    private Long tripId;

    @Column(name = "name", nullable = false, length = 150)
    private String name;

    @Column(name = "goal_amount", precision = 12, scale = 2)
    private BigDecimal goalAmount;

    @Column(name = "raised_amount", precision = 12, scale = 2)
    private BigDecimal raisedAmount;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
