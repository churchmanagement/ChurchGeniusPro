package com.churchgeniuspro.textinbox;

import com.churchgeniuspro.hibernate.ChurchSmsNumber;
import com.churchgeniuspro.hibernate.SmsInboxMessage;
import com.churchgeniuspro.hibernate.SmsOptIn;
import com.churchgeniuspro.repository.ChurchSmsNumberRepository;
import com.churchgeniuspro.repository.SmsInboxMessageRepository;
import com.churchgeniuspro.repository.SmsOptInRepository;
import com.churchgeniuspro.service.SmsService;
import com.churchgeniuspro.util.PhoneNumbers;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Two-way texting on a church's own number (2026-12-08).
 *
 * <p>A reply a person sends to the church's dedicated number is kept in
 * {@code sms_inbox_message}; staff with the "Text inbox" permission read it and answer from
 * the same number. Keyword replies (STOP, YES, GIVE, HELP…) are handled where they always
 * were and are never stored. A church without a dedicated number has no inbox, and nothing
 * sent to the shared platform number is stored — as before.
 *
 * <p>Answers go through {@link SmsService#sendForClient}, so the trial/demo block, the plan's
 * monthly allowance and the opt-in rules apply to them like any other text. The inbox only
 * answers: a conversation exists once the person has texted the church.
 */
@Service
public class TextInboxService {

    public static final int RETENTION_MONTHS = 12;
    public static final int MAX_BODY = 1600;
    /** Replies the webhook acts on itself; never stored. */
    public static final Set<String> KEYWORDS = Set.of("YES", "STOP", "STOPALL", "UNSUBSCRIBE", "CANCEL", "END", "QUIT", "START", "UNSTOP", "HELP", "INFO", "GIVE");

    public static class InboxException extends RuntimeException {
        public InboxException(String message) { super(message); }
    }

    static final String CONVERSATIONS = "SELECT m.phone_number, MAX(m.created_at) AS last_at, "
            + "SUM(CASE WHEN m.direction = 'IN' AND m.read_at IS NULL THEN 1 ELSE 0 END) AS unread, "
            + "(SELECT x.body FROM sms_inbox_message x WHERE x.app_client_id = :cid AND x.phone_number = m.phone_number ORDER BY x.created_at DESC, x.id DESC LIMIT 1) AS last_body, "
            + "(SELECT x.direction FROM sms_inbox_message x WHERE x.app_client_id = :cid AND x.phone_number = m.phone_number ORDER BY x.created_at DESC, x.id DESC LIMIT 1) AS last_direction "
            + "FROM sms_inbox_message m WHERE m.app_client_id = :cid GROUP BY m.phone_number ORDER BY last_at DESC";

    /** Live members of the church that have a phone number, to put a name on a conversation. */
    static final String MEMBER_PHONES = "SELECT fm.first_name, fm.last_name, fm.phone FROM family_member fm "
            + "JOIN family f ON f.id = fm.family_id AND f.app_client_id = :cid AND f.delete_flag = false "
            + "WHERE fm.delete_flag = false AND fm.phone IS NOT NULL AND TRIM(fm.phone) <> '' ORDER BY fm.id";

    static final String MARK_READ = "UPDATE sms_inbox_message SET read_at = :now WHERE app_client_id = :cid AND phone_number = :phone AND direction = 'IN' AND read_at IS NULL";

    static final String UNREAD = "SELECT COUNT(*) FROM sms_inbox_message WHERE app_client_id = :cid AND direction = 'IN' AND read_at IS NULL";

    static final String PURGE = "DELETE FROM sms_inbox_message WHERE created_at < :before";

    private final ChurchSmsNumberRepository numbers;
    private final SmsInboxMessageRepository messages;
    private final SmsOptInRepository optIns;
    private final SmsService sms;
    private final NamedParameterJdbcTemplate jdbc;

    public TextInboxService(ChurchSmsNumberRepository numbers, SmsInboxMessageRepository messages, SmsOptInRepository optIns,
                            SmsService sms, NamedParameterJdbcTemplate jdbc) {
        this.numbers = numbers;
        this.messages = messages;
        this.optIns = optIns;
        this.sms = sms;
        this.jdbc = jdbc;
    }

    /** True for a reply the webhook handles itself (the first word, any case). */
    public static boolean isKeyword(String body) {
        if (body == null) return false;
        String t = body.trim().toUpperCase(Locale.ROOT);
        if (t.isEmpty()) return false;
        String first = t.split("\\s+", 2)[0];
        return KEYWORDS.contains(t) || "GIVE".equals(first);
    }

    /** The church's own number, or null when it has none. */
    public String numberOf(String clientId) {
        if (clientId == null || clientId.isBlank()) return null;
        return numbers.findByAppClientId(clientId).map(ChurchSmsNumber::getPhoneNumber).orElse(null);
    }

    // ---------------------------------------------------------------- inbound (webhook)

    /**
     * Keeps a reply sent to a church's own number. Does nothing — and returns false — when the
     * number it was sent to is not a church's dedicated number, when it is a keyword, when it
     * is empty, or when this delivery was already stored.
     */
    @Transactional
    public boolean receive(String to, String from, String body, String providerSid) {
        String toE164 = PhoneNumbers.toE164(to), fromE164 = PhoneNumbers.toE164(from);
        if (toE164 == null || fromE164 == null || body == null || body.isBlank() || isKeyword(body)) return false;
        ChurchSmsNumber n = numbers.findByPhoneNumber(toE164).orElse(null);
        if (n == null) return false;
        String sid = providerSid == null || providerSid.isBlank() ? null : providerSid.trim();
        if (sid != null && (sid.length() > 64 || messages.existsByProviderSid(sid))) return false;
        SmsInboxMessage m = new SmsInboxMessage();
        m.setAppClientId(n.getAppClientId());
        m.setPhoneNumber(fromE164);
        m.setDirection("IN");
        String text = body.trim();
        m.setBody(text.length() > MAX_BODY ? text.substring(0, MAX_BODY) : text);
        m.setProviderSid(sid);
        m.setCreatedAt(LocalDateTime.now());
        messages.save(m);
        return true;
    }

    // ---------------------------------------------------------------- reading

    private static String digits10(String phone) {
        String d = phone == null ? "" : phone.replaceAll("[^0-9]", "");
        if (d.length() == 11 && d.startsWith("1")) d = d.substring(1);
        return d;
    }

    private Map<String, String> namesByPhone(String cid) {
        Map<String, String> out = new HashMap<>();
        jdbc.query(MEMBER_PHONES, new MapSqlParameterSource().addValue("cid", cid), rs -> {
            String key = digits10(rs.getString("phone"));
            if (key.length() < 7) return;
            String name = ((rs.getString("first_name") == null ? "" : rs.getString("first_name").trim()) + " "
                    + (rs.getString("last_name") == null ? "" : rs.getString("last_name").trim())).trim();
            if (!name.isEmpty()) out.merge(key, name, (a, b) -> a.equals(b) ? a : a + " / " + b);   // a shared family phone shows both names
        });
        for (SmsOptIn o : optIns.findByAppClientIdOrderByCreatedAtDesc(cid)) {
            String name = ((o.getFirstName() == null ? "" : o.getFirstName().trim()) + " " + (o.getLastName() == null ? "" : o.getLastName().trim())).trim();
            if (!name.isEmpty()) out.putIfAbsent(digits10(o.getPhoneNumber()), name);
        }
        return out;
    }

    /** True when the person told this church to stop texting them. */
    private boolean optedOut(String cid, String phone) {
        SmsOptIn o = optIns.findByPhoneNumberAndAppClientId(phone, cid).orElse(null);
        return o != null && !o.isConsent() && o.getOptedOutAt() != null;
    }

    /** The church's number and its conversations, newest first. */
    @Transactional(readOnly = true)
    public Map<String, Object> conversations(String clientId) {
        Map<String, Object> out = new LinkedHashMap<>();
        String number = numberOf(clientId);
        out.put("number", number);
        out.put("retentionMonths", RETENTION_MONTHS);
        List<Map<String, Object>> list = new ArrayList<>();
        if (number != null) {
            Map<String, String> names = namesByPhone(clientId);
            jdbc.query(CONVERSATIONS, new MapSqlParameterSource().addValue("cid", clientId), rs -> {
                Map<String, Object> c = new LinkedHashMap<>();
                String phone = rs.getString("phone_number");
                c.put("phone", phone);
                c.put("name", names.get(digits10(phone)));
                c.put("lastAt", rs.getTimestamp("last_at").toLocalDateTime().toString());
                String body = rs.getString("last_body");
                c.put("lastBody", body != null && body.length() > 120 ? body.substring(0, 120) + "…" : body);
                c.put("lastDirection", rs.getString("last_direction"));
                c.put("unread", rs.getInt("unread"));
                list.add(c);
            });
        }
        out.put("conversations", list);
        return out;
    }

    /** Unread replies for the church; 0 when it has no number. */
    @Transactional(readOnly = true)
    public int unread(String clientId) {
        if (numberOf(clientId) == null) return 0;
        Integer n = jdbc.queryForObject(UNREAD, new MapSqlParameterSource().addValue("cid", clientId), Integer.class);
        return n == null ? 0 : n;
    }

    /** One conversation, oldest first; opening it marks its replies read. */
    @Transactional
    public Map<String, Object> thread(String clientId, String phone) {
        String e164 = PhoneNumbers.toE164(phone);
        if (e164 == null || numberOf(clientId) == null) throw new InboxException("That conversation was not found.");
        List<SmsInboxMessage> rows = messages.findByAppClientIdAndPhoneNumberOrderByCreatedAtAscIdAsc(clientId, e164);
        if (rows.isEmpty()) throw new InboxException("That conversation was not found.");
        List<Map<String, Object>> list = new ArrayList<>();
        for (SmsInboxMessage m : rows) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", m.getId()); v.put("direction", m.getDirection()); v.put("body", m.getBody());
            v.put("at", m.getCreatedAt().toString()); v.put("sentBy", m.getSentBy());
            list.add(v);
        }
        jdbc.update(MARK_READ, new MapSqlParameterSource().addValue("cid", clientId).addValue("phone", e164).addValue("now", LocalDateTime.now()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("phone", e164);
        out.put("name", namesByPhone(clientId).get(digits10(e164)));
        out.put("optedOut", optedOut(clientId, e164));
        out.put("messages", list);
        return out;
    }

    // ---------------------------------------------------------------- answering

    /** Answers a person who has texted the church, from the church's own number. */
    @Transactional
    public Map<String, Object> reply(String clientId, String phone, String body, String sentBy) {
        if (numberOf(clientId) == null) throw new InboxException("This church does not have its own texting number yet.");
        String e164 = PhoneNumbers.toE164(phone);
        if (e164 == null || !messages.existsByAppClientIdAndPhoneNumberAndDirection(clientId, e164, "IN"))
            throw new InboxException("That conversation was not found.");
        String text = body == null ? "" : body.trim();
        if (text.isEmpty()) throw new InboxException("Type a message first.");
        if (text.length() > MAX_BODY) throw new InboxException("That message is too long (" + MAX_BODY + " characters at most).");
        if (optedOut(clientId, e164)) throw new InboxException("This person replied STOP, so they can no longer be texted. They can text START to hear from the church again.");
        SmsService.SendOutcome outcome = sms.sendForClient(clientId, e164, text);
        if (outcome == null || !outcome.sent())
            throw new InboxException("The text was not sent" + (outcome == null || outcome.reason() == null ? "." : ": " + outcome.reason()));
        SmsInboxMessage m = new SmsInboxMessage();
        m.setAppClientId(clientId);
        m.setPhoneNumber(e164);
        m.setDirection("OUT");
        m.setBody(text);
        m.setSentBy(sentBy);
        m.setCreatedAt(LocalDateTime.now());
        m = messages.save(m);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", m.getId()); v.put("direction", "OUT"); v.put("body", text); v.put("at", m.getCreatedAt().toString()); v.put("sentBy", sentBy);
        return v;
    }

    // ---------------------------------------------------------------- Service Admin: numbers

    @Transactional(readOnly = true)
    public List<Map<String, Object>> assignedNumbers() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ChurchSmsNumber n : numbers.findAll()) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", n.getId()); v.put("clientId", n.getAppClientId()); v.put("phoneNumber", n.getPhoneNumber());
            v.put("note", n.getNote()); v.put("assignedAt", n.getAssignedAt().toString()); v.put("assignedBy", n.getAssignedBy());
            out.add(v);
        }
        out.sort((a, b) -> String.valueOf(a.get("clientId")).compareTo(String.valueOf(b.get("clientId"))));
        return out;
    }

    /** Gives a church its own number (or changes it). The number must not belong to another church or be the shared platform number. */
    @Transactional
    public Map<String, Object> assign(String clientId, String phone, String note, String by) {
        String cid = clientId == null ? "" : clientId.trim();
        if (cid.isEmpty()) throw new InboxException("Choose a church.");
        Integer live = jdbc.queryForObject("SELECT COUNT(*) FROM church_registration WHERE client_id = :cid AND delete_flag = false",
                new MapSqlParameterSource().addValue("cid", cid), Integer.class);
        if (live == null || live == 0) throw new InboxException("That church was not found.");
        String e164 = PhoneNumbers.toE164(phone);
        if (e164 == null) throw new InboxException("That is not a usable phone number. Use + country code then the number.");
        String shared = PhoneNumbers.toE164(sms.getFromNumber());
        if (e164.equals(shared)) throw new InboxException("That is the shared platform number. A church's own number must be a different one.");
        ChurchSmsNumber other = numbers.findByPhoneNumber(e164).orElse(null);
        if (other != null && !other.getAppClientId().equals(cid)) throw new InboxException("That number is already assigned to another church.");
        if (note != null && note.trim().length() > 300) throw new InboxException("The note is too long (300 characters at most).");
        ChurchSmsNumber n = numbers.findByAppClientId(cid).orElseGet(ChurchSmsNumber::new);
        n.setAppClientId(cid);
        n.setPhoneNumber(e164);
        n.setNote(note == null || note.isBlank() ? null : note.trim());
        n.setAssignedBy(by);
        n.setAssignedAt(LocalDateTime.now());
        n = numbers.save(n);
        return Map.of("id", n.getId(), "clientId", cid, "phoneNumber", e164);
    }

    /** Takes a church's number away: it sends from the shared number again. Stored conversations stay until they age out. */
    @Transactional
    public void unassign(long id) {
        ChurchSmsNumber n = numbers.findById(id).orElseThrow(() -> new InboxException("That number was not found."));
        numbers.delete(n);
    }

    // ---------------------------------------------------------------- retention

    /** Deletes texts older than {@value #RETENTION_MONTHS} months. @return rows removed */
    @Transactional
    public int purge(LocalDateTime now) {
        return jdbc.update(PURGE, new MapSqlParameterSource().addValue("before", now.minusMonths(RETENTION_MONTHS)));
    }
}
