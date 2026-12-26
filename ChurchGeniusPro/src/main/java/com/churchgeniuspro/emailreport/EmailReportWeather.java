package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.common.States;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.repository.ServiceClientRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * The optional local forecast for the reports (2026-12-25; facts for the friendly opening
 * 2026-12-26). Off unless the Service Admin switches it on.
 *
 * <p>Free public United States government services only, no key and no account: the Census
 * Bureau geocoder turns the church's registered address into coordinates (once per address),
 * and the National Weather Service gives today's forecast (once per church per day). Only
 * the church's own address is sent; no person's data. Every call has a short timeout, and
 * any failure simply means the report goes out without a forecast. Churches outside the
 * United States get none.
 */
@Service
public class EmailReportWeather {

    private static final Logger log = LoggerFactory.getLogger(EmailReportWeather.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NONE = "";

    private final ServiceClientRepository clients;
    private Function<String, String> fetch = EmailReportWeather::get;
    private final Map<String, String> coordinates = new ConcurrentHashMap<>();   // address -> "lat,lon" or ""
    private final Map<String, String> forecasts = new ConcurrentHashMap<>();     // clientId|date -> sentence or ""
    private final Map<String, Outlook> outlooks = new ConcurrentHashMap<>();     // clientId|date -> facts or NO_OUTLOOK

    /**
     * The day's weather as facts, for the friendly opening of a report (2026-12-26). Every
     * value is what the National Weather Service returned; nothing is estimated here.
     *
     * @param city        the church's city, may be empty
     * @param condition   the Service's short description of the period, e.g. "Mostly Sunny"
     * @param temperature the period's temperature (the high for a daytime period, the low for a night one)
     * @param daytime     whether the period described is a daytime one
     * @param wetKind     "rain", "snow" or null when neither is forecast for the rest of the day
     * @param wetChance   the highest chance of it in those hours, percent, or null when not given
     * @param wetFrom     the first hour it is forecast, local time at the church
     * @param wetTo       the end of the last hour it is forecast today
     * @param alertEvent  the name of an active severe alert, e.g. "Winter Storm Warning", or null
     * @param alertEnds   when that alert ends, local time, or null when not given
     */
    public record Outlook(String city, String condition, int temperature, boolean daytime,
                          String wetKind, Integer wetChance, LocalDateTime wetFrom, LocalDateTime wetTo,
                          String alertEvent, LocalDateTime alertEnds) {
        public boolean wet() { return wetKind != null; }
        public boolean alert() { return alertEvent != null; }
    }

    private static final Outlook NO_OUTLOOK = new Outlook("", "", 0, true, null, null, null, null, null, null);

    public EmailReportWeather(ServiceClientRepository clients) { this.clients = clients; }

    /** Test seam: how a URL is read (the body, or null on any failure). */
    void setFetch(Function<String, String> fetch) { this.fetch = fetch; }

    /** Today's forecast sentence for the church, or null. Never throws. */
    public String todayFor(String clientId, LocalDate today) {
        if (clientId == null) return null;
        String key = clientId + "|" + today;
        String cached = forecasts.get(key);
        if (cached == null) {
            if (forecasts.size() > 5000) forecasts.clear();
            try { cached = read(clientId); }
            catch (Exception e) { cached = NONE; log.debug("Email report weather unavailable ({})", e.getClass().getSimpleName()); }
            forecasts.put(key, cached == null ? NONE : cached);
        }
        return cached == null || cached.isEmpty() ? null : cached;
    }

    /**
     * The day's weather facts for the church, or null when they cannot be had. Never throws.
     * Read once per church per day: the forecast, the hourly forecast and the active alerts.
     */
    public Outlook outlookFor(String clientId, LocalDate today) {
        if (clientId == null) return null;
        String key = clientId + "|" + today;
        Outlook cached = outlooks.get(key);
        if (cached == null) {
            if (outlooks.size() > 5000) outlooks.clear();
            try { cached = readOutlook(clientId, today); }
            catch (Exception e) { cached = NO_OUTLOOK; log.debug("Email report weather unavailable ({})", e.getClass().getSimpleName()); }
            if (cached == null) cached = NO_OUTLOOK;
            outlooks.put(key, cached);
        }
        return cached == NO_OUTLOOK ? null : cached;
    }

    private Outlook readOutlook(String clientId, LocalDate today) throws Exception {
        ServiceClient sc = clients.findByClientId(clientId).orElse(null);
        String at = sc == null ? NONE : point(sc);
        if (at.isEmpty()) return null;
        String points = fetch.apply("https://api.weather.gov/points/" + at);
        if (points == null) return null;
        JsonNode links = JSON.readTree(points).path("properties");
        String url = links.path("forecast").asText("");
        if (!url.startsWith("https://api.weather.gov/")) return null;
        String forecast = fetch.apply(url);
        if (forecast == null) return null;
        // Today's daytime period when there still is one; otherwise the period in force now.
        JsonNode periods = JSON.readTree(forecast).path("properties").path("periods"), p = periods.path(0);
        for (int i = 0; i < Math.min(3, periods.size()); i++) {
            JsonNode c = periods.path(i);
            LocalDateTime start = time(c.path("startTime").asText(""));
            if (c.path("isDaytime").asBoolean(false) && start != null && start.toLocalDate().equals(today)) { p = c; break; }
        }
        String what = text(p.path("shortForecast").asText(""));
        if (what.isEmpty() || what.length() > 120 || !p.path("temperature").isNumber()) return null;
        if (!"F".equalsIgnoreCase(p.path("temperatureUnit").asText("F"))) return null;
        boolean daytime = !p.has("isDaytime") || p.path("isDaytime").asBoolean(true);

        // Rain or snow in the hours left today. Best effort: without it the greeting has no timing.
        String wetKind = null; Integer chance = null; LocalDateTime from = null, to = null;
        String hourlyUrl = links.path("forecastHourly").asText("");
        String hourly = hourlyUrl.startsWith("https://api.weather.gov/") ? fetch.apply(hourlyUrl) : null;
        if (hourly != null) {
            for (JsonNode h : JSON.readTree(hourly).path("properties").path("periods")) {
                LocalDateTime start = time(h.path("startTime").asText(""));
                if (start == null || !start.toLocalDate().equals(today)) { if (start != null && start.toLocalDate().isAfter(today)) break; continue; }
                String kind = wetKind(h.path("shortForecast").asText(""));
                int pop = h.path("probabilityOfPrecipitation").path("value").asInt(-1);
                if (kind == null || (pop >= 0 && pop < 30)) continue;
                if (wetKind == null) { wetKind = kind; from = start; }
                else if ("snow".equals(kind)) wetKind = "snow";          // snow is the one to warn about
                to = start.plusHours(1);
                if (pop >= 0 && (chance == null || pop > chance)) chance = pop;
            }
        }

        // An active severe alert for the church's own point. Best effort as well.
        String event = null; LocalDateTime ends = null; int rank = 0;
        String alerts = fetch.apply("https://api.weather.gov/alerts/active?point=" + at);
        if (alerts != null) {
            for (JsonNode f : JSON.readTree(alerts).path("features")) {
                JsonNode a = f.path("properties");
                String name = text(a.path("event").asText(""));
                String severity = a.path("severity").asText("");
                int r = "Extreme".equals(severity) ? 3 : "Severe".equals(severity) ? 2 : name.endsWith("Warning") ? 1 : 0;
                if (r == 0 || name.isEmpty() || name.length() > 60 || r <= rank) continue;
                rank = r; event = name;
                ends = time(a.path("ends").asText(""));
                if (ends == null) ends = time(a.path("expires").asText(""));
            }
        }
        return new Outlook(text(sc.getCity()), what, p.path("temperature").asInt(), daytime, wetKind, chance, from, to, event, ends);
    }

    /** "rain", "snow" or null for one hour's short forecast. */
    static String wetKind(String shortForecast) {
        String s = shortForecast == null ? "" : shortForecast.toLowerCase(Locale.US);
        if (s.contains("snow") || s.contains("sleet") || s.contains("freezing") || s.matches(".*\\b(ice|icy)\\b.*") || s.contains("wintry") || s.contains("blizzard")) return "snow";
        if (s.contains("rain") || s.contains("shower") || s.contains("thunderstorm") || s.contains("drizzle")) return "rain";
        return null;
    }

    /** The Service gives times with the place's own offset, so the local part is the church's clock. */
    private static LocalDateTime time(String iso) {
        if (iso == null || iso.isBlank()) return null;
        try { return OffsetDateTime.parse(iso).toLocalDateTime(); } catch (RuntimeException e) { return null; }
    }

    /** "lat,lon" for the church's registered address, or "" when it is abroad, incomplete or not found. */
    private String point(ServiceClient sc) throws Exception {
        String country = sc.getCountry() == null ? "" : sc.getCountry().trim().toUpperCase();
        if (!(country.isEmpty() || country.equals("USA") || country.equals("US") || country.equals("UNITED STATES"))) return NONE;
        String street = text(sc.getAddressLine1()), city = text(sc.getCity()), zip = text(sc.getPinCode());
        if (street.isEmpty() || (city.isEmpty() && zip.isEmpty())) return NONE;
        String address = street + ", " + city + ", " + state(sc.getState()) + " " + zip;
        String at = coordinates.get(address);
        if (at == null) {
            at = NONE;
            String body = fetch.apply("https://geocoding.geo.census.gov/geocoder/locations/onelineaddress?benchmark=Public_AR_Current&format=json&address="
                    + URLEncoder.encode(address, StandardCharsets.UTF_8));
            if (body != null) {
                JsonNode c = JSON.readTree(body).path("result").path("addressMatches").path(0).path("coordinates");
                if (c.path("x").isNumber() && c.path("y").isNumber()) {
                    at = String.format(java.util.Locale.US, "%.4f,%.4f", c.path("y").asDouble(), c.path("x").asDouble());
                }
            }
            if (coordinates.size() > 5000) coordinates.clear();
            coordinates.put(address, at);
        }
        return at;
    }

    private String read(String clientId) throws Exception {
        ServiceClient sc = clients.findByClientId(clientId).orElse(null);
        if (sc == null) return NONE;
        String at = point(sc);
        String city = text(sc.getCity());
        if (at.isEmpty()) return NONE;
        String points = fetch.apply("https://api.weather.gov/points/" + at);
        if (points == null) return NONE;
        String url = JSON.readTree(points).path("properties").path("forecast").asText("");
        if (!url.startsWith("https://api.weather.gov/")) return NONE;
        String forecast = fetch.apply(url);
        if (forecast == null) return NONE;
        JsonNode p = JSON.readTree(forecast).path("properties").path("periods").path(0);
        String what = p.path("shortForecast").asText("").trim();
        if (what.isEmpty() || what.length() > 120 || !p.path("temperature").isNumber()) return NONE;
        String name = p.path("name").asText("Today").trim();
        return "Weather" + (city.isEmpty() ? "" : " in " + city) + ", " + (name.length() > 30 ? "today" : name.toLowerCase()) + ": " + what + ", "
                + p.path("temperature").asInt() + "\u00b0" + p.path("temperatureUnit").asText("F") + ". Source: National Weather Service.";
    }

    private static String text(String s) { return s == null ? "" : s.replaceAll("[\\p{Cntrl}]", " ").trim(); }

    /** The church form stores the state as a number; older rows hold the abbreviation. */
    private static String state(String s) {
        String t = text(s);
        try { String code = States.getCode(Integer.parseInt(t)); return code == null ? "" : code; }
        catch (RuntimeException e) { return t; }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private static String get(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(4))
                    .header("User-Agent", "ChurchGeniusPro (support@churchgeniuspro.com)").header("Accept", "application/json").GET().build();
            HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            return res.statusCode() == 200 ? res.body() : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }
}
