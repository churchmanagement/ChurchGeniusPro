package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.repository.ServiceClientRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The first-run "Getting started" checklist on the dashboard (2026-12-07).
 *
 * <p>Read-only: every step is ticked from data the church already has — nothing is
 * stored for the checklist itself. Hiding it is the dashboard's existing per-user
 * "hidden sections" preference. Every count is scoped to ONE church by its client id.
 *
 * <p>It is offered only to churches registered in the last {@link #NEW_ACCOUNT_DAYS}
 * days, and disappears by itself once every step is done.
 */
@Service
public class SetupChecklistService {

    /** A church older than this is no longer "new"; it never sees the checklist. */
    public static final int NEW_ACCOUNT_DAYS = 90;

    /** One step: where it leads and whether the church has done it. */
    public record Step(String key, String title, String detail, String href, boolean done) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", key);
            m.put("title", title);
            m.put("detail", detail);
            m.put("href", href);
            m.put("done", done);
            return m;
        }
    }

    @PersistenceContext
    private EntityManager em;

    private final ServiceClientRepository clients;

    public SetupChecklistService(ServiceClientRepository clients) {
        this.clients = clients;
    }

    /** True when this church is new enough to be shown the checklist. */
    @Transactional(readOnly = true)
    public boolean isNewAccount(String clientId) {
        if (clientId == null || clientId.isBlank()) return false;
        ServiceClient sc = clients.findByClientId(clientId).orElse(null);
        if (sc == null || Boolean.TRUE.equals(sc.getDeleteFlag()) || sc.getCreatedDate() == null) return false;
        return sc.getCreatedDate().isAfter(LocalDateTime.now().minusDays(NEW_ACCOUNT_DAYS));
    }

    /** The steps for one church, in the order a new church usually does them. */
    @Transactional(readOnly = true)
    public List<Step> steps(String clientId) {
        List<Step> out = new ArrayList<>();
        out.add(new Step("people", "Add your people",
                "Add families and members, or bring them in from a spreadsheet.", "/family",
                count("select count(m) from FamilyMember m left join m.family f "
                    + "where coalesce(f.appClientId, m.appClientId) = :c and m.deleteFlag = false", clientId) > 0));
        out.add(new Step("team", "Invite your team",
                "Give your staff and volunteers their own sign-in and role.", "/viewusers",
                count("select count(u) from AppUser u where u.clientId = :c and u.deleteFlag = false", clientId) > 1));
        out.add(new Step("event", "Schedule a service or event",
                "Put your first meeting or event on the calendar.", "/meetings",
                count("select count(m) from Meeting m where m.appClientId = :c and m.deleteFlag = false", clientId) > 0
             || count("select count(e) from ChurchEvent e where e.appClientId = :c and e.deleteFlag = false", clientId) > 0));
        out.add(new Step("income", "Record your first giving",
                "Enter an offering or donation so your reports have something to show.", "/income",
                count("select count(i) from Income i where i.appClientId = :c and i.deleteFlag = false", clientId) > 0));
        return out;
    }

    /** One tenant-scoped count. Protected so tests can supply the numbers without a database. */
    protected long count(String jpql, String clientId) {
        Number n = em.createQuery(jpql, Number.class).setParameter("c", clientId).getSingleResult();
        return n == null ? 0 : n.longValue();
    }
}
