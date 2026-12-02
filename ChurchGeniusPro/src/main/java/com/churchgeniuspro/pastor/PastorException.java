package com.churchgeniuspro.pastor;

import java.util.Map;

/** A refusal or validation failure from a Pastor's Corner service, mapped to an HTTP status by the controllers. */
public class PastorException extends RuntimeException {

    private final int status;
    private final String code;
    private final transient Map<String, Object> extra;

    public PastorException(int status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public PastorException(int status, String code, String message, Map<String, Object> extra) {
        super(message);
        this.status = status;
        this.code = code;
        this.extra = extra == null ? Map.of() : extra;
    }

    public int status() { return status; }
    public String code() { return code; }
    public Map<String, Object> extra() { return extra; }

    public static PastorException notFound() {
        return new PastorException(404, "NOT_FOUND", "That sermon was not found, or it is private to another login.");
    }

    public static PastorException bad(String message) {
        return new PastorException(400, "INVALID", message);
    }

    public static PastorException ownerOnly() {
        return new PastorException(403, "OWNER_ONLY", "Only the pastor who wrote this sermon can change it.");
    }
}
