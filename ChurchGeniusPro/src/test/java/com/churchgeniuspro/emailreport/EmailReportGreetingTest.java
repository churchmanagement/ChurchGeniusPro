package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportBuilder.Block;
import com.churchgeniuspro.emailreport.EmailReportBuilder.DayMeeting;
import com.churchgeniuspro.emailreport.EmailReportBuilder.Report;
import com.churchgeniuspro.emailreport.EmailReportGreeting.Opening;
import com.churchgeniuspro.emailreport.EmailReportWeather.Outlook;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.repository.ServiceClientRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The friendly opening of a report (2026-12-26): only facts from the forecast and the calendar. */
class EmailReportGreetingTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 10);          // an ordinary Tuesday
    private static final ReportFrequency.Period WEEK = ReportFrequency.WEEKLY.periodFor(DAY);

    private static Outlook sky(String condition, int temp) {
        return new Outlook("Olathe", condition, temp, true, null, null, null, null, null, null);
    }

    private static Opening open(LocalDate day, Outlook o, List<DayMeeting> meetings) {
        return EmailReportGreeting.compose("Anson", ReportFrequency.WEEKLY, ReportFrequency.WEEKLY.periodFor(day), day, null, o, meetings, false, 7);
    }

    @Test @DisplayName("cold, hot, freezing and sunny days each get their own suggestion, with the forecast's own figures")
    void conditions() {
        Opening cold = open(DAY, sky("Sunny", 47), null);
        assertThat(cold.hello()).isEqualTo("Good morning, Anson!");
        assertThat(cold.paragraph()).contains("sunny", "Olathe", "47\u00b0F").containsIgnoringCase("jacket").doesNotContain("umbrella", "Weather in", "Source:");
        assertThat(open(DAY, sky("Sunny", 92), null).paragraph()).contains("92\u00b0F").containsAnyOf("hydrated", "plenty of water");
        assertThat(open(DAY, sky("Mostly Cloudy", 20), null).paragraph()).containsIgnoringCase("bundle up");
        assertThat(open(DAY, sky("Sunny", 72), null).paragraph()).containsAnyOf("sunshine", "outdoors");
        assertThat(open(DAY, sky("Partly Cloudy", 68), null).paragraph()).contains("partly cloudy", "68\u00b0F").doesNotContain("jacket", "sunshine");
        assertThat(open(DAY, sky("Chance Rain Showers then Partly Sunny", 60), null).paragraph())
                .contains("The forecast for Olathe today is chance rain showers then partly sunny").doesNotContain("a chance rain");
        Outlook night = new Outlook("Olathe", "Clear", 30, false, null, null, null, null, null, null);
        assertThat(open(DAY, night, null).paragraph()).contains("Tonight in Olathe looks clear", "low near 30\u00b0F").doesNotContain("sunshine");
        // every sentence ends in the lead-in to the report
        assertThat(cold.paragraph()).containsAnyOf("last seven days", "week in review");
    }

    @Test @DisplayName("rain and snow: time and chance from the forecast; meetings named only from the calendar, only for those who may see them")
    void wetAndMeetings() {
        LocalDateTime two = DAY.atTime(14, 0);
        Outlook rain = new Outlook("Olathe", "Showers", 58, true, "rain", 60, two, DAY.atTime(17, 0), null, null);
        List<DayMeeting> meetings = List.of(new DayMeeting("Bible Study", LocalTime.of(15, 30), "12 Elm St"),
                new DayMeeting("Morning Prayer", LocalTime.of(7, 0), ""), new DayMeeting("Untimed", null, ""));
        String p = open(DAY, rain, meetings).paragraph();
        assertThat(p).contains("Rain is expected around 2 PM (60% chance)", "umbrella", "Bible Study is on the calendar at 3:30 PM (12 Elm St)")
                .doesNotContain("Morning Prayer", "Untimed", "online", "Online");
        assertThat(open(DAY, rain, List.of(new DayMeeting("Morning Prayer", LocalTime.of(7, 0), ""))).paragraph())
                .contains("No church meetings are on the calendar around that time.");
        assertThat(open(DAY, rain, null).paragraph()).as("no Meetings permission: nothing about meetings").doesNotContain("meeting", "calendar");

        Outlook snow = new Outlook("Olathe", "Snow", 28, true, "snow", null, two, DAY.atTime(20, 0), null, null);
        String s = open(DAY, snow, List.of(new DayMeeting("Choir", LocalTime.of(18, 30), ""))).paragraph();
        assertThat(s).contains("Snow or ice is expected around 2 PM.", "Choir is on the calendar at 6:30 PM, so please allow extra time and drive carefully.").doesNotContain("%");
        assertThat(open(DAY, snow, List.of()).paragraph()).contains("stay in if the roads get bad");
        // fine weather never mentions meetings
        assertThat(open(DAY, sky("Sunny", 70), meetings).paragraph()).doesNotContain("calendar");
    }

    @Test @DisplayName("a severe alert comes first, names the official event and never suggests travelling")
    void alert() {
        Outlook o = new Outlook("Olathe", "Snow", 25, true, "snow", 90, DAY.atTime(9, 0), DAY.atTime(23, 0), "Winter Storm Warning", DAY.atTime(18, 0));
        String none = open(DAY, o, List.of()).paragraph();
        assertThat(none).contains("the National Weather Service has issued a Winter Storm Warning for the Olathe area, in effect until 6 PM Tuesday",
                "avoid travel that is not necessary", "staying home is the safest choice").doesNotContain("blessed day", "umbrella", "enjoy");
        String some = open(DAY, o, List.of(new DayMeeting("Elders", LocalTime.of(10, 0), ""), new DayMeeting("Late", LocalTime.of(19, 0), ""))).paragraph();
        assertThat(some).contains("Elders is on the calendar at 10 AM. Please check with your team before anyone travels.").doesNotContain("Late is");
    }

    @Test @DisplayName("no weather: a friendly greeting and the lead-in only; wording varies by day and person; holidays are greeted")
    void plainAndVaried() {
        Opening plain = open(DAY, null, null);
        assertThat(plain.paragraph()).doesNotContain("\u00b0F", "forecast", "Weather").containsAnyOf("last seven days", "week in review");
        Opening empty = EmailReportGreeting.compose("", ReportFrequency.DAILY, ReportFrequency.DAILY.periodFor(DAY), DAY, LocalTime.of(21, 0), null, null, true, 1);
        assertThat(empty.hello()).isEqualTo("Good evening!");
        assertThat(empty.paragraph()).endsWith("Nothing new was recorded in this period.");
        assertThat(EmailReportGreeting.compose("A", ReportFrequency.DAILY, WEEK, DAY, LocalTime.of(13, 0), null, null, false, 1).hello()).isEqualTo("Good afternoon, A!");

        Set<String> seen = new HashSet<>();
        for (int d = 0; d < 14; d++) for (long who = 1; who <= 3; who++) {
            seen.add(EmailReportGreeting.compose("A", ReportFrequency.DAILY, ReportFrequency.DAILY.periodFor(DAY.plusDays(d)), DAY.plusDays(d), null,
                    sky("Sunny", 47), null, false, who).paragraph());
        }
        assertThat(seen.size()).as("wording varies").isGreaterThan(6);
        for (String x : seen) assertThat(x).contains("47\u00b0F", "Olathe");

        assertThat(open(LocalDate.of(2026, 12, 25), null, null).paragraph()).startsWith("Merry Christmas!");
        assertThat(open(LocalDate.of(2026, 12, 26), null, null).paragraph()).startsWith("Hope you had a wonderful Christmas.");
        assertThat(open(LocalDate.of(2027, 1, 1), null, null).paragraph()).startsWith("Happy New Year!");
        assertThat(EmailReportGreeting.easter(2026)).isEqualTo(LocalDate.of(2026, 4, 5));
        assertThat(EmailReportGreeting.easter(2027)).isEqualTo(LocalDate.of(2027, 3, 28));
        assertThat(open(LocalDate.of(2027, 3, 28), null, null).paragraph()).startsWith("Happy Easter!");
        assertThat(open(LocalDate.of(2026, 11, 26), null, null).paragraph()).startsWith("Happy Thanksgiving!");
        assertThat(open(LocalDate.of(2026, 11, 27), null, null).paragraph()).startsWith("Hope you had a wonderful Thanksgiving.");
    }

    @Test @DisplayName("the email: one opening paragraph, escaped, with the Weather Service credited in the footer; the old layout without it")
    void rendered() {
        Report report = new Report(List.of(new Block(ReportSection.INCOME, List.of("x"))));
        Opening o = new Opening("Good morning, <Pat>!", "It looks like a sunny day in O'Fallon & Co, with a high near 47\u00b0F.");
        String html = EmailReportRenderer.html("G", "Pat", ReportFrequency.DAILY, ReportFrequency.DAILY.periodFor(DAY), report, "u", false,
                new EmailReportRenderer.Extras(null, List.of(), List.of(), null, null, o, true));
        assertThat(html).contains("Good morning, &lt;Pat&gt;!", "O'Fallon &amp; Co", "Weather forecast: National Weather Service.", ">Accounting<")
                .doesNotContain("Here is what happened yesterday.", "Good morning, Pat.");
        String old = EmailReportRenderer.html("G", "Pat", ReportFrequency.DAILY, ReportFrequency.DAILY.periodFor(DAY), report, "u", false);
        assertThat(old).contains("Good morning, Pat.", "Here is what happened yesterday.").doesNotContain("National Weather Service");
    }

    @Test @DisplayName("weather facts: today's daytime period, rain hours and severe alerts read from the Service; any gap leaves that part out")
    void outlook() {
        ServiceClientRepository clients = mock(ServiceClientRepository.class);
        ServiceClient sc = new ServiceClient(); sc.setClientId("A"); sc.setAddressLine1("100 Main St"); sc.setCity("Olathe"); sc.setState("KS"); sc.setPinCode("66062");
        when(clients.findByClientId("A")).thenReturn(Optional.of(sc));
        LocalDate day = LocalDate.of(2026, 12, 10);
        List<String> calls = new ArrayList<>();
        EmailReportWeather w = new EmailReportWeather(clients);
        w.setFetch(url -> {
            calls.add(url);
            if (url.contains("census.gov")) return "{\"result\":{\"addressMatches\":[{\"coordinates\":{\"x\":-94.8191,\"y\":38.8814}}]}}";
            if (url.contains("/points/")) return "{\"properties\":{\"forecast\":\"https://api.weather.gov/gridpoints/EAX/1,2/forecast\",\"forecastHourly\":\"https://api.weather.gov/gridpoints/EAX/1,2/forecast/hourly\"}}";
            if (url.endsWith("/hourly")) return "{\"properties\":{\"periods\":["
                    + "{\"startTime\":\"2026-12-10T09:00:00-06:00\",\"shortForecast\":\"Cloudy\",\"probabilityOfPrecipitation\":{\"value\":10}},"
                    + "{\"startTime\":\"2026-12-10T13:00:00-06:00\",\"shortForecast\":\"Slight Chance Rain\",\"probabilityOfPrecipitation\":{\"value\":20}},"
                    + "{\"startTime\":\"2026-12-10T14:00:00-06:00\",\"shortForecast\":\"Rain Showers\",\"probabilityOfPrecipitation\":{\"value\":55}},"
                    + "{\"startTime\":\"2026-12-10T15:00:00-06:00\",\"shortForecast\":\"Rain\",\"probabilityOfPrecipitation\":{\"value\":70}},"
                    + "{\"startTime\":\"2026-12-11T02:00:00-06:00\",\"shortForecast\":\"Snow\",\"probabilityOfPrecipitation\":{\"value\":90}}]}}";
            if (url.contains("/alerts/active")) return "{\"features\":["
                    + "{\"properties\":{\"event\":\"Special Weather Statement\",\"severity\":\"Moderate\"}},"
                    + "{\"properties\":{\"event\":\"Flood Warning\",\"severity\":\"Severe\",\"ends\":\"2026-12-10T20:00:00-06:00\"}}]}";
            return "{\"properties\":{\"periods\":["
                    + "{\"name\":\"Overnight\",\"startTime\":\"2026-12-10T02:00:00-06:00\",\"isDaytime\":false,\"shortForecast\":\"Cloudy\",\"temperature\":31,\"temperatureUnit\":\"F\"},"
                    + "{\"name\":\"Thursday\",\"startTime\":\"2026-12-10T06:00:00-06:00\",\"isDaytime\":true,\"shortForecast\":\"Rain Showers\",\"temperature\":52,\"temperatureUnit\":\"F\"}]}}";
        });
        Outlook o = w.outlookFor("A", day);
        assertThat(o.city()).isEqualTo("Olathe");
        assertThat(o.condition()).isEqualTo("Rain Showers");
        assertThat(o.temperature()).isEqualTo(52);
        assertThat(o.daytime()).isTrue();
        assertThat(o.wetKind()).isEqualTo("rain");
        assertThat(o.wetChance()).isEqualTo(70);
        assertThat(o.wetFrom()).isEqualTo(day.atTime(14, 0));
        assertThat(o.wetTo()).isEqualTo(day.atTime(16, 0));
        assertThat(o.alertEvent()).isEqualTo("Flood Warning");
        assertThat(o.alertEnds()).isEqualTo(day.atTime(20, 0));
        assertThat(calls).hasSize(5);
        assertThat(calls.get(0)).contains("100+Main+St");
        assertThat(String.join(" ", calls.subList(1, 5))).as("only the church's point goes to the Weather Service").doesNotContain("Main", "Olathe");
        w.outlookFor("A", day);
        assertThat(calls).as("once a day").hasSize(5);

        // hourly and alerts unavailable: still the day's forecast, with no timing and no alert
        EmailReportWeather partial = new EmailReportWeather(clients);
        partial.setFetch(url -> {
            if (url.contains("census.gov")) return "{\"result\":{\"addressMatches\":[{\"coordinates\":{\"x\":-94.8,\"y\":38.8}}]}}";
            if (url.contains("/points/")) return "{\"properties\":{\"forecast\":\"https://api.weather.gov/gridpoints/EAX/1,2/forecast\"}}";
            if (url.contains("/alerts/")) return null;
            return "{\"properties\":{\"periods\":[{\"name\":\"Today\",\"shortForecast\":\"Sunny\",\"temperature\":45,\"temperatureUnit\":\"F\"}]}}";
        });
        Outlook p = partial.outlookFor("A", day);
        assertThat(p.condition()).isEqualTo("Sunny");
        assertThat(p.wet()).isFalse();
        assertThat(p.alert()).isFalse();

        EmailReportWeather down = new EmailReportWeather(clients);
        down.setFetch(url -> null);
        assertThat(down.outlookFor("A", day)).isNull();
        EmailReportWeather broken = new EmailReportWeather(clients);
        broken.setFetch(url -> { throw new IllegalStateException("x"); });
        assertThat(broken.outlookFor("A", day)).isNull();
        assertThat(broken.outlookFor(null, day)).isNull();

        assertThat(EmailReportWeather.wetKind("Mostly Sunny")).isNull();
        assertThat(EmailReportWeather.wetKind("Nice")).as("'ice' inside a word is not ice").isNull();
        assertThat(EmailReportWeather.wetKind("Patchy Ice")).isEqualTo("snow");
        assertThat(EmailReportWeather.wetKind("Chance Showers And Thunderstorms")).isEqualTo("rain");
    }
}
