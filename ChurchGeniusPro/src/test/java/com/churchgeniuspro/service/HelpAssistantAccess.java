package com.churchgeniuspro.service;

/** Test bridge: HelpAssistantService.allowed is package-private. */
public final class HelpAssistantAccess {
    private HelpAssistantAccess() {}

    public static HelpAssistantService helpService() {
        return new HelpAssistantService(new HelpContentCatalog(), null, null);
    }

    public static boolean allowed(HelpAssistantService s, HelpArticle a, String privileges, String role, boolean church) {
        return s.allowed(a, privileges, role, church);
    }
}
