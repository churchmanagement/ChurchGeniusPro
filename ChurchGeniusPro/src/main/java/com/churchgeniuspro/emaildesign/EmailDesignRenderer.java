package com.churchgeniuspro.emaildesign;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.util.HtmlUtils;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns an email design (a list of blocks from the Compose Email designer,
 * 2026-12-07) into email-safe HTML: one 600 px table, inline styles only.
 *
 * <p>The browser sends the blocks, never HTML. Every piece of text is escaped here,
 * links are limited to http, https and mailto, colours and sizes are checked against
 * fixed patterns and ranges, and images must be real PNG, JPEG or GIF data. So a
 * design cannot carry a script, a style sheet or a remote tracking image, whatever
 * the browser sent.
 *
 * <p>Pure: no database, no Spring. Throws {@link IllegalArgumentException} with a
 * message fit to show the person when a design breaks a limit.
 */
public final class EmailDesignRenderer {

    public static final int MAX_BLOCKS = 40;
    public static final int MAX_IMAGES = 5;
    public static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    public static final int MAX_TEXT = 5_000;
    public static final int MAX_HEADING = 200;
    public static final int MAX_LABEL = 60;
    public static final int MAX_URL = 500;
    /** Whole design as JSON text: five 2 MB images in base64, plus the blocks. */
    public static final int MAX_JSON_CHARS = 15_000_000;

    public static final String DEFAULT_ACCENT = "#673147";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final Pattern DATA_URL = Pattern.compile("^data:image/(png|jpeg|gif);base64,([A-Za-z0-9+/=\\s]+)$");
    private static final Set<String> ALIGN = Set.of("left", "center", "right");
    private static final String FONT = "font-family:Arial,Helvetica,sans-serif;";

    /** An image carried inside the message and shown in the body by its content id. */
    public record InlineImage(String cid, String contentType, byte[] bytes) { }

    /** The finished body, and the images it refers to as {@code cid:<id>}. */
    public record Rendered(String html, List<InlineImage> images, int blocks) { }

    private EmailDesignRenderer() { }

    /** Body for sending: images are referenced as {@code cid:} and returned alongside. */
    public static Rendered forSending(String designJson) {
        return render(designJson, false);
    }

    /** Body for the on-screen preview: images are embedded as data, nothing is attached. */
    public static Rendered forPreview(String designJson) {
        return render(designJson, true);
    }

    /** Checks a design against every limit without keeping the result. */
    public static void validate(String designJson) {
        render(designJson, true);
    }

    private static Rendered render(String designJson, boolean embedImages) {
        if (designJson == null || designJson.isBlank()) throw new IllegalArgumentException("The email design is empty.");
        if (designJson.length() > MAX_JSON_CHARS) throw new IllegalArgumentException("This design is too large. Use fewer or smaller images.");
        JsonNode root;
        try {
            root = JSON.readTree(designJson);
        } catch (Exception e) {
            throw new IllegalArgumentException("The email design could not be read.");
        }
        JsonNode blocks = root == null ? null : root.get("blocks");
        if (blocks == null || !blocks.isArray() || blocks.isEmpty()) {
            throw new IllegalArgumentException("Add at least one block to the email.");
        }
        if (blocks.size() > MAX_BLOCKS) {
            throw new IllegalArgumentException("An email can have at most " + MAX_BLOCKS + " blocks.");
        }
        String accent = color(text(root, "accent"), DEFAULT_ACCENT);

        List<InlineImage> images = new ArrayList<>();
        StringBuilder rows = new StringBuilder();
        for (JsonNode b : blocks) {
            String type = text(b, "type");
            switch (type == null ? "" : type) {
                case "heading" -> rows.append(heading(b, accent));
                case "text"    -> rows.append(paragraph(b));
                case "image"   -> rows.append(image(b, images, embedImages));
                case "button"  -> rows.append(button(b, accent));
                case "divider" -> rows.append(row("padding:12px 32px;",
                        "<div style=\"border-top:1px solid #dddddd;font-size:0;line-height:0;\">&nbsp;</div>"));
                case "spacer"  -> {
                    int h = clamp(b.path("size").asInt(24), 8, 64);
                    rows.append(row("padding:0;font-size:0;line-height:0;height:" + h + "px;", "&nbsp;"));
                }
                default -> throw new IllegalArgumentException("This design has a block type that is not supported.");
            }
        }

        String html = "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" "
                + "style=\"background:#f4f4f7;\"><tr><td align=\"center\" style=\"padding:24px 12px;\">"
                + "<table role=\"presentation\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" "
                + "style=\"width:100%;max-width:600px;background:#ffffff;border-radius:8px;\">"
                + "<tr><td style=\"padding:0;font-size:0;line-height:0;height:16px;\">&nbsp;</td></tr>"
                + rows
                + "<tr><td style=\"padding:0;font-size:0;line-height:0;height:16px;\">&nbsp;</td></tr>"
                + "</table></td></tr></table>";
        return new Rendered(html, List.copyOf(images), blocks.size());
    }

    // ── Blocks ────────────────────────────────────────────────────────────────

    private static String heading(JsonNode b, String accent) {
        String t = limited(text(b, "text"), MAX_HEADING, "A heading");
        if (t.isBlank()) return "";
        int size = b.path("level").asInt(1) == 2 ? 20 : 26;
        return row("padding:10px 32px;",
                "<div style=\"" + FONT + "font-size:" + size + "px;line-height:1.3;font-weight:bold;color:" + accent
                        + ";text-align:" + align(b) + ";\">" + esc(t) + "</div>");
    }

    private static String paragraph(JsonNode b) {
        String t = limited(text(b, "text"), MAX_TEXT, "A text block");
        if (t.isBlank()) return "";
        return row("padding:8px 32px;",
                "<div style=\"" + FONT + "font-size:15px;line-height:1.6;color:#333333;text-align:" + align(b) + ";\">"
                        + esc(t).replace("\r\n", "\n").replace("\n", "<br>") + "</div>");
    }

    private static String button(JsonNode b, String accent) {
        String label = limited(text(b, "label"), MAX_LABEL, "A button label");
        String url = link(text(b, "url"));
        if (label.isBlank()) return "";
        if (url == null) throw new IllegalArgumentException("The button \"" + label + "\" needs a link that starts with https://, http:// or mailto:.");
        return row("padding:12px 32px;",
                "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" align=\"" + align(b) + "\"><tr>"
                        + "<td style=\"background:" + accent + ";border-radius:6px;\">"
                        + "<a href=\"" + esc(url) + "\" target=\"_blank\" style=\"display:inline-block;padding:12px 26px;" + FONT
                        + "font-size:15px;font-weight:bold;color:#ffffff;text-decoration:none;\">" + esc(label) + "</a>"
                        + "</td></tr></table>");
    }

    private static String image(JsonNode b, List<InlineImage> images, boolean embed) {
        String src = text(b, "src");
        if (src == null || src.isBlank()) return "";            // an image block nobody filled in
        var m = DATA_URL.matcher(src);
        if (!m.matches()) throw new IllegalArgumentException("An image could not be read. Use a PNG, JPEG or GIF picture.");
        byte[] bytes;
        try {
            bytes = Base64.getMimeDecoder().decode(m.group(2));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("An image could not be read. Use a PNG, JPEG or GIF picture.");
        }
        String kind = sniff(bytes);
        if (kind == null) throw new IllegalArgumentException("An image could not be read. Use a PNG, JPEG or GIF picture.");
        if (bytes.length > MAX_IMAGE_BYTES) throw new IllegalArgumentException("Each image can be at most 2 MB.");
        if (images.size() >= MAX_IMAGES) throw new IllegalArgumentException("An email can have at most " + MAX_IMAGES + " images.");

        String cid = "cgpimg" + (images.size() + 1);
        images.add(new InlineImage(cid, "image/" + kind, bytes));
        int pct = clamp(b.path("width").asInt(100), 20, 100);
        int px = Math.round(536 * pct / 100f);
        String alt = limited(text(b, "alt"), 200, "Image description");
        String ref = embed
                ? "data:image/" + kind + ";base64," + Base64.getEncoder().encodeToString(bytes)
                : "cid:" + cid;
        String img = "<img src=\"" + ref + "\" width=\"" + px + "\" alt=\"" + esc(alt)
                + "\" style=\"display:block;width:100%;max-width:" + px + "px;height:auto;border:0;\">";
        String url = link(text(b, "url"));
        if (url != null) img = "<a href=\"" + esc(url) + "\" target=\"_blank\" style=\"text-decoration:none;\">" + img + "</a>";
        String a = align(b);
        return row("padding:10px 32px;",
                "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" align=\"" + a + "\"><tr><td>"
                        + img + "</td></tr></table>");
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static String row(String tdStyle, String inner) {
        return "<tr><td style=\"" + tdStyle + "\">" + inner + "</td></tr>";
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() || !v.isValueNode() ? null : v.asText();
    }

    private static String limited(String s, int max, String what) {
        String t = s == null ? "" : s.strip();
        if (t.length() > max) throw new IllegalArgumentException(what + " can be at most " + max + " characters.");
        return t;
    }

    private static String align(JsonNode b) {
        String a = text(b, "align");
        return a != null && ALIGN.contains(a) ? a : "left";
    }

    private static String color(String c, String fallback) {
        return c != null && COLOR.matcher(c).matches() ? c.toLowerCase() : fallback;
    }

    /** A link the email may carry, or null. Anything but http, https and mailto is refused. */
    static String link(String raw) {
        if (raw == null) return null;
        String u = raw.strip();
        if (u.isEmpty()) return null;
        if (u.length() > MAX_URL) throw new IllegalArgumentException("A link can be at most " + MAX_URL + " characters.");
        for (int i = 0; i < u.length(); i++) {
            char ch = u.charAt(i);
            if (ch <= ' ' || ch == '"' || ch == '<' || ch == '>' || ch == '\\') {
                throw new IllegalArgumentException("A link has a character that is not allowed: " + shortened(u));
            }
        }
        String lower = u.toLowerCase();
        if (lower.startsWith("https://") || lower.startsWith("http://") || lower.startsWith("mailto:")) return u;
        throw new IllegalArgumentException("Links must start with https://, http:// or mailto: — " + shortened(u));
    }

    private static String shortened(String u) {
        return u.length() > 40 ? u.substring(0, 40) + "…" : u;
    }

    private static String esc(String s) {
        return HtmlUtils.htmlEscape(s == null ? "" : s, "UTF-8");
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** png, jpeg or gif by the file's own first bytes; null for anything else. */
    static String sniff(byte[] b) {
        if (b == null || b.length < 12) return null;
        if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "jpeg";
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return "gif";
        return null;
    }
}
