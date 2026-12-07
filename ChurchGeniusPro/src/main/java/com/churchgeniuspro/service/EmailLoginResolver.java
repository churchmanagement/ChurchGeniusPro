package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.ChurchRegistration;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.ChurchRegistrationRepository;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.repository.LoginRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Finds the logins an email address belongs to, for "sign in with email" (2026-12-07).
 *
 * <p>A login ({@code signup}) has a username but no email of its own. The email lives
 * on the record the login belongs to — the staff user, the member, or the church
 * registration — and the same address can sit on several of them, in one church or in
 * many. This class only LISTS the candidates, by the same three links the Forgot
 * Username flow has always used:
 * <ul>
 *   <li>staff: {@code app_user.email} → {@code signup.client_id = app_user.user_id}</li>
 *   <li>member: {@code family_member.email} → {@code signup.client_id = member_ref}</li>
 *   <li>church: {@code church_registration.email} → {@code signup.client_id = client_id}</li>
 * </ul>
 *
 * <p><b>It never signs anyone in and never writes.</b> The caller must verify the
 * password of each candidate's own login before treating it as the user's, and must not
 * reveal anything about a candidate (not even how many there are) until that password
 * has matched. An email is therefore only another way to FIND a login; it is never a
 * credential, and no login becomes reachable that its own password does not open.
 */
@Service
public class EmailLoginResolver {

    /** Enough for any real person; bounds the password-hash work one request can cause. */
    public static final int MAX_CANDIDATES = 8;

    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    /** One login the email could mean, with the label shown AFTER its password matched. */
    public record Candidate(SignUp login, String churchName, String role) { }

    private final AppUserRepository appUsers;
    private final FamilyMemberRepository members;
    private final ChurchRegistrationRepository churches;
    private final LoginRepository logins;

    public EmailLoginResolver(AppUserRepository appUsers, FamilyMemberRepository members,
                              ChurchRegistrationRepository churches, LoginRepository logins) {
        this.appUsers = appUsers;
        this.members = members;
        this.churches = churches;
        this.logins = logins;
    }

    public static boolean looksLikeEmail(String value) {
        return value != null && value.length() <= 320 && EMAIL.matcher(value.trim()).matches();
    }

    /** The live logins linked to {@code email}, at most {@link #MAX_CANDIDATES}, each once. */
    @Transactional(readOnly = true)
    public List<Candidate> resolve(String email) {
        Map<Integer, Candidate> out = new LinkedHashMap<>();
        if (!looksLikeEmail(email)) return new ArrayList<>();
        String e = email.trim();

        for (ChurchRegistration cr : churches.findByEmailIgnoreCaseAndDeleteFlagFalse(e)) {
            if (cr.getClientId() == null) continue;
            SignUp s = logins.findByClientId(cr.getClientId()).orElse(null);
            add(out, s, cr.getChurchName(), "Church account");
        }
        for (AppUser u : appUsers.findActiveByEmail(e)) {
            if (u.getUserId() == null) continue;
            SignUp s = logins.findActiveSignupByUserId(u.getUserId()).orElse(null);
            add(out, s, churchName(u.getClientId()), u.getRole());
        }
        for (FamilyMember fm : members.findActiveByEmail(e)) {
            if (fm.getMemberRef() == null) continue;
            SignUp s = logins.findActiveSignupByMemberRef(fm.getMemberRef()).orElse(null);
            String tenant = fm.getFamily() != null && fm.getFamily().getAppClientId() != null
                    ? fm.getFamily().getAppClientId() : fm.getAppClientId();
            add(out, s, churchName(tenant), "Member portal");
        }
        return new ArrayList<>(out.values());
    }

    private static void add(Map<Integer, Candidate> out, SignUp s, String churchName, String role) {
        if (s == null || s.getId() == null || out.size() >= MAX_CANDIDATES) return;
        if (Boolean.TRUE.equals(s.getDeleted())) return;
        out.putIfAbsent(s.getId(), new Candidate(s, churchName == null ? "" : churchName, role == null ? "" : role));
    }

    private String churchName(String clientId) {
        if (clientId == null || clientId.isBlank()) return "";
        return churches.findByClientIdAndDeleteFlagFalse(clientId)
                .map(ChurchRegistration::getChurchName).orElse("");
    }
}
