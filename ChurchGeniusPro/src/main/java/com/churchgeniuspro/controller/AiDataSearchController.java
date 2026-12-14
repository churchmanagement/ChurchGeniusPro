package com.churchgeniuspro.controller;

import com.churchgeniuspro.service.AiDataSearchService;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Natural-language DATA answers for the AI Search bar (Type / Voice /
 * Converse all route their text through this endpoint first).
 *
 * <p>POST {@code /api/ai-search/data} with {@code {query}} →
 * {@code {handled, answer, denied, intent}}. {@code handled=false} means the
 * question didn't look like a data lookup and the client should continue with
 * its normal flow (navigation / how-to / help search). All data access is
 * permission-checked server-side in {@link AiDataSearchService} — a user
 * without access to a module receives a denial message and no data.
 */
@RestController
public class AiDataSearchController {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AiDataSearchController.class);

    private final AiDataSearchService service;
    private final com.churchgeniuspro.service.AiMeetingCreateService meetingCreate;   // Phase E; null in legacy tests
    /** AI Phase 4 action agent; optional so hand-built tests keep their constructor. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.action.AiActionService actions;
    /** 2026-11-08: guided "add an income / expense" conversation (between the meeting flow and the action agent). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.guided.AiGuidedRecordService guided;
    /** 2026-11-08: guided "add a fund / purpose / transaction type" (Account Settings entries). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.guided.AiGuidedSettingService settings;
    /** 2026-11-08: edit / delete requests are never carried out — answered with a link to the managing page. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.guided.AiManageRedirectService manage;

    /** 2026-11-11: guided group, pledge campaign and e-mail conversations, and "this is done on a page" links. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.guided.AiGuidedGroupService groups;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.guided.AiGuidedPledgeService pledges;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.guided.AiGuidedEmailService emails;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.guided.AiPageLinkService pageLinks;
    /** 2026-11-20: "I received 20 checks and $2,000 in cash …" — several donations in one conversation. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.guided.AiGuidedBatchService batch;

    /** 2026-11-20: "Create a tax report for 2026" — the Year-End Tax Report conversation (read-only). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.ai.guided.AiGuidedTaxService taxReports;

    /** 2026-12-13: read-only answers about Outreach &amp; Missions. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.outreach.AiOutreachAnswerService outreach;

    @org.springframework.beans.factory.annotation.Autowired
    public AiDataSearchController(AiDataSearchService service, com.churchgeniuspro.service.AiMeetingCreateService meetingCreate) {
        this.service = service;
        this.meetingCreate = meetingCreate;
    }

    public AiDataSearchController(AiDataSearchService service) { this(service, null); }

    @PostMapping("/api/ai-search/data")
    public ResponseEntity<Map<String, Object>> data(@RequestBody Map<String, Object> body,
                                                    HttpServletRequest request) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null || clientId.isBlank()) {
            resp.put("error", "Not signed in.");
            return ResponseEntity.status(401).body(resp);
        }
        // AI Assistant permission (viewUsers → More → AI Assistant) — see AiSearchController.
        if (com.churchgeniuspro.util.RoleGuard.requireFeature(request, com.churchgeniuspro.util.RoleGuard.PERM_AI_ASSISTANT) != null) {
            resp.put("error", "You do not have access to the AI Assistant.");
            return ResponseEntity.status(403).body(resp);
        }
        String question = body == null ? "" : String.valueOf(body.getOrDefault("query", "")).trim();
        if (question.isBlank()) {
            resp.put("handled", false);
            return ResponseEntity.ok(resp);
        }
        try {
            // "Create a meeting …" and the follow-up answers / confirmation of a pending draft
            // (Phase E). Runs outside the read-only answer() transaction because it may write.
            // A new "add an income / expense" or "create a meeting" request starts over: the other
            // conversation's open draft is dropped so an answer never lands in the wrong one.
            jakarta.servlet.http.HttpSession hs = request.getSession(false);
            // "Delete the Building Fund", "rename transaction type Zelle", "change the $50 expense": AI Search never edits
            // or deletes an existing record — the answer links to the page that manages it. Checked first so no other
            // route can read the request as a create or a data question; an open conversation's own correction
            // ("change the fund to …") is left to that conversation, and its draft is kept.
            if (manage != null) {
                Map<String, Object> mr = manage.handle(request, clientId, question,
                        com.churchgeniuspro.ai.guided.AiManageRedirectService.draftOpen(hs));
                if (mr != null) return ResponseEntity.ok(audited(request, mr));
            }
            // 2026-11-11 — while the e-mail conversation is waiting for TEXT (subject, what to say, the message), whatever
            // is typed is that text: "Create a group for the youth" as a subject line must not start a group.
            if (emails != null && hs != null && hs.getAttribute(com.churchgeniuspro.ai.guided.GuidedDrafts.EMAIL) != null) {
                Map<String, Object> em = emails.handle(request, clientId, question);
                if (em != null) return ResponseEntity.ok(audited(request, em));
            }
            // 2026-11-20 — the Year-End Tax Report conversation ("Create a tax report for 2026"): read-only; it asks
            // the year, the contributors and the template, then returns the statement or a link to the page.
            if (taxReports != null && (com.churchgeniuspro.ai.guided.AiGuidedTaxService.isStartRequest(question)
                    || com.churchgeniuspro.ai.guided.AiGuidedTaxService.hasDraft(hs))) {
                Map<String, Object> tx = taxReports.handle(request, clientId, question);
                if (tx != null) return ResponseEntity.ok(audited(request, tx));
            }
            // 2026-11-20 — several donations in one conversation ("I received 20 checks and $2,000 in cash …"). It gets
            // the first look while it is open: its own questions, and "cancel" during one of its entries; an answer
            // to the entry in progress is left (null) to the income conversation below.
            if (batch != null && (com.churchgeniuspro.ai.guided.AiGuidedBatchService.isStartRequest(question)
                    || com.churchgeniuspro.ai.guided.AiGuidedBatchService.hasDraft(hs))) {
                Map<String, Object> bt = batch.handle(request, clientId, question);
                if (bt != null) return ResponseEntity.ok(audited(request, bt));
            }
            // 2026-12-13 — Outreach & Missions figures ("How many households did the food pantry serve in November?").
            // Read-only, and only when no other conversation is waiting for an answer.
            if (outreach != null) {
                Map<String, Object> oa = outreach.handle(request, question, com.churchgeniuspro.ai.guided.GuidedDrafts.anyOpen(hs), com.churchgeniuspro.util.AppClock.today());
                if (oa != null) return ResponseEntity.ok(audited(request, oa));
            }
            // A new start request of one conversation drops every other conversation's open draft (GuidedDrafts).
            if (emails != null && com.churchgeniuspro.ai.guided.AiGuidedEmailService.isStartRequest(question)) {
                com.churchgeniuspro.ai.guided.GuidedDrafts.clearOthers(hs, com.churchgeniuspro.ai.guided.GuidedDrafts.EMAIL);
                Map<String, Object> em = emails.handle(request, clientId, question);
                if (em != null) return ResponseEntity.ok(audited(request, em));
            }
            if (pledges != null && com.churchgeniuspro.ai.guided.AiGuidedPledgeService.isStartRequest(question)) {
                com.churchgeniuspro.ai.guided.GuidedDrafts.clearOthers(hs, com.churchgeniuspro.ai.guided.GuidedDrafts.PLEDGE);
                Map<String, Object> pl = pledges.handle(request, clientId, question);
                if (pl != null) return ResponseEntity.ok(audited(request, pl));
            }
            if (groups != null && com.churchgeniuspro.ai.guided.AiGuidedGroupService.isStartRequest(question)) {
                Map<String, Object> gr = groups.handle(request, clientId, question);
                if (gr != null) {
                    if (gr.get("pending") != null) com.churchgeniuspro.ai.guided.GuidedDrafts.clearOthers(hs, com.churchgeniuspro.ai.guided.GuidedDrafts.GROUP);
                    return ResponseEntity.ok(audited(request, gr));
                }
            }
            if (settings != null && com.churchgeniuspro.ai.guided.AiGuidedSettingService.isStartRequest(question)) {
                com.churchgeniuspro.ai.guided.GuidedDrafts.clearOthers(hs, com.churchgeniuspro.ai.guided.GuidedDrafts.SETTING);
                Map<String, Object> st = settings.handle(request, clientId, question);
                if (st != null) return ResponseEntity.ok(audited(request, st));
            }
            if (guided != null && com.churchgeniuspro.ai.guided.AiGuidedRecordService.isStartRequest(question)) {
                com.churchgeniuspro.ai.guided.GuidedDrafts.clearOthers(hs, com.churchgeniuspro.ai.guided.GuidedDrafts.RECORD);
                Map<String, Object> g = guided.handle(request, clientId, question);
                if (g != null) return ResponseEntity.ok(audited(request, g));
            }
            if (meetingCreate != null) {
                if (hs != null && meetingCreate.isCreateRequest(question, clientId))
                    com.churchgeniuspro.ai.guided.GuidedDrafts.clearOthers(hs, com.churchgeniuspro.ai.guided.GuidedDrafts.MEETING);
                Map<String, Object> created = meetingCreate.handle(request, clientId, question);
                if (created != null) return ResponseEntity.ok(audited(request, created));
            }
            if (groups != null) {                                   // an answer to the open group question
                Map<String, Object> gr = groups.handle(request, clientId, question);
                if (gr != null) return ResponseEntity.ok(audited(request, gr));
            }
            if (pledges != null) {                                  // an answer to the open pledge campaign question
                Map<String, Object> pl = pledges.handle(request, clientId, question);
                if (pl != null) return ResponseEntity.ok(audited(request, pl));
            }
            if (guided != null) {                                   // an answer to the open income / expense question
                Map<String, Object> g = guided.handle(request, clientId, question);
                if (g != null) return ResponseEntity.ok(audited(request, g));
            }
            if (settings != null) {                                 // an answer to the open fund / purpose / transaction type question
                Map<String, Object> st = settings.handle(request, clientId, question);
                if (st != null) return ResponseEntity.ok(audited(request, st));
            }
            // 2026-11-11: "add a family", "run payroll", "create an event", "import a bank statement" … — done on a page;
            // the answer links to it when this login may open it. After every conversation had its turn.
            if (pageLinks != null) {
                Map<String, Object> pl = pageLinks.handle(request, clientId, question, com.churchgeniuspro.ai.guided.GuidedDrafts.anyOpen(hs));
                if (pl != null) return ResponseEntity.ok(audited(request, pl));
            }
            // AI Phase 4: "add Sarah Lee to Welcome Team", "mark the Lees as followed up", a yes/no to an open
            // proposal, or an answer to a clarifying question. Proposes only — the write happens on confirm.
            if (actions != null) {
                Map<String, Object> proposed = actions.handle(request, clientId, question);
                if (proposed != null) return ResponseEntity.ok(audited(request, proposed));
            }
            return ResponseEntity.ok(audited(request, service.answer(request, clientId, question)));
        } catch (Exception e) {
            LOG.error("AI data search failed for clientId={} ({} char question)", clientId, question == null ? 0 : question.length(), e);   // the question can name members / amounts
            resp.put("handled", false);          // fail open into the normal search flow
            return ResponseEntity.ok(resp);
        }
    }

    /**
     * POST {@code /api/ai-search/confirm} with {@code {token}} — the "Create meeting" button. The token
     * is the one-time value the server issued with the {@code meeting.confirm} answer; it is bound to
     * this session and consumed on first use, so a repeated click creates nothing (Phase E).
     */
    @PostMapping("/api/ai-search/confirm")
    public ResponseEntity<Map<String, Object>> confirm(@RequestBody Map<String, Object> body,
                                                       HttpServletRequest request) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null || clientId.isBlank()) {
            resp.put("error", "Not signed in.");
            return ResponseEntity.status(401).body(resp);
        }
        if (com.churchgeniuspro.util.RoleGuard.requireFeature(request, com.churchgeniuspro.util.RoleGuard.PERM_AI_ASSISTANT) != null) {
            resp.put("error", "You do not have access to the AI Assistant.");
            return ResponseEntity.status(403).body(resp);
        }
        if (meetingCreate == null) { resp.put("handled", false); return ResponseEntity.ok(resp); }
        String token = body == null || body.get("token") == null ? null : String.valueOf(body.get("token"));
        try {
            return ResponseEntity.ok(audited(request, meetingCreate.confirm(request, clientId, token)));
        } catch (Exception e) {
            LOG.error("AI meeting confirm failed for clientId={}", clientId, e);
            resp.put("handled", true); resp.put("denied", false); resp.put("intent", "meeting.error");
            resp.put("answer", "The meeting could not be created. Please try again or use the Meetings page.");
            return ResponseEntity.ok(resp);
        }
    }

    /** Annotates the request for the AI audit row: intent key and whether the answer was a refusal (never the text). */
    static Map<String, Object> audited(HttpServletRequest request, Map<String, Object> answer) {
        com.churchgeniuspro.ai.audit.AiAuditService.intentFrom(request, answer);
        if (answer != null && Boolean.TRUE.equals(answer.get("denied"))) request.setAttribute("ai.denied", Boolean.TRUE);
        withShortQuestion(answer);
        return answer;
    }

    /**
     * 2026-11-09 (Genius Assistant S1): a question that lists its choices in the sentence ("Which category is this
     * meeting? Baptism, Bible Study, …") also carries the question alone as {@code question}, so the chat shows the
     * short question above the choice cards. {@code answer} is unchanged (read aloud in Converse, older clients).
     */
    static void withShortQuestion(Map<String, Object> answer) {
        if (answer == null || answer.containsKey("question") || !(answer.get("choices") instanceof java.util.List<?> ch) || ch.isEmpty()) return;
        String text = String.valueOf(answer.getOrDefault("answer", ""));
        String first = String.valueOf(ch.get(0));
        int i = first.isBlank() ? -1 : text.indexOf(first);
        String head = (i > 0 ? text.substring(0, i) : text).trim();
        if (i > 0 && !(head.endsWith("?") || head.endsWith(":"))) head = text.trim();
        if (head.endsWith(":")) head = head.substring(0, head.length() - 1).trim();
        if (!head.isEmpty() && head.length() <= 400) answer.put("question", head);
    }
}
