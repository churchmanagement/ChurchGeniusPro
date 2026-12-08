package com.churchgeniuspro.emaildesign;

import com.churchgeniuspro.controller.NotifyEmailController;
import com.churchgeniuspro.emaildesign.EmailDesignRenderer.Rendered;
import com.churchgeniuspro.hibernate.EmailDesign;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.repository.ChurchEventRepository;
import com.churchgeniuspro.repository.EmailDesignRepository;
import com.churchgeniuspro.repository.EventRegistrationRepository;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.service.NotifyEmailService;
import com.churchgeniuspro.util.PermissionApiCatalog;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Compose Email designer, phase 8 (2026-12-07): the server builds the email from
 * blocks, so these pin what can and cannot get into a sent message, that saved
 * designs stay inside their church, and that a typed (simple editor) send is the
 * message it always was.
 */
@DisplayName("Phase 8 — email designer")
class EmailDesignPhase8Test {

    /** 1x1 PNG. */
    private static final String PNG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";
    private static final String PNG = "data:image/png;base64," + PNG_B64;

    private static String design(String... blocks) {
        return "{\"accent\":\"#225588\",\"blocks\":[" + String.join(",", blocks) + "]}";
    }

    // ── renderer ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("every block type renders into one table with inline styles and the chosen accent colour")
    void rendersEveryBlock() {
        Rendered r = EmailDesignRenderer.forSending(design(
                "{\"type\":\"heading\",\"text\":\"Harvest Supper\",\"align\":\"center\",\"level\":1}",
                "{\"type\":\"text\",\"text\":\"Line one\\nLine two\"}",
                "{\"type\":\"image\",\"src\":\"" + PNG + "\",\"alt\":\"Hall\",\"width\":50,\"url\":\"https://example.org/hall\"}",
                "{\"type\":\"button\",\"label\":\"Register\",\"url\":\"https://example.org/r?a=1&b=2\",\"align\":\"center\"}",
                "{\"type\":\"divider\"}",
                "{\"type\":\"spacer\",\"size\":500}"));
        String h = r.html();
        assertThat(r.blocks()).isEqualTo(6);
        assertThat(h).startsWith("<table role=\"presentation\"").endsWith("</table>");
        assertThat(h).contains("Harvest Supper", "color:#225588", "text-align:center", "font-size:26px");
        assertThat(h).contains("Line one<br>Line two");
        assertThat(h).contains("href=\"https://example.org/r?a=1&amp;b=2\"", ">Register</a>", "background:#225588");
        assertThat(h).contains("<img src=\"cid:cgpimg1\" width=\"268\" alt=\"Hall\"", "href=\"https://example.org/hall\"");
        assertThat(h).contains("height:64px");                       // spacer clamped to its range
        assertThat(h).doesNotContain("<script", "<style", "class=", "data:image");
        assertThat(r.images()).hasSize(1);
        assertThat(r.images().get(0).contentType()).isEqualTo("image/png");
        assertThat(r.images().get(0).bytes()).isEqualTo(Base64.getDecoder().decode(PNG_B64));
    }

    @Test
    @DisplayName("the preview is the same body with the pictures embedded instead of attached")
    void previewEmbedsImages() {
        String d = design("{\"type\":\"image\",\"src\":\"" + PNG + "\"}", "{\"type\":\"text\",\"text\":\"Hi\"}");
        String send = EmailDesignRenderer.forSending(d).html();
        String preview = EmailDesignRenderer.forPreview(d).html();
        assertThat(preview).contains("src=\"" + PNG + "\"");
        assertThat(preview.replace(PNG, "cid:cgpimg1")).isEqualTo(send);
    }

    @Test
    @DisplayName("text is escaped everywhere: markup typed into a block arrives as text, never as markup")
    void textIsEscaped() {
        String evil = "<script>alert(1)</script><img src=x onerror=alert(2)>\\\" onmouseover=\\\"x";
        String h = EmailDesignRenderer.forSending(design(
                "{\"type\":\"heading\",\"text\":\"" + evil + "\"}",
                "{\"type\":\"text\",\"text\":\"" + evil + "\"}",
                "{\"type\":\"button\",\"label\":\"<b>Go</b>\",\"url\":\"https://example.org/\"}",
                "{\"type\":\"image\",\"src\":\"" + PNG + "\",\"alt\":\"\\\"><script>x</script>\"}")).html();
        assertThat(h).doesNotContain("<script", "<img src=x", "<b>Go");
        assertThat(h).contains("&lt;script&gt;alert(1)&lt;/script&gt;", "&lt;b&gt;Go&lt;/b&gt;", "alt=\"&quot;&gt;&lt;script&gt;");
        // The only tags are the renderer's own.
        assertThat(h.replaceAll("</?(table|tr|td|div|a|img|br)\\b[^>]*>", "")).doesNotContain("<");
    }

    @Test
    @DisplayName("links are http, https or mailto only; javascript:, data: and broken-out attributes are refused")
    void linksAreLimited() {
        for (String bad : List.of("javascript:alert(1)", "JaVaScRiPt:alert(1)", "data:text/html,x", "vbscript:x",
                "//evil.example", "https://a.example/\\\" onclick=\\\"x", "https://a.example/ b", "ftp://a.example/")) {
            assertThatThrownBy(() -> EmailDesignRenderer.forSending(design(
                    "{\"type\":\"button\",\"label\":\"Go\",\"url\":\"" + bad + "\"}")))
                    .as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> EmailDesignRenderer.forSending(design(
                "{\"type\":\"image\",\"src\":\"" + PNG + "\",\"url\":\"javascript:alert(1)\"}")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(EmailDesignRenderer.forSending(design(
                "{\"type\":\"button\",\"label\":\"Write\",\"url\":\"mailto:office@example.org\"}")).html())
                .contains("href=\"mailto:office@example.org\"");
        // A button with a label and no link cannot be sent.
        assertThatThrownBy(() -> EmailDesignRenderer.forSending(design("{\"type\":\"button\",\"label\":\"Go\",\"url\":\"\"}")))
                .hasMessageContaining("needs a link");
    }

    @Test
    @DisplayName("an image must be real PNG, JPEG or GIF data: remote addresses, SVG and mislabelled files are refused")
    void imagesAreChecked() {
        String svg = "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString("<svg onload='x'/>".getBytes());
        String fakePng = "data:image/png;base64," + Base64.getEncoder().encodeToString("<html>not a picture</html>".getBytes());
        for (String bad : List.of("https://tracker.example/pixel.png", svg, fakePng, "cid:other", "data:image/png;base64,@@@")) {
            assertThatThrownBy(() -> EmailDesignRenderer.forSending(design("{\"type\":\"image\",\"src\":\"" + bad + "\"}")))
                    .as(bad).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("PNG, JPEG or GIF");
        }
        // An image block nobody filled in is simply left out.
        assertThat(EmailDesignRenderer.forSending(design("{\"type\":\"image\",\"src\":\"\"}", "{\"type\":\"text\",\"text\":\"x\"}"))
                .images()).isEmpty();
    }

    @Test
    @DisplayName("limits: blocks, images, image size, text length, unknown block types, and an unsafe colour falls back")
    void limits() {
        List<String> many = new ArrayList<>();
        for (int i = 0; i <= EmailDesignRenderer.MAX_BLOCKS; i++) many.add("{\"type\":\"divider\"}");
        assertThatThrownBy(() -> EmailDesignRenderer.forSending(design(many.toArray(String[]::new)))).hasMessageContaining("at most 40 blocks");

        String img = "{\"type\":\"image\",\"src\":\"" + PNG + "\"}";
        assertThat(EmailDesignRenderer.forSending(design(img, img, img, img, img)).images())
                .extracting(EmailDesignRenderer.InlineImage::cid)
                .containsExactly("cgpimg1", "cgpimg2", "cgpimg3", "cgpimg4", "cgpimg5");
        assertThatThrownBy(() -> EmailDesignRenderer.forSending(design(img, img, img, img, img, img))).hasMessageContaining("at most 5 images");

        byte[] big = new byte[EmailDesignRenderer.MAX_IMAGE_BYTES + 1];
        System.arraycopy(Base64.getDecoder().decode(PNG_B64), 0, big, 0, 16);
        String bigUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(big);
        assertThatThrownBy(() -> EmailDesignRenderer.forSending(design("{\"type\":\"image\",\"src\":\"" + bigUrl + "\"}")))
                .hasMessageContaining("at most 2 MB");

        assertThatThrownBy(() -> EmailDesignRenderer.forSending(design(
                "{\"type\":\"text\",\"text\":\"" + "x".repeat(EmailDesignRenderer.MAX_TEXT + 1) + "\"}"))).hasMessageContaining("at most 5000");
        assertThatThrownBy(() -> EmailDesignRenderer.forSending(design("{\"type\":\"html\",\"html\":\"<b>x</b>\"}"))).hasMessageContaining("not supported");
        for (String empty : new String[] { null, "", "{}", "{\"blocks\":[]}", "not json", "[1,2]" }) {
            assertThatThrownBy(() -> EmailDesignRenderer.forSending(empty)).as(String.valueOf(empty)).isInstanceOf(IllegalArgumentException.class);
        }
        String h = EmailDesignRenderer.forSending(
                "{\"accent\":\"red;background:url(https://x.example/a)\",\"blocks\":[{\"type\":\"heading\",\"text\":\"Hi\",\"align\":\"left;x:y\"}]}").html();
        assertThat(h).contains("color:" + EmailDesignRenderer.DEFAULT_ACCENT, "text-align:left;").doesNotContain("x.example", "x:y");
    }

    // ── saved designs ───────────────────────────────────────────────────────

    private static EmailDesign stored(long id, String church) {
        EmailDesign d = new EmailDesign();
        d.setId(id); d.setAppClientId(church); d.setName("Mine"); d.setDesignJson(design("{\"type\":\"divider\"}"));
        return d;
    }

    @Test
    @DisplayName("a saved design is read, replaced and deleted only inside its own church")
    void designsStayInTheirChurch() {
        EmailDesignRepository repo = mock(EmailDesignRepository.class);
        EmailDesignService svc = new EmailDesignService(repo);
        EmailDesign ours = stored(5L, "CHR-A");
        when(repo.findByIdAndAppClientId(5L, "CHR-A")).thenReturn(Optional.of(ours));
        when(repo.findByIdAndAppClientId(5L, "CHR-B")).thenReturn(Optional.empty());
        when(repo.save(any(EmailDesign.class))).thenAnswer(i -> { EmailDesign d = i.getArgument(0); if (d.getId() == null) d.setId(9L); return d; });

        assertThat(svc.get(5L, "CHR-A")).containsEntry("name", "Mine");
        assertThatThrownBy(() -> svc.get(5L, "CHR-B")).hasMessageContaining("not found");
        assertThatThrownBy(() -> svc.save(5L, "Stolen", design("{\"type\":\"divider\"}"), "CHR-B", "eve")).hasMessageContaining("not found");
        assertThatThrownBy(() -> svc.delete(5L, "CHR-B")).hasMessageContaining("not found");
        verify(repo, never()).save(any());
        verify(repo, never()).delete(any());
        for (String noChurch : new String[] { null, " " }) {
            assertThatThrownBy(() -> svc.list(noChurch)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> svc.get(5L, noChurch)).isInstanceOf(IllegalArgumentException.class);
        }

        svc.save(5L, "  Renamed ", design("{\"type\":\"spacer\"}"), "CHR-A", "ann");
        assertThat(ours.getName()).isEqualTo("Renamed");
        assertThat(ours.getAppClientId()).isEqualTo("CHR-A");
        assertThat(ours.getUpdatedBy()).isEqualTo("ann");

        Map<String, Object> created = svc.save(null, "New", design("{\"type\":\"divider\"}"), "CHR-B", "bob");
        assertThat(created).containsEntry("id", 9L);
        svc.delete(5L, "CHR-A");
        verify(repo).delete(ours);
    }

    @Test
    @DisplayName("a design that could not be sent cannot be saved; names and the number of designs are limited")
    void saveChecksTheDesign() {
        EmailDesignRepository repo = mock(EmailDesignRepository.class);
        EmailDesignService svc = new EmailDesignService(repo);
        assertThatThrownBy(() -> svc.save(null, "x", design("{\"type\":\"button\",\"label\":\"Go\",\"url\":\"javascript:x\"}"), "CHR-A", "a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> svc.save(null, " ", design("{\"type\":\"divider\"}"), "CHR-A", "a")).hasMessageContaining("name");
        assertThatThrownBy(() -> svc.save(null, "n".repeat(121), design("{\"type\":\"divider\"}"), "CHR-A", "a")).hasMessageContaining("at most 120");
        when(repo.countByAppClientId("CHR-A")).thenReturn((long) EmailDesignService.MAX_DESIGNS);
        assertThatThrownBy(() -> svc.save(null, "one more", design("{\"type\":\"divider\"}"), "CHR-A", "a")).hasMessageContaining("up to 50");
        verify(repo, never()).save(any());
    }

    // ── sending ─────────────────────────────────────────────────────────────

    private static MockHttpServletRequest staff() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "CHR-A"); s.setAttribute("clientId", "CHR-A");
        s.setAttribute("username", "ann"); s.setAttribute("role", "Admin");
        req.setSession(s);
        return req;
    }

    private static MimeMessage sendThrough(String content, String design) throws Exception {
        FamilyMemberRepository members = mock(FamilyMemberRepository.class);
        JavaMailSender mail = mock(JavaMailSender.class);
        when(mail.createMimeMessage()).thenReturn(new MimeMessage((jakarta.mail.Session) null));
        NotifyEmailService service = new NotifyEmailService(members, mock(ChurchEventRepository.class),
                mock(EventRegistrationRepository.class), mail);
        ReflectionTestUtils.setField(service, "fromAddress", "noreply@churchgeniuspro.test");
        NotifyEmailController controller = new NotifyEmailController(service);
        ResponseEntity<Map<String, Object>> res = controller.send("group-email", null, "a@x.test, b@x.test", "Hello",
                content, design, null, staff());
        if (res.getStatusCode().value() != 200) {
            verify(mail, never()).send(any(MimeMessage.class));
            throw new IllegalStateException(res.getStatusCode().value() + " " + res.getBody());
        }
        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        sent.getValue().saveChanges();
        return sent.getValue();
    }

    private static void collect(Part p, List<Part> out) throws Exception {
        if (p.getContent() instanceof Multipart mp) {
            for (int i = 0; i < mp.getCount(); i++) collect(mp.getBodyPart(i), out);
        } else out.add(p);
    }

    @Test
    @DisplayName("a designed send carries the server-built body and its pictures inline; BCC recipients as before")
    void designedSend() throws Exception {
        MimeMessage m = sendThrough("<p>ignored</p>", design(
                "{\"type\":\"heading\",\"text\":\"Harvest Supper\"}", "{\"type\":\"image\",\"src\":\"" + PNG + "\"}"));
        List<Part> parts = new ArrayList<>();
        collect(m, parts);
        String html = null; BodyPart image = null;
        for (Part p : parts) {
            if (p.isMimeType("text/html")) html = (String) p.getContent();
            if (p.isMimeType("image/png")) image = (BodyPart) p;
        }
        assertThat(html).contains("Harvest Supper", "cid:cgpimg1").doesNotContain("ignored");
        assertThat(image).isNotNull();
        assertThat(image.getHeader("Content-ID")[0]).isEqualTo("<cgpimg1>");
        assertThat(image.getDisposition()).isEqualTo(Part.INLINE);
        assertThat(m.getRecipients(jakarta.mail.Message.RecipientType.BCC)).hasSize(2);
        assertThat(m.getSubject()).isEqualTo("Hello");
    }

    @Test
    @DisplayName("a simple-editor send is unchanged: the typed body goes out as typed, with no inline parts")
    void typedSendIsUnchanged() throws Exception {
        for (String blankDesign : new String[] { null, "", "  " }) {
            MimeMessage m = sendThrough("<p>Dear <b>friends</b></p>", blankDesign);
            List<Part> parts = new ArrayList<>();
            collect(m, parts);
            assertThat(parts).hasSize(1);
            assertThat(parts.get(0).isMimeType("text/html")).isTrue();
            assertThat((String) parts.get(0).getContent()).isEqualTo("<p>Dear <b>friends</b></p>");
        }
    }

    @Test
    @DisplayName("a bad design is refused with its reason and nothing is sent; so is a send with neither body nor design")
    void badDesignSendsNothing() {
        assertThatThrownBy(() -> sendThrough("x", design("{\"type\":\"button\",\"label\":\"Go\",\"url\":\"javascript:x\"}")))
                .hasMessageContaining("400").hasMessageContaining("https://");
        assertThatThrownBy(() -> sendThrough(null, null)).hasMessageContaining("400").hasMessageContaining("content is required");
    }

    // ── wiring ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("the designer's API needs the Compose Email permission for every method, and the table is in the migration")
    void wiring() throws Exception {
        for (String method : List.of("GET", "POST", "DELETE")) {
            assertThat(PermissionApiCatalog.ruleFor("/api/email-designs/7", method).anyOf()).containsExactly("general.email");
            assertThat(PermissionApiCatalog.ruleFor("/api/email-designs/preview", method)).isNotNull();
        }
        String sql = Files.readString(Paths.get("scripts/sql/migrate_production.sql"));
        // this phase's own section only: from its heading to the next section's rule line (later phases add their own below)
        int from = sql.indexOf("Phase 8: saved email designs"), ownRule = sql.indexOf("\n-- ──", from), next = sql.indexOf("\n-- ──", ownRule + 1);
        String section = sql.substring(from, next < 0 ? sql.length() : next);
        assertThat(section).contains("CREATE TABLE IF NOT EXISTS email_design", "app_client_id VARCHAR(100) NOT NULL",
                "design_json   TEXT", "CREATE INDEX IF NOT EXISTS ix_email_design_church");
        assertThat(section).doesNotContain("ALTER TABLE", "DROP ", "UPDATE ", "DELETE ");

        String js = Files.readString(Paths.get("src/main/resources/static/email-designer.js"));
        assertThat(js).doesNotContain("innerHTML", "insertAdjacentHTML", "document.write", "eval(", "localStorage", "document.cookie");
        String page = Files.readString(Paths.get("src/main/resources/static/notifyEmail.html"));
        assertThat(page).contains("<script src=\"/email-designer.js\"></script>",
                "if (designerOn()) fd.append('design', CGP_emailDesigner.designJson());",
                "id=\"modeSimpleBtn\" class=\"is-on\"");
    }
}
