package com.nforceone.sync.statusreport.dto;

/**
 * Body of {@code PUT /api/projects/{id}/status-report-poc}. Presence-aware: JSON gives three different answers for
 * {@code userId} and they must stay distinct —
 * <ul>
 *   <li>key MISSING ({@code {}}, a typo such as {@code "userid"}): not an instruction at all — the service answers 400.
 *       Absent never means "no change" and never means "clear".</li>
 *   <li>{@code "userId": null}: clear the POC.</li>
 *   <li>{@code "userId": 42}: set the POC.</li>
 * </ul>
 * A record cannot tell "missing" from "null" (both arrive as null), so this is a plain bean whose setter records that the
 * key was seen; Jackson calls a setter for an explicit null and never for a missing key.
 *
 * <p>Nothing is enforced with bean validation: the authorization check must come first (a caller who may not touch this
 * project gets 403, not a 400 that reveals the body shape), so StatusReportPocService checks presence itself after
 * authorizing.
 */
public final class UpdateStatusReportPocRequest {

    private Long userId;
    private boolean userIdPresent;
    private Integer expectedVersion;

    public UpdateStatusReportPocRequest() {}

    /**
     * For code and tests that build a request directly: always "present" (null means clear). A static factory on purpose, NOT a
     * constructor: Jackson would pick a public two-argument constructor as the way to build the object and call it for a body
     * with no {@code userId} key at all, which makes a missing key indistinguishable from an explicit null.
     */
    public static UpdateStatusReportPocRequest of(Long userId, Integer expectedVersion) {
        UpdateStatusReportPocRequest r = new UpdateStatusReportPocRequest();
        r.setUserId(userId);
        r.setExpectedVersion(expectedVersion);
        return r;
    }

    /** Called by Jackson only when the {@code userId} key is in the body, including when its value is null. */
    public void setUserId(Long userId) {
        this.userId = userId;
        this.userIdPresent = true;
    }

    public void setExpectedVersion(Integer expectedVersion) {
        this.expectedVersion = expectedVersion;
    }

    /** The new POC; meaningful only when {@link #userIdPresent()}. Null there means "clear". */
    public Long userId() {
        return userId;
    }

    /** True when the body contained a {@code userId} key (with a number or an explicit null). */
    public boolean userIdPresent() {
        return userIdPresent;
    }

    public Integer expectedVersion() {
        return expectedVersion;
    }

    /** True when this asks to clear the POC (key present, value null). */
    public boolean isClear() {
        return userIdPresent && userId == null;
    }
}
