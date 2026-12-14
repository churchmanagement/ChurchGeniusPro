package com.churchgeniuspro.outreach;

import com.churchgeniuspro.hibernate.MissionTrip;
import com.churchgeniuspro.hibernate.MissionTripParticipant;
import com.churchgeniuspro.hibernate.MissionsPartner;
import com.churchgeniuspro.hibernate.MissionsSupport;
import com.churchgeniuspro.hibernate.OutreachDistribution;
import com.churchgeniuspro.hibernate.OutreachProgram;
import com.churchgeniuspro.hibernate.OutreachStockItem;
import com.churchgeniuspro.hibernate.OutreachStockMove;
import com.churchgeniuspro.repository.MissionTripParticipantRepository;
import com.churchgeniuspro.repository.MissionTripRepository;
import com.churchgeniuspro.repository.MissionsPartnerRepository;
import com.churchgeniuspro.repository.MissionsSupportRepository;
import com.churchgeniuspro.repository.OutreachDistributionRepository;
import com.churchgeniuspro.repository.OutreachProgramRepository;
import com.churchgeniuspro.repository.OutreachStockItemRepository;
import com.churchgeniuspro.repository.OutreachStockMoveRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Outreach &amp; Missions (2026-12-13): the programs a church runs, what each gave out, the
 * missionaries and partners it supports, its mission trips, the pantry shelf, and the impact
 * report over all of them.
 *
 * <p><b>What is not kept.</b> This feature records the ministry, never the person helped. No
 * table has a column for a recipient's name, address, contact details, health, addiction or
 * treatment, criminal or incarceration record, income, identity number or immigration status,
 * and there is no free-text case note. People served are counts. The only per-household hook
 * is the optional reference label a church makes up for its own paper file.
 *
 * <p><b>What it does not touch.</b> Every table here is new. Nothing is written to Income,
 * Expense, funds, families, members, events or volunteers; a distribution's value and a
 * support payment are records for the outreach report only.
 */
@Service
public class OutreachService {

    /** A message that is safe to show the person who made the request. */
    public static class OutreachException extends RuntimeException {
        public OutreachException(String message) { super(message); }
    }

    /** Thrown when the same reference label was helped inside the program's waiting period. */
    public static class RepeatException extends OutreachException {
        public final LocalDate lastOn;
        public RepeatException(String message, LocalDate lastOn) { super(message); this.lastOn = lastOn; }
    }

    /** Program kinds, in the order the page lists them: code → label. */
    public static final Map<String, String> PROGRAM_TYPES = ordered(
            "FOOD_PANTRY", "Food Pantry", "BENEVOLENCE", "Benevolence", "CLOTHING", "Clothing Closet",
            "HOUSING", "Housing Help", "PRISON", "Prison Ministry", "RECOVERY", "Recovery Ministry",
            "COMMUNITY", "Community Outreach", "OTHER", "Other");

    /** What a distribution was: code → label. */
    public static final Map<String, String> CATEGORIES = ordered(
            "FOOD", "Food", "FINANCIAL", "Financial help", "CLOTHING", "Clothing", "HOUSING", "Housing",
            "SUPPLIES", "Supplies", "VISIT", "Visit or service held", "OTHER", "Other");

    public static final Map<String, String> PARTNER_TYPES = ordered(
            "MISSIONARY", "Missionary", "ORGANIZATION", "Organization", "CHURCH_PLANT", "Church plant", "OTHER", "Other");

    static final BigDecimal MAX_MONEY = new BigDecimal("9999999.99");
    static final int MAX_COUNT = 1_000_000;
    static final int MAX_REPORT_DAYS = 366 * 5;

    private final OutreachProgramRepository programs;
    private final OutreachDistributionRepository distributions;
    private final MissionsPartnerRepository partners;
    private final MissionsSupportRepository support;
    private final MissionTripRepository trips;
    private final MissionTripParticipantRepository participants;
    private final OutreachStockItemRepository stockItems;
    private final OutreachStockMoveRepository stockMoves;

    public OutreachService(OutreachProgramRepository programs, OutreachDistributionRepository distributions,
                           MissionsPartnerRepository partners, MissionsSupportRepository support,
                           MissionTripRepository trips, MissionTripParticipantRepository participants,
                           OutreachStockItemRepository stockItems, OutreachStockMoveRepository stockMoves) {
        this.programs = programs; this.distributions = distributions; this.partners = partners; this.support = support;
        this.trips = trips; this.participants = participants; this.stockItems = stockItems; this.stockMoves = stockMoves;
    }

    // ------------------------------------------------------------------ small helpers

    private static Map<String, String> ordered(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }

    static String clean(String v, int max, String what) {
        if (v == null) return null;
        String t = v.replaceAll("[\\p{Cntrl}&&[^\\n]]", " ").trim();
        if (t.isEmpty()) return null;
        if (t.length() > max) throw new OutreachException(what + " can be at most " + max + " characters.");
        return t;
    }

    static String required(String v, int max, String what) {
        String t = clean(v, max, what);
        if (t == null) throw new OutreachException("Enter " + what.toLowerCase(Locale.ROOT) + ".");
        return t;
    }

    static BigDecimal money(BigDecimal v, String what) {
        if (v == null) return null;
        if (v.signum() < 0) throw new OutreachException(what + " cannot be negative.");
        if (v.compareTo(MAX_MONEY) > 0) throw new OutreachException(what + " is too large.");
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    static Integer count(Integer v, String what) {
        if (v == null) return null;
        if (v < 0) throw new OutreachException(what + " cannot be negative.");
        if (v > MAX_COUNT) throw new OutreachException(what + " is too large.");
        return v;
    }

    private static String code(String v, Map<String, String> allowed, String what) {
        String c = v == null ? "" : v.trim().toUpperCase(Locale.ROOT);
        if (!allowed.containsKey(c)) throw new OutreachException("Choose " + what + ".");
        return c;
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
    private static int nz(Integer v) { return v == null ? 0 : v; }

    // ------------------------------------------------------------------ programs

    public List<Map<String, Object>> programs(String clientId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (OutreachProgram p : programs.findByAppClientIdOrderByNameAsc(clientId)) {
            Map<String, Object> m = programDto(p);
            m.put("distributions", distributions.countByAppClientIdAndProgramId(clientId, p.getId()));
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> programDto(OutreachProgram p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId()); m.put("name", p.getName()); m.put("type", p.getProgramType());
        m.put("typeLabel", PROGRAM_TYPES.getOrDefault(p.getProgramType(), p.getProgramType()));
        m.put("description", p.getDescription()); m.put("fundName", p.getFundName());
        m.put("repeatDays", p.getRepeatDays()); m.put("active", p.isActive());
        return m;
    }

    @Transactional
    public Map<String, Object> saveProgram(String clientId, Long id, String name, String type, String description,
                                           String fundName, Integer repeatDays, Boolean active, String user) {
        String n = required(name, 150, "A program name");
        String t = code(type, PROGRAM_TYPES, "the kind of program");
        if (repeatDays != null && (repeatDays < 1 || repeatDays > 3650)) throw new OutreachException("The waiting period must be between 1 and 3650 days.");
        for (OutreachProgram other : programs.findByAppClientIdOrderByNameAsc(clientId)) {
            if (other.getName().equalsIgnoreCase(n) && !other.getId().equals(id)) throw new OutreachException("There is already a program called " + other.getName() + ".");
        }
        OutreachProgram p;
        if (id == null) {
            p = new OutreachProgram();
            p.setAppClientId(clientId); p.setCreatedBy(user); p.setCreatedAt(LocalDateTime.now());
        } else {
            p = programs.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That program was not found."));
            p.setUpdatedAt(LocalDateTime.now());
        }
        p.setName(n); p.setProgramType(t);
        p.setDescription(clean(description, 500, "The description"));
        p.setFundName(clean(fundName, 150, "The fund"));
        p.setRepeatDays(repeatDays);
        if (active != null) p.setActive(active);
        return programDto(programs.save(p));
    }

    /** A program with nothing recorded is removed; one with distributions is only switched off. */
    @Transactional
    public Map<String, Object> removeProgram(String clientId, Long id) {
        OutreachProgram p = programs.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That program was not found."));
        if (distributions.countByAppClientIdAndProgramId(clientId, id) > 0) {
            p.setActive(false); p.setUpdatedAt(LocalDateTime.now()); programs.save(p);
            return Map.of("removed", false, "deactivated", true);
        }
        programs.delete(p);
        return Map.of("removed", true, "deactivated", false);
    }

    // ------------------------------------------------------------------ distributions

    private static LocalDate[] range(LocalDate from, LocalDate to, LocalDate today) {
        LocalDate t = to == null ? today : to;
        LocalDate f = from == null ? t.withDayOfYear(1) : from;
        if (f.isAfter(t)) throw new OutreachException("The start date is after the end date.");
        if (java.time.temporal.ChronoUnit.DAYS.between(f, t) > MAX_REPORT_DAYS) throw new OutreachException("Choose a period of five years or less.");
        return new LocalDate[] { f, t };
    }

    public List<Map<String, Object>> distributions(String clientId, LocalDate from, LocalDate to, Long programId, LocalDate today) {
        LocalDate[] r = range(from, to, today);
        Map<Long, OutreachProgram> byId = new HashMap<>();
        for (OutreachProgram p : programs.findByAppClientIdOrderByNameAsc(clientId)) byId.put(p.getId(), p);
        Map<Long, String> itemNames = new HashMap<>();
        for (OutreachStockItem i : stockItems.findByAppClientIdOrderByNameAsc(clientId)) itemNames.put(i.getId(), i.getName());
        List<Map<String, Object>> out = new ArrayList<>();
        for (OutreachDistribution d : distributions.findByAppClientIdAndGivenOnBetweenOrderByGivenOnDescIdDesc(clientId, r[0], r[1])) {
            if (programId != null && !programId.equals(d.getProgramId())) continue;
            OutreachProgram p = byId.get(d.getProgramId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.getId()); m.put("programId", d.getProgramId()); m.put("program", p == null ? "" : p.getName());
            m.put("date", d.getGivenOn().toString()); m.put("category", d.getCategory());
            m.put("categoryLabel", CATEGORIES.getOrDefault(d.getCategory(), d.getCategory()));
            m.put("item", d.getItem()); m.put("quantity", d.getQuantity()); m.put("unit", d.getUnit());
            m.put("value", d.getAmountValue()); m.put("households", d.getHouseholds()); m.put("individuals", d.getIndividuals());
            m.put("volunteers", d.getVolunteers()); m.put("volunteerHours", d.getVolunteerHours());
            m.put("reference", d.getReferenceLabel()); m.put("stockItemId", d.getStockItemId());
            m.put("stockItem", d.getStockItemId() == null ? null : itemNames.get(d.getStockItemId()));
            out.add(m);
        }
        return out;
    }

    /** One distribution as the page sends it. Every field except the program, date and category is optional. */
    public record DistributionInput(Long programId, LocalDate date, String category, String item, BigDecimal quantity, String unit,
                                    BigDecimal value, Integer households, Integer individuals, Integer volunteers,
                                    BigDecimal volunteerHours, String reference, Long stockItemId, boolean confirmRepeat) {}

    @Transactional
    public Map<String, Object> saveDistribution(String clientId, Long id, DistributionInput in, String user, LocalDate today) {
        if (in == null || in.programId() == null) throw new OutreachException("Choose a program.");
        OutreachProgram p = programs.findByIdAndAppClientId(in.programId(), clientId).orElseThrow(() -> new OutreachException("That program was not found."));
        if (in.date() == null) throw new OutreachException("Enter the date.");
        if (in.date().isAfter(today.plusDays(1))) throw new OutreachException("The date cannot be in the future.");
        if (in.date().isBefore(today.minusYears(20))) throw new OutreachException("That date is too far back.");
        String cat = code(in.category(), CATEGORIES, "what was given");
        BigDecimal qty = in.quantity();
        if (qty != null && (qty.signum() < 0 || qty.compareTo(MAX_MONEY) > 0)) throw new OutreachException("The quantity is not valid.");
        BigDecimal hours = in.volunteerHours();
        if (hours != null && (hours.signum() < 0 || hours.compareTo(new BigDecimal("100000")) > 0)) throw new OutreachException("The volunteer hours are not valid.");
        String ref = clean(in.reference(), 60, "The reference label");

        OutreachStockItem stock = null;
        if (in.stockItemId() != null) {
            stock = stockItems.findByIdAndAppClientId(in.stockItemId(), clientId).orElseThrow(() -> new OutreachException("That pantry item was not found."));
            if (qty == null || qty.signum() <= 0) throw new OutreachException("Enter how many were given from the pantry shelf.");
        }

        OutreachDistribution d;
        if (id == null) {
            d = new OutreachDistribution();
            d.setAppClientId(clientId); d.setCreatedBy(user); d.setCreatedAt(LocalDateTime.now());
        } else {
            d = distributions.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That record was not found."));
        }

        if (ref != null && p.getRepeatDays() != null && !in.confirmRepeat()) {
            LocalDate last = lastHelped(clientId, p.getId(), ref, in.date(), p.getRepeatDays(), d.getId());
            if (last != null) {
                throw new RepeatException("Reference " + ref + " was already helped by " + p.getName() + " on " + last
                        + ", inside its " + p.getRepeatDays() + "-day waiting period.", last);
            }
        }

        d.setProgramId(p.getId()); d.setGivenOn(in.date()); d.setCategory(cat);
        d.setItem(clean(in.item(), 200, "What was given"));
        d.setQuantity(qty == null ? null : qty.setScale(2, RoundingMode.HALF_UP));
        d.setUnit(clean(in.unit(), 30, "The unit"));
        d.setAmountValue(money(in.value(), "The value"));
        d.setHouseholds(count(in.households(), "Households served"));
        d.setIndividuals(count(in.individuals(), "Individuals served"));
        d.setVolunteers(count(in.volunteers(), "Volunteers"));
        d.setVolunteerHours(hours == null ? null : hours.setScale(2, RoundingMode.HALF_UP));
        d.setReferenceLabel(ref);
        d.setStockItemId(stock == null ? null : stock.getId());
        d = distributions.save(d);

        // The pantry shelf follows the distribution: one OUT row, replaced when the record is edited.
        stockMoves.deleteAll(stockMoves.findByAppClientIdAndDistributionId(clientId, d.getId()));
        if (stock != null) {
            OutreachStockMove mv = new OutreachStockMove();
            mv.setAppClientId(clientId); mv.setItemId(stock.getId()); mv.setMovedOn(d.getGivenOn()); mv.setDirection("OUT");
            mv.setQuantity(d.getQuantity()); mv.setSource(p.getName()); mv.setDistributionId(d.getId());
            mv.setCreatedBy(user); mv.setCreatedAt(LocalDateTime.now());
            stockMoves.save(mv);
        }
        return Map.of("id", d.getId());
    }

    /** The most recent date this label was helped by this program inside the waiting period before {@code date}. */
    LocalDate lastHelped(String clientId, Long programId, String ref, LocalDate date, int days, Long exceptId) {
        LocalDate last = null;
        for (OutreachDistribution o : distributions.findByAppClientIdAndProgramIdAndGivenOnBetween(clientId, programId, date.minusDays(days - 1L), date)) {
            if (o.getReferenceLabel() == null || !o.getReferenceLabel().equalsIgnoreCase(ref)) continue;
            if (exceptId != null && exceptId.equals(o.getId())) continue;
            if (last == null || o.getGivenOn().isAfter(last)) last = o.getGivenOn();
        }
        return last;
    }

    @Transactional
    public void removeDistribution(String clientId, Long id) {
        OutreachDistribution d = distributions.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That record was not found."));
        stockMoves.deleteAll(stockMoves.findByAppClientIdAndDistributionId(clientId, id));
        distributions.delete(d);
    }

    // ------------------------------------------------------------------ impact report

    /** Totals for a period: overall, by program, by what was given, by month, and missions support sent. */
    public Map<String, Object> impact(String clientId, LocalDate from, LocalDate to, LocalDate today) {
        LocalDate[] r = range(from, to, today);
        Map<Long, OutreachProgram> byId = new HashMap<>();
        for (OutreachProgram p : programs.findByAppClientIdOrderByNameAsc(clientId)) byId.put(p.getId(), p);

        Totals all = new Totals();
        Map<Long, Totals> perProgram = new LinkedHashMap<>();
        Map<String, Totals> perCategory = new LinkedHashMap<>();
        Map<String, Totals> perMonth = new TreeMap<>();
        for (OutreachDistribution d : distributions.findByAppClientIdAndGivenOnBetweenOrderByGivenOnDescIdDesc(clientId, r[0], r[1])) {
            all.add(d);
            perProgram.computeIfAbsent(d.getProgramId(), k -> new Totals()).add(d);
            perCategory.computeIfAbsent(d.getCategory(), k -> new Totals()).add(d);
            perMonth.computeIfAbsent(d.getGivenOn().toString().substring(0, 7), k -> new Totals()).add(d);
        }

        List<Map<String, Object>> programRows = new ArrayList<>();
        for (OutreachProgram p : programs.findByAppClientIdOrderByNameAsc(clientId)) {
            Totals t = perProgram.get(p.getId());
            if (t == null) continue;
            Map<String, Object> m = t.toMap();
            m.put("programId", p.getId()); m.put("program", p.getName());
            m.put("typeLabel", PROGRAM_TYPES.getOrDefault(p.getProgramType(), p.getProgramType()));
            programRows.add(m);
        }
        List<Map<String, Object>> categoryRows = new ArrayList<>();
        for (String c : CATEGORIES.keySet()) {
            Totals t = perCategory.get(c);
            if (t == null) continue;
            Map<String, Object> m = t.toMap();
            m.put("category", c); m.put("categoryLabel", CATEGORIES.get(c));
            categoryRows.add(m);
        }
        List<Map<String, Object>> monthRows = new ArrayList<>();
        for (Map.Entry<String, Totals> e : perMonth.entrySet()) {
            Map<String, Object> m = e.getValue().toMap();
            m.put("month", e.getKey());
            monthRows.add(m);
        }

        BigDecimal sent = BigDecimal.ZERO;
        Map<Long, BigDecimal> perPartner = new HashMap<>();
        for (MissionsSupport s : support.findByAppClientIdAndSentOnBetween(clientId, r[0], r[1])) {
            sent = sent.add(s.getAmount());
            perPartner.merge(s.getPartnerId(), s.getAmount(), BigDecimal::add);
        }
        List<Map<String, Object>> partnerRows = new ArrayList<>();
        for (MissionsPartner p : partners.findByAppClientIdOrderByNameAsc(clientId)) {
            BigDecimal v = perPartner.get(p.getId());
            if (v == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("partnerId", p.getId()); m.put("partner", p.getName()); m.put("sent", v);
            partnerRows.add(m);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", r[0].toString()); out.put("to", r[1].toString());
        out.put("totals", all.toMap());
        out.put("byProgram", programRows); out.put("byCategory", categoryRows); out.put("byMonth", monthRows);
        out.put("missionsSent", sent); out.put("byPartner", partnerRows);
        return out;
    }

    /** Running sums for the report. People are only ever counted. */
    static final class Totals {
        int records, households, individuals, volunteers;
        BigDecimal value = BigDecimal.ZERO, hours = BigDecimal.ZERO;

        void add(OutreachDistribution d) {
            records++;
            households += nz(d.getHouseholds()); individuals += nz(d.getIndividuals()); volunteers += nz(d.getVolunteers());
            value = value.add(nz(d.getAmountValue())); hours = hours.add(nz(d.getVolunteerHours()));
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("records", records); m.put("households", households); m.put("individuals", individuals);
            m.put("value", value.setScale(2, RoundingMode.HALF_UP)); m.put("volunteers", volunteers);
            m.put("volunteerHours", hours.setScale(2, RoundingMode.HALF_UP));
            return m;
        }
    }

    // ------------------------------------------------------------------ missions partners

    public List<Map<String, Object>> partners(String clientId, LocalDate today) {
        Map<Long, BigDecimal> total = new HashMap<>(), year = new HashMap<>();
        Map<Long, LocalDate> last = new HashMap<>();
        for (MissionsSupport s : support.findByAppClientIdOrderBySentOnDescIdDesc(clientId)) {
            total.merge(s.getPartnerId(), s.getAmount(), BigDecimal::add);
            if (s.getSentOn().getYear() == today.getYear()) year.merge(s.getPartnerId(), s.getAmount(), BigDecimal::add);
            last.merge(s.getPartnerId(), s.getSentOn(), (a, b) -> a.isAfter(b) ? a : b);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (MissionsPartner p : partners.findByAppClientIdOrderByNameAsc(clientId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId()); m.put("name", p.getName()); m.put("type", p.getPartnerType());
            m.put("typeLabel", PARTNER_TYPES.getOrDefault(p.getPartnerType(), p.getPartnerType()));
            m.put("region", p.getRegion()); m.put("monthlyCommitment", p.getMonthlyCommitment());
            m.put("startDate", p.getStartDate() == null ? null : p.getStartDate().toString());
            m.put("note", p.getNote()); m.put("active", p.isActive());
            m.put("sentTotal", nz(total.get(p.getId()))); m.put("sentThisYear", nz(year.get(p.getId())));
            m.put("lastSent", last.get(p.getId()) == null ? null : last.get(p.getId()).toString());
            out.add(m);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> savePartner(String clientId, Long id, String name, String type, String region, BigDecimal monthly,
                                           LocalDate startDate, String note, Boolean active, String user) {
        String n = required(name, 200, "A name");
        String t = code(type, PARTNER_TYPES, "the kind of partner");
        MissionsPartner p;
        if (id == null) {
            p = new MissionsPartner();
            p.setAppClientId(clientId); p.setCreatedBy(user); p.setCreatedAt(LocalDateTime.now());
        } else {
            p = partners.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That partner was not found."));
        }
        p.setName(n); p.setPartnerType(t); p.setRegion(clean(region, 150, "Where they serve"));
        p.setMonthlyCommitment(money(monthly, "The monthly commitment")); p.setStartDate(startDate);
        p.setNote(clean(note, 500, "The note"));
        if (active != null) p.setActive(active);
        return Map.of("id", partners.save(p).getId());
    }

    @Transactional
    public Map<String, Object> removePartner(String clientId, Long id) {
        MissionsPartner p = partners.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That partner was not found."));
        if (support.countByAppClientIdAndPartnerId(clientId, id) > 0) {
            p.setActive(false); partners.save(p);
            return Map.of("removed", false, "deactivated", true);
        }
        partners.delete(p);
        return Map.of("removed", true, "deactivated", false);
    }

    public List<Map<String, Object>> supportPayments(String clientId, Long partnerId) {
        Map<Long, String> names = new HashMap<>();
        for (MissionsPartner p : partners.findByAppClientIdOrderByNameAsc(clientId)) names.put(p.getId(), p.getName());
        List<Map<String, Object>> out = new ArrayList<>();
        for (MissionsSupport s : support.findByAppClientIdOrderBySentOnDescIdDesc(clientId)) {
            if (partnerId != null && !partnerId.equals(s.getPartnerId())) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.getId()); m.put("partnerId", s.getPartnerId()); m.put("partner", names.getOrDefault(s.getPartnerId(), ""));
            m.put("date", s.getSentOn().toString()); m.put("amount", s.getAmount()); m.put("note", s.getNote());
            out.add(m);
            if (out.size() >= 500) break;
        }
        return out;
    }

    @Transactional
    public Map<String, Object> addSupport(String clientId, Long partnerId, LocalDate date, BigDecimal amount, String note, String user, LocalDate today) {
        if (partnerId == null) throw new OutreachException("Choose a partner.");
        partners.findByIdAndAppClientId(partnerId, clientId).orElseThrow(() -> new OutreachException("That partner was not found."));
        if (date == null) throw new OutreachException("Enter the date.");
        if (date.isAfter(today.plusDays(1))) throw new OutreachException("The date cannot be in the future.");
        if (amount == null || amount.signum() <= 0) throw new OutreachException("Enter the amount sent.");
        MissionsSupport s = new MissionsSupport();
        s.setAppClientId(clientId); s.setPartnerId(partnerId); s.setSentOn(date); s.setAmount(money(amount, "The amount"));
        s.setNote(clean(note, 200, "The note")); s.setCreatedBy(user); s.setCreatedAt(LocalDateTime.now());
        return Map.of("id", support.save(s).getId());
    }

    @Transactional
    public void removeSupport(String clientId, Long id) {
        support.delete(support.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That payment was not found.")));
    }

    // ------------------------------------------------------------------ mission trips

    public List<Map<String, Object>> trips(String clientId) {
        Map<Long, List<MissionTripParticipant>> byTrip = new HashMap<>();
        for (MissionTripParticipant p : participants.findByAppClientIdOrderByNameAsc(clientId)) byTrip.computeIfAbsent(p.getTripId(), k -> new ArrayList<>()).add(p);
        List<Map<String, Object>> out = new ArrayList<>();
        for (MissionTrip t : trips.findByAppClientIdOrderByStartDateDescIdDesc(clientId)) {
            BigDecimal goalSum = BigDecimal.ZERO, raised = BigDecimal.ZERO;
            List<Map<String, Object>> team = new ArrayList<>();
            for (MissionTripParticipant p : byTrip.getOrDefault(t.getId(), List.of())) {
                goalSum = goalSum.add(nz(p.getGoalAmount())); raised = raised.add(nz(p.getRaisedAmount()));
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("id", p.getId()); pm.put("name", p.getName()); pm.put("goal", p.getGoalAmount()); pm.put("raised", nz(p.getRaisedAmount()));
                team.add(pm);
            }
            BigDecimal goal = t.getGoalAmount() != null ? t.getGoalAmount() : goalSum;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId()); m.put("name", t.getName()); m.put("destination", t.getDestination());
            m.put("startDate", t.getStartDate() == null ? null : t.getStartDate().toString());
            m.put("endDate", t.getEndDate() == null ? null : t.getEndDate().toString());
            m.put("goalAmount", t.getGoalAmount()); m.put("goal", goal); m.put("raised", raised);
            m.put("percent", goal.signum() > 0 ? raised.multiply(BigDecimal.valueOf(100)).divide(goal, 0, RoundingMode.DOWN).intValue() : null);
            m.put("note", t.getNote()); m.put("team", team);
            out.add(m);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> saveTrip(String clientId, Long id, String name, String destination, LocalDate start, LocalDate end,
                                        BigDecimal goal, String note, String user) {
        String n = required(name, 200, "A trip name");
        if (start != null && end != null && end.isBefore(start)) throw new OutreachException("The trip ends before it starts.");
        MissionTrip t;
        if (id == null) {
            t = new MissionTrip();
            t.setAppClientId(clientId); t.setCreatedBy(user); t.setCreatedAt(LocalDateTime.now());
        } else {
            t = trips.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That trip was not found."));
        }
        t.setName(n); t.setDestination(clean(destination, 200, "The destination")); t.setStartDate(start); t.setEndDate(end);
        t.setGoalAmount(money(goal, "The goal")); t.setNote(clean(note, 500, "The note"));
        return Map.of("id", trips.save(t).getId());
    }

    @Transactional
    public void removeTrip(String clientId, Long id) {
        MissionTrip t = trips.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That trip was not found."));
        participants.deleteAll(participants.findByAppClientIdAndTripId(clientId, id));
        trips.delete(t);
    }

    @Transactional
    public Map<String, Object> saveParticipant(String clientId, Long tripId, Long id, String name, BigDecimal goal, BigDecimal raised) {
        trips.findByIdAndAppClientId(tripId, clientId).orElseThrow(() -> new OutreachException("That trip was not found."));
        String n = required(name, 150, "The team member's name");
        MissionTripParticipant p;
        if (id == null) {
            if (participants.findByAppClientIdAndTripId(clientId, tripId).size() >= 500) throw new OutreachException("A trip can list up to 500 team members.");
            p = new MissionTripParticipant();
            p.setAppClientId(clientId); p.setTripId(tripId); p.setCreatedAt(LocalDateTime.now());
        } else {
            p = participants.findByIdAndAppClientId(id, clientId).filter(x -> x.getTripId().equals(tripId))
                    .orElseThrow(() -> new OutreachException("That team member was not found."));
        }
        p.setName(n); p.setGoalAmount(money(goal, "The goal")); p.setRaisedAmount(money(raised, "The amount raised"));
        return Map.of("id", participants.save(p).getId());
    }

    @Transactional
    public void removeParticipant(String clientId, Long tripId, Long id) {
        participants.delete(participants.findByIdAndAppClientId(id, clientId).filter(x -> x.getTripId().equals(tripId))
                .orElseThrow(() -> new OutreachException("That team member was not found.")));
    }

    // ------------------------------------------------------------------ pantry stock

    public Map<String, Object> stock(String clientId) {
        Map<Long, BigDecimal> onHand = new HashMap<>();
        List<OutreachStockMove> moves = stockMoves.findByAppClientIdOrderByMovedOnDescIdDesc(clientId);
        for (OutreachStockMove mv : moves) onHand.merge(mv.getItemId(), "IN".equals(mv.getDirection()) ? mv.getQuantity() : mv.getQuantity().negate(), BigDecimal::add);
        Map<Long, String> names = new HashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();
        for (OutreachStockItem i : stockItems.findByAppClientIdOrderByNameAsc(clientId)) {
            names.put(i.getId(), i.getName());
            BigDecimal have = nz(onHand.get(i.getId()));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", i.getId()); m.put("name", i.getName()); m.put("unit", i.getUnit()); m.put("lowLevel", i.getLowLevel());
            m.put("active", i.isActive()); m.put("onHand", have);
            m.put("low", i.getLowLevel() != null && have.compareTo(i.getLowLevel()) <= 0);
            items.add(m);
        }
        List<Map<String, Object>> recent = new ArrayList<>();
        for (OutreachStockMove mv : moves) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", mv.getId()); m.put("itemId", mv.getItemId()); m.put("item", names.getOrDefault(mv.getItemId(), ""));
            m.put("date", mv.getMovedOn().toString()); m.put("direction", mv.getDirection()); m.put("quantity", mv.getQuantity());
            m.put("source", mv.getSource()); m.put("fromDistribution", mv.getDistributionId() != null);
            recent.add(m);
            if (recent.size() >= 200) break;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items); out.put("moves", recent);
        return out;
    }

    @Transactional
    public Map<String, Object> saveStockItem(String clientId, Long id, String name, String unit, BigDecimal lowLevel, Boolean active) {
        String n = required(name, 150, "An item name");
        if (lowLevel != null && (lowLevel.signum() < 0 || lowLevel.compareTo(MAX_MONEY) > 0)) throw new OutreachException("The running-low level is not valid.");
        for (OutreachStockItem other : stockItems.findByAppClientIdOrderByNameAsc(clientId)) {
            if (other.getName().equalsIgnoreCase(n) && !other.getId().equals(id)) throw new OutreachException("There is already an item called " + other.getName() + ".");
        }
        OutreachStockItem i;
        if (id == null) {
            i = new OutreachStockItem();
            i.setAppClientId(clientId); i.setCreatedAt(LocalDateTime.now());
        } else {
            i = stockItems.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That item was not found."));
        }
        i.setName(n); i.setUnit(clean(unit, 30, "The unit")); i.setLowLevel(lowLevel == null ? null : lowLevel.setScale(2, RoundingMode.HALF_UP));
        if (active != null) i.setActive(active);
        return Map.of("id", stockItems.save(i).getId());
    }

    @Transactional
    public Map<String, Object> removeStockItem(String clientId, Long id) {
        OutreachStockItem i = stockItems.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That item was not found."));
        if (stockMoves.countByAppClientIdAndItemId(clientId, id) > 0) {
            i.setActive(false); stockItems.save(i);
            return Map.of("removed", false, "deactivated", true);
        }
        stockItems.delete(i);
        return Map.of("removed", true, "deactivated", false);
    }

    @Transactional
    public Map<String, Object> addStockMove(String clientId, Long itemId, LocalDate date, String direction, BigDecimal quantity, String source, String user, LocalDate today) {
        if (itemId == null) throw new OutreachException("Choose an item.");
        stockItems.findByIdAndAppClientId(itemId, clientId).orElseThrow(() -> new OutreachException("That item was not found."));
        if (date == null) throw new OutreachException("Enter the date.");
        if (date.isAfter(today.plusDays(1))) throw new OutreachException("The date cannot be in the future.");
        String dir = direction == null ? "" : direction.trim().toUpperCase(Locale.ROOT);
        if (!"IN".equals(dir) && !"OUT".equals(dir)) throw new OutreachException("Choose whether the goods came in or went out.");
        if (quantity == null || quantity.signum() <= 0 || quantity.compareTo(MAX_MONEY) > 0) throw new OutreachException("Enter how many.");
        OutreachStockMove mv = new OutreachStockMove();
        mv.setAppClientId(clientId); mv.setItemId(itemId); mv.setMovedOn(date); mv.setDirection(dir);
        mv.setQuantity(quantity.setScale(2, RoundingMode.HALF_UP)); mv.setSource(clean(source, 200, "The source"));
        mv.setCreatedBy(user); mv.setCreatedAt(LocalDateTime.now());
        return Map.of("id", stockMoves.save(mv).getId());
    }

    /** A row made by a distribution is removed with that distribution, not here. */
    @Transactional
    public void removeStockMove(String clientId, Long id) {
        OutreachStockMove mv = stockMoves.findByIdAndAppClientId(id, clientId).orElseThrow(() -> new OutreachException("That entry was not found."));
        if (mv.getDistributionId() != null) throw new OutreachException("This entry belongs to a distribution. Remove or change the distribution instead.");
        stockMoves.delete(mv);
    }
}
