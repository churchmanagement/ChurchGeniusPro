package com.churchgeniuspro.emaildesign;

import com.churchgeniuspro.hibernate.EmailDesign;
import com.churchgeniuspro.repository.EmailDesignRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A church's saved email designs (2026-12-07). Every read and write is scoped to the
 * church passed in, which the controller takes from the session and nowhere else. A
 * design is checked by {@link EmailDesignRenderer} before it is stored, so nothing
 * that could not be sent can be saved.
 */
@Service
public class EmailDesignService {

    public static final int MAX_DESIGNS = 50;
    public static final int MAX_NAME = 120;

    private final EmailDesignRepository repo;

    public EmailDesignService(EmailDesignRepository repo) {
        this.repo = repo;
    }

    private static String church(String appClientId) {
        if (appClientId == null || appClientId.isBlank()) throw new IllegalArgumentException("Please sign in.");
        return appClientId;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(String appClientId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : repo.summariesFor(church(appClientId))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("name", r[1]);
            m.put("updatedAt", r[2] == null ? null : r[2].toString());
            out.add(m);
        }
        return out;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(Long id, String appClientId) {
        EmailDesign d = repo.findByIdAndAppClientId(id, church(appClientId))
                .orElseThrow(() -> new IllegalArgumentException("That design was not found."));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("name", d.getName());
        m.put("design", d.getDesignJson());
        return m;
    }

    /** Creates a design, or replaces one of this church's own when {@code id} is given. */
    @Transactional
    public Map<String, Object> save(Long id, String name, String designJson, String appClientId, String actor) {
        String c = church(appClientId);
        String n = name == null ? "" : name.strip();
        if (n.isEmpty()) throw new IllegalArgumentException("Give the design a name.");
        if (n.length() > MAX_NAME) throw new IllegalArgumentException("A design name can be at most " + MAX_NAME + " characters.");
        EmailDesignRenderer.validate(designJson);

        LocalDateTime now = LocalDateTime.now();
        EmailDesign d;
        if (id != null) {
            d = repo.findByIdAndAppClientId(id, c)
                    .orElseThrow(() -> new IllegalArgumentException("That design was not found."));
        } else {
            if (repo.countByAppClientId(c) >= MAX_DESIGNS) {
                throw new IllegalArgumentException("You can keep up to " + MAX_DESIGNS + " designs. Delete one you no longer use.");
            }
            d = new EmailDesign();
            d.setAppClientId(c);
            d.setCreatedAt(now);
        }
        d.setName(n);
        d.setDesignJson(designJson);
        d.setUpdatedAt(now);
        d.setUpdatedBy(actor);
        EmailDesign saved = repo.save(d);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", saved.getId());
        m.put("name", saved.getName());
        return m;
    }

    @Transactional
    public void delete(Long id, String appClientId) {
        EmailDesign d = repo.findByIdAndAppClientId(id, church(appClientId))
                .orElseThrow(() -> new IllegalArgumentException("That design was not found."));
        repo.delete(d);
    }
}
