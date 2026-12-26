package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportBuilder.DayMeeting;
import com.churchgeniuspro.emailreport.EmailReportWeather.Outlook;
import com.churchgeniuspro.emailreport.ReportFrequency.Period;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

/**
 * The friendly opening of a report (2026-12-26): a greeting, the day's weather with a
 * useful suggestion, a note about church meetings when rain, snow or a severe alert is
 * forecast, and a sentence that leads into the report.
 *
 * <p>Written from fixed phrasings, not by a model: every temperature, chance, time and
 * alert name is the one the National Weather Service returned, and every meeting is one
 * on the church's own calendar. The phrasing is picked by the date and the recipient, so
 * consecutive reports differ and two people do not read the same words. With no weather
 * the opening is the greeting and the lead-in alone.
 *
 * <p>The app does not record whether a meeting is held online, so nothing here says so;
 * a place is named only when the meeting has a street address stored.
 */
public final class EmailReportGreeting {

    private EmailReportGreeting() {}

    /** The two parts the email shows: the hello line and the paragraph under it. */
    public record Opening(String hello, String paragraph) {}

    /**
     * @param now      the time of sending (church clock); decides "Good morning / afternoon / evening"
     * @param outlook  the day's weather facts, or null when there are none
     * @param meetings today's meetings, or null when the recipient may not see Meetings
     * @param empty    whether the report has no sections
     * @param seed     varies the phrasing per recipient (the login's id)
     */
    public static Opening compose(String firstName, ReportFrequency f, Period period, LocalDate today, LocalTime now,
                                  Outlook outlook, List<DayMeeting> meetings, boolean empty, long seed) {
        long pick = today.toEpochDay() * 31 + seed * 7;
        String part = now == null || now.getHour() < 12 ? "morning" : now.getHour() < 17 ? "afternoon" : "evening";
        String name = firstName == null ? "" : firstName.trim();
        String hello = "Good " + part + (name.isEmpty() ? "" : ", " + name) + "!";

        List<String> s = new ArrayList<>();
        s.add(wish(today, pick));
        if (outlook != null) {
            s.add(weather(outlook, part, pick));
            String note = meetingNote(outlook, meetings, today);
            if (note != null) s.add(note);
            if (!outlook.alert()) s.add(blessing(pick));
        }
        s.add(empty ? "Nothing new was recorded in this period." : leadIn(f, period, pick));
        StringBuilder out = new StringBuilder();
        for (String x : s) if (x != null && !x.isEmpty()) out.append(out.length() == 0 ? "" : " ").append(x);
        return new Opening(hello, out.toString());
    }

    // ── the pieces ──────────────────────────────────────────────────────────

    /** A holiday wish on the day and the day after; otherwise a plain friendly line. */
    static String wish(LocalDate d, long pick) {
        int m = d.getMonthValue(), day = d.getDayOfMonth();
        if (m == 12 && day == 25) return "Merry Christmas!";
        if (m == 12 && day == 26) return "Hope you had a wonderful Christmas.";
        if (m == 1 && day == 1) return "Happy New Year!";
        if (m == 1 && day == 2) return "Hope the new year is off to a good start.";
        LocalDate easter = easter(d.getYear());
        if (d.equals(easter)) return "Happy Easter!";
        if (d.equals(easter.plusDays(1))) return "Hope you had a joyful Easter.";
        LocalDate thanksgiving = LocalDate.of(d.getYear(), 11, 1).with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY));
        if (d.equals(thanksgiving)) return "Happy Thanksgiving!";
        if (d.equals(thanksgiving.plusDays(1))) return "Hope you had a wonderful Thanksgiving.";
        return of(pick, "Hope you are doing well.", "Hope this finds you well.", "Hope your week is going well.", "It is good to be with you again.");
    }

    static String weather(Outlook o, String part, long pick) {
        String in = o.city().isEmpty() ? "" : " in " + o.city();
        String temp = o.temperature() + "\u00b0F";
        String sky = o.condition().toLowerCase(java.util.Locale.US);
        if (o.alert()) {
            return "Please take care today: the National Weather Service has issued a " + o.alertEvent()
                    + (o.city().isEmpty() ? " for your area" : " for the " + o.city() + " area")
                    + (o.alertEnds() == null ? "" : ", in effect until " + when(o.alertEnds(), null)) + "."
                    + " Safety comes first, so please avoid travel that is not necessary.";
        }
        String base;
        // A plain description ("sunny", "mostly cloudy") reads well as "a sunny day"; a longer one
        // ("chance rain showers then partly sunny") is quoted as the forecast instead.
        boolean plainSky = sky.split(" ").length <= 2 && !sky.matches(".*\\b(chance|likely|then|and|slight)\\b.*");
        String where = in.isEmpty() ? "" : " for " + o.city();
        if (!o.daytime()) {
            base = plainSky ? "Tonight" + in + " looks " + sky + ", with a low near " + temp + "."
                            : "The forecast" + where + " tonight is " + sky + ", with a low near " + temp + ".";
        } else if (plainSky) {
            base = of(pick, "It looks like a " + sky + " day" + in + ", with a high near " + temp + ".",
                    "Today" + in + " looks " + sky + ", with a high near " + temp + ".",
                    "The forecast" + where + " is " + sky + ", with a high near " + temp + ".");
        } else {
            base = "The forecast" + where + " today is " + sky + ", with a high near " + temp + ".";
        }
        if (o.wet()) {
            String at = o.wetFrom() == null ? "later today" : "around " + clock(o.wetFrom().toLocalTime());
            String chance = o.wetChance() == null ? "" : " (" + o.wetChance() + "% chance)";
            if ("snow".equals(o.wetKind())) {
                return base + " Snow or ice is expected " + at + chance + ". "
                        + of(pick, "Please be careful if you need to drive, as the roads could become slippery.",
                                "Please allow extra time and take care on the roads.");
            }
            return base + " Rain is expected " + at + chance + ", "
                    + of(pick, "so don't forget your umbrella if you are going out.", "so keep an umbrella handy if you are heading out.");
        }
        if (o.temperature() >= 85) {
            return base + " " + of(pick, "Stay hydrated and take care if you are spending time outdoors.",
                    "It will be warm, so drink plenty of water if you are out and about.");
        }
        if (o.temperature() <= 32) {
            return base + " " + of(pick, "It will be freezing, so bundle up if you are heading outside.",
                    "Bundle up well if you need to be outdoors.");
        }
        if (o.temperature() <= 50) {
            return base + " " + of(pick, "Remember to grab a jacket if you are heading outside.",
                    "It will be chilly, so a jacket is a good idea if you are going out.");
        }
        if (o.daytime() && (sky.contains("sunny") || sky.contains("clear"))) {
            return base + " " + of(pick, "Hope you get a chance to enjoy the sunshine.", "A lovely day to spend a little time outdoors.");
        }
        return base;
    }

    /**
     * What the weather means for today's meetings. Null when the weather is fine, or the
     * recipient may not see Meetings. A meeting with no stored start time is never placed in
     * a weather window, because nothing says when it is.
     */
    static String meetingNote(Outlook o, List<DayMeeting> meetings, LocalDate today) {
        if (meetings == null || !(o.wet() || o.alert())) return null;
        LocalTime from, to;
        if (o.alert()) {
            from = LocalTime.MIN;
            to = o.alertEnds() == null || !o.alertEnds().toLocalDate().equals(today) ? LocalTime.MAX : o.alertEnds().toLocalTime();
        } else {
            if (o.wetFrom() == null) return null;
            from = o.wetFrom().toLocalTime().minusHours(o.wetFrom().getHour() == 0 ? 0 : 1);     // the drive there counts
            to = o.wetTo() == null || !o.wetTo().toLocalDate().equals(today) ? LocalTime.MAX : o.wetTo().toLocalTime();
        }
        DayMeeting hit = null;
        for (DayMeeting m : meetings) {
            if (m.start() == null || m.start().isBefore(from) || m.start().isAfter(to)) continue;
            if (hit == null || m.start().isBefore(hit.start())) hit = m;
        }
        if (hit == null) {
            if (o.alert()) return "No church meetings are on the calendar during that time, so staying home is the safest choice if conditions worsen.";
            if ("snow".equals(o.wetKind())) return "No church meetings are on the calendar around that time, so it is a good time to stay in if the roads get bad.";
            return "No church meetings are on the calendar around that time.";
        }
        String what = hit.name() + " is on the calendar at " + clock(hit.start()) + (hit.place().isEmpty() ? "" : " (" + hit.place() + ")");
        if (o.alert()) return what + ". Please check with your team before anyone travels.";
        if ("snow".equals(o.wetKind())) return what + ", so please allow extra time and drive carefully.";
        return what + ", so remember your umbrella.";
    }

    static String blessing(long pick) {
        return of(pick / 3, "Have a blessed day!", "Wishing you a wonderful day.", "", "Hope you have a wonderful and blessed day!");
    }

    static String leadIn(ReportFrequency f, Period p, long pick) {
        switch (f) {
            case WEEKLY:  return of(pick, "Here is what happened over the last seven days.", "Here's a look back at the last seven days.", "Here is your week in review.");
            case MONTHLY: return of(pick, "Here is what happened in " + p.label() + ".", "Here's your look back at " + p.label() + ".");
            case YEARLY:  return of(pick, "Here is a look back at " + p.label() + ".", "Here's the story of " + p.label() + ".");
            default:
                if (!p.singleDay()) return "Here is what happened over the last seven days.";
                return of(pick, "Here is what happened yesterday.", "Here's a quick look at yesterday.", "Here is yesterday at a glance.");
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static String of(long pick, String... options) {
        return options[(int) Math.floorMod(pick, (long) options.length)];
    }

    /** "2 PM", "6:30 PM". */
    static String clock(LocalTime t) {
        int h = t.getHour() % 12 == 0 ? 12 : t.getHour() % 12;
        return h + (t.getMinute() == 0 ? "" : ":" + String.format("%02d", t.getMinute())) + (t.getHour() < 12 ? " AM" : " PM");
    }

    private static String when(LocalDateTime t, LocalDate today) {
        return clock(t.toLocalTime()) + " " + t.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.US);
    }

    /** Western Easter Sunday (the anonymous Gregorian computus). */
    static LocalDate easter(int year) {
        int a = year % 19, b = year / 100, c = year % 100, d = b / 4, e = b % 4, f = (b + 8) / 25, g = (b - f + 1) / 3;
        int h = (19 * a + b - d - g + 15) % 30, i = c / 4, k = c % 4, l = (32 + 2 * e + 2 * i - h - k) % 7, m = (a + 11 * h + 22 * l) / 451;
        int month = (h + l - 7 * m + 114) / 31, day = (h + l - 7 * m + 114) % 31 + 1;
        return LocalDate.of(year, month, day);
    }
}
