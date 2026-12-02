package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.pastor.entity.PcSermon;
import com.churchgeniuspro.pastor.repository.PcSermonRepository;
import com.churchgeniuspro.util.AppClock;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Figures for the Pastor's Corner dashboard — always for ONE login in ONE church. Nothing here
 * reads another login's sermons: shared and private sermons of others are counted, never read.
 */
@Service
public class PastorDashboardService {

    static final int LIST_SIZE = 5;

    private final PcSermonRepository sermons;

    public PastorDashboardService(PcSermonRepository sermons) {
        this.sermons = sermons;
    }

    /**
     * @param seeShared whether the login may read sermons other logins shared (pastor.sermons.shared,
     *                  or the church login) — only then is the shared count sent
     * @param church    the church login also gets the count of other logins' private sermons (decision 5)
     */
    public Map<String, Object> dashboard(String clientId, Long loginId, boolean seeShared, boolean church) {
        return dashboard(clientId, loginId, seeShared, church, AppClock.today());
    }

    Map<String, Object> dashboard(String clientId, Long loginId, boolean seeShared, boolean church, LocalDate today) {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("total", sermons.countByAppClientIdAndOwnerLoginIdAndDeletedAtIsNull(clientId, loginId));
        counts.put("draft", sermons.countByAppClientIdAndOwnerLoginIdAndDeletedAtIsNullAndStatusIn(clientId, loginId,
                List.of(PcSermon.STATUS_DRAFT)));
        counts.put("completed", sermons.countByAppClientIdAndOwnerLoginIdAndDeletedAtIsNullAndStatusIn(clientId, loginId,
                List.of(PcSermon.STATUS_READY, PcSermon.STATUS_PREACHED)));
        counts.put("favorites", sermons.countByAppClientIdAndOwnerLoginIdAndDeletedAtIsNullAndFavoriteTrue(clientId, loginId));
        if (seeShared) counts.put("sharedByOthers", sermons.countSharedByOthers(clientId, loginId));
        if (church)    counts.put("privateOfOthers", sermons.countPrivateOfOthers(clientId, loginId));

        PageRequest five = PageRequest.of(0, LIST_SIZE);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("today", today.toString());
        out.put("counts", counts);
        out.put("upcoming", sermons.upcoming(clientId, loginId, today, five).stream().map(PastorDashboardService::row).toList());
        out.put("recentlyEdited", sermons.recentlyEdited(clientId, loginId, five).stream().map(PastorDashboardService::row).toList());
        out.put("deadlines", sermons.deadlines(clientId, loginId, today, five).stream().map(PastorDashboardService::row).toList());
        return out;
    }

    /** The few fields a dashboard row shows — never section text. */
    static Map<String, Object> row(PcSermon s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("title", s.getTitle());
        m.put("subject", s.getSubject());
        m.put("mainRef", s.getMainRef());
        m.put("status", s.getStatus());
        m.put("preachDate", s.getPreachDate() == null ? null : s.getPreachDate().toString());
        m.put("prepDeadline", s.getPrepDeadline() == null ? null : s.getPrepDeadline().toString());
        m.put("updatedAt", s.getUpdatedAt() == null ? null : s.getUpdatedAt().toString());
        return m;
    }
}
