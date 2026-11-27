package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.dto.StatusReportPocDto;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

/**
 * A Status Report POC request refused for a reason the caller can act on. Extends ResponseStatusException so everything
 * that already understands that keeps working; GlobalExceptionHandler adds the machine-readable {@code reason} (and, for
 * a version conflict, the {@code current} POC so the page can refresh) to the usual {"error": ...} body.
 *
 * <ul>
 *   <li>422 + a reason code: PROJECT_CLOSED, UNKNOWN_USER, INACTIVE_USER, NOT_ALLOCATED</li>
 *   <li>409 + the current state: someone else changed the POC since the caller read it</li>
 * </ul>
 */
public class PocRejection extends ResponseStatusException {

    public static final String PROJECT_CLOSED = "PROJECT_CLOSED";
    public static final String UNKNOWN_USER = "UNKNOWN_USER";
    public static final String INACTIVE_USER = "INACTIVE_USER";
    public static final String NOT_ALLOCATED = "NOT_ALLOCATED";
    public static final String VERSION_CONFLICT = "VERSION_CONFLICT";

    private final String code;
    private final transient StatusReportPocDto current;

    private PocRejection(HttpStatusCode status, String code, String message, StatusReportPocDto current) {
        super(status, message);
        this.code = code;
        this.current = current;
    }

    /** 422: the request is well-formed but the target or the project's state makes it unacceptable. */
    public static PocRejection unprocessable(String code, String message) {
        return new PocRejection(HttpStatusCode.valueOf(422), code, message, null);
    }

    /** 409: the version the caller read is no longer current. {@code current} is what the page should refresh to. */
    public static PocRejection conflict(StatusReportPocDto current) {
        return new PocRejection(HttpStatus.CONFLICT, VERSION_CONFLICT,
                "The Status Report POC was changed by someone else. Reload to see the current one.", current);
    }

    public String getCode() { return code; }

    public StatusReportPocDto getCurrent() { return current; }
}
