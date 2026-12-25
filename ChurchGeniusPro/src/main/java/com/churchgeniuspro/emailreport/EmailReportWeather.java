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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * An optional one-line local forecast for the reports (2026-12-25). Off unless the Service
 * Admin switches it on.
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

    private String read(String clientId) throws Exception {
        ServiceClient sc = clients.findByClientId(clientId).orElse(null);
        if (sc == null) return NONE;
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
