package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportBuilder.Block;
import com.churchgeniuspro.emailreport.EmailReportBuilder.Report;
import com.churchgeniuspro.emailreport.ReportFrequency.Period;
import com.churchgeniuspro.emailreport.ReportSection.Part;

import java.util.List;

/**
 * Turns a built report into the email (2026-12-25): one message, administrative part
 * first, then accounting. A part or section with nothing in it is not in the report, so
 * no empty heading is ever drawn. Every value is escaped here.
 */
public final class EmailReportRenderer {

    private EmailReportRenderer() {}

    private static final String BRAND = "#673147";

    public static String subject(String churchName, ReportFrequency f, boolean sample) {
        return name(churchName) + ": your " + f.word() + " report" + (sample ? " (sample)" : "");
    }

    /**
     * @param firstName  may be blank
     * @param settingsUrl absolute link to the Email Reports page
     */
    /** A titled group of sentences shown after the sections: the week ahead, last month at a glance. */
    public record Extra(String title, List<String> lines) {}

    /**
     * What surrounds the sections. Every field may be empty.
     *
     * @param weather       an extra plain line under the greeting (the older one-line forecast); may be null
     * @param opening       the friendly greeting and opening paragraph (2026-12-26); null = the plain
     *                      "Good morning" and "Here is what happened" lines
     * @param weatherCredit whether the opening used the National Weather Service forecast (credited in the footer)
     */
    public record Extras(String weather, List<Extra> groups, List<String> neverUsed, String helpUrl, String assistantUrl,
                         EmailReportGreeting.Opening opening, boolean weatherCredit) {
        public static final Extras NONE = new Extras(null, List.of(), List.of(), null, null);

        public Extras(String weather, List<Extra> groups, List<String> neverUsed, String helpUrl, String assistantUrl) {
            this(weather, groups, neverUsed, helpUrl, assistantUrl, null, false);
        }
    }

    public static String html(String churchName, String firstName, ReportFrequency f, Period p, Report report,
                              String settingsUrl, boolean sample) {
        return html(churchName, firstName, f, p, report, settingsUrl, sample, Extras.NONE);
    }

    public static String html(String churchName, String firstName, ReportFrequency f, Period p, Report report,
                              String settingsUrl, boolean sample, Extras extras) {
        String church = esc(name(churchName));
        StringBuilder h = new StringBuilder(4096);
        h.append("<div style=\"background:#f5f3f4;padding:20px 10px;font-family:-apple-system,'Segoe UI',Roboto,Arial,sans-serif;color:#2b2b2b;\">")
         .append("<div style=\"max-width:620px;margin:0 auto;background:#ffffff;border-radius:12px;overflow:hidden;border:1px solid #e6dfe2;\">")
         .append("<div style=\"background:").append(BRAND).append(";color:#ffffff;padding:22px 26px;\">")
         .append("<div style=\"font-size:20px;font-weight:700;\">").append(church).append("</div>")
         .append("<div style=\"font-size:13px;opacity:.9;margin-top:4px;\">").append(esc(f.label())).append(" report &middot; ").append(esc(p.label())).append("</div>")
         .append("</div><div style=\"padding:22px 26px;font-size:14.5px;line-height:1.6;\">");
        if (sample) {
            h.append("<div style=\"background:#fff8e1;border:1px solid #f1dfa0;border-radius:8px;padding:10px 12px;font-size:13px;margin-bottom:16px;\">")
             .append("This is a sample you asked for. Your regular reports arrive early in the morning.</div>");
        }
        if (extras.opening() != null) {
            h.append("<p style=\"margin:0 0 6px;\">").append(esc(extras.opening().hello())).append("</p>")
             .append("<p style=\"margin:0 0 14px;\">").append(esc(extras.opening().paragraph())).append("</p>");
        } else {
            String hello = firstName == null || firstName.isBlank() ? "Good morning." : "Good morning, " + esc(firstName.trim()) + ".";
            h.append("<p style=\"margin:0 0 6px;\">").append(hello).append("</p>")
             .append("<p style=\"margin:0 0 14px;\">").append(esc(report.isEmpty() ? "Nothing new was recorded in this period." : intro(f, p))).append("</p>");
        }
        if (extras.weather() != null && !extras.weather().isBlank()) {
            h.append("<p style=\"margin:0 0 14px;color:#555;\">").append(esc(extras.weather())).append("</p>");
        }
        for (Part part : Part.values()) {
            List<Block> blocks = report.of(part);
            if (blocks.isEmpty()) continue;
            h.append("<div style=\"font-size:12px;font-weight:700;letter-spacing:.6px;text-transform:uppercase;color:").append(BRAND)
             .append(";border-bottom:2px solid #efe6ea;padding-bottom:5px;margin:20px 0 10px;\">").append(esc(part.label())).append("</div>");
            for (Block b : blocks) {
                h.append("<div style=\"margin:0 0 12px;\"><div style=\"font-weight:700;color:#1e2139;\">").append(esc(b.section().label())).append("</div>");
                for (String line : b.lines()) h.append("<div style=\"margin-top:2px;\">").append(esc(line)).append("</div>");
                h.append("</div>");
            }
        }
        for (Extra x : extras.groups()) {
            if (x.lines().isEmpty()) continue;
            h.append("<div style=\"font-size:12px;font-weight:700;letter-spacing:.6px;text-transform:uppercase;color:").append(BRAND)
             .append(";border-bottom:2px solid #efe6ea;padding-bottom:5px;margin:20px 0 10px;\">").append(esc(x.title())).append("</div>");
            for (String line : x.lines()) h.append("<div style=\"margin-top:2px;\">").append(esc(line)).append("</div>");
        }
        if (!extras.neverUsed().isEmpty()) {
            h.append("<div style=\"background:#f6f1f3;border-radius:8px;padding:12px 14px;margin-top:20px;font-size:13.5px;\">")
             .append("<strong>Tip.</strong> Your login can also use ").append(esc(EmailReportBuilder.join(extras.neverUsed(), 8)))
             .append(", which your church has not started using yet. The <a href=\"").append(esc(extras.helpUrl())).append("\" style=\"color:").append(BRAND)
             .append(";\">Help Center</a> and <a href=\"").append(esc(extras.assistantUrl())).append("\" style=\"color:").append(BRAND)
             .append(";\">Genius Assistant</a> can show you how to begin.</div>");
        }
        h.append("</div><div style=\"background:#faf7f8;border-top:1px solid #eee5e9;padding:14px 26px;font-size:12px;color:#6b6b6b;line-height:1.55;\">")
         .append("This report shows only the sections your login can open. ")
         .append("To change or cancel the reports go to More &rarr; Email Reports: ")
         .append("<a href=\"").append(esc(settingsUrl)).append("\" style=\"color:").append(BRAND).append(";\">").append(esc(settingsUrl)).append("</a>")
         .append(extras.weatherCredit() ? "<br/>Weather forecast: National Weather Service." : "")
         .append("<br/>Sent by Church Genius Pro for ").append(church).append(".</div></div></div>");
        return h.toString();
    }

    static String intro(ReportFrequency f, Period p) {
        switch (f) {
            case WEEKLY:  return "Here is what happened over the last seven days.";
            case MONTHLY: return "Here is what happened in " + p.label() + ".";
            case YEARLY:  return "Here is a look back at " + p.label() + ".";
            default:      return p.singleDay() ? "Here is what happened yesterday." : "Here is what happened over the last seven days.";
        }
    }

    private static String name(String churchName) {
        return churchName == null || churchName.isBlank() ? "Your church" : churchName.trim();
    }

    static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
