package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * A song's chord chart and CCLI details (2026-12-08). One row per church and song title.
 *
 * <p>Worship set lists ({@code worship_song}) hold song titles as text, so a chart is matched
 * to a set-list line by {@link #titleKey} — the title in lower case with spaces collapsed —
 * and neither {@code worship_song} nor the Song Book's {@code song} table is changed.
 * {@link #chart} is plain text with chords in square brackets, e.g.
 * {@code A[G]mazing [C]grace}. New table.
 */
@Data
@Entity
@Table(name = "worship_chart",
       uniqueConstraints = @UniqueConstraint(name = "uq_worship_chart_title", columnNames = { "client_id", "title_key" }))
public class WorshipChart {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "client_id", nullable = false, length = 100)
    private String clientId;

    @Column(name = "title", nullable = false, length = 500)
    private String title;

    @Column(name = "title_key", nullable = false, length = 500)
    private String titleKey;

    @Column(name = "ccli_number", length = 20)
    private String ccliNumber;

    @Column(name = "author", length = 300)
    private String author;

    @Column(name = "copyright", length = 500)
    private String copyright;

    /** The key the chart is written in, e.g. G, Bb, F#m. */
    @Column(name = "default_key", length = 8)
    private String defaultKey;

    @Column(name = "chart", columnDefinition = "TEXT")
    private String chart;

    @Column(name = "updated_by", length = 150)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
