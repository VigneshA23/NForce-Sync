package com.nforceone.sync.project;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.org.ProjectType;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.OffsetDateTime;

@Entity
@Table(name = "project")
@Getter
@Setter
public class Project {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 50)
    private String code;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(length = 200)
    private String client;

    /** Admin-managed Organization Master (V51). Mandatory — the FK column is NOT NULL. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_type_id", nullable = false)
    private ProjectType projectType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    /**
     * The project's Team Lead — any active non-PM user who approves EOD entries on it.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lead_id")
    private AppUser lead;

    /**
     * The overseeing Project Manager (V55). Distinct from {@link #lead}: this scopes what a PM sees —
     * their Approvals queue, Project Dashboard, and the EOD-by-employee / Missing-EOD reports —
     * while the Team Lead is who actually decides entries.
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "pm_id", nullable = false)
    private AppUser pm;

    @Column(name = "start_date")
    private LocalDate startDate;

    @Column(name = "end_date")
    private LocalDate endDate;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    /**
     * The one user who files this project's status reports (V119); null = none. READ-ONLY here on purpose
     * (insertable/updatable = false, no setter): ProjectService.update saves whole entities and must never be able to
     * overwrite it. The only writer is PocWriter's native compare-and-increment UPDATE, which keeps the version below
     * in step and writes the audit row in the same transaction. A plain Long, not an association: callers look the
     * user up by id so no join or cascade is dragged into every project query.
     */
    @Setter(AccessLevel.NONE)
    @Column(name = "status_report_poc_id", insertable = false, updatable = false)
    private Long statusReportPocId;

    /** Optimistic-lock counter for the POC alone (V119); bumped by every POC write. Read-only, see above. */
    @Setter(AccessLevel.NONE)
    @Column(name = "status_report_poc_version", insertable = false, updatable = false)
    private Integer statusReportPocVersion;

    public enum Status {
        ACTIVE, INACTIVE, COMPLETED, ON_HOLD
    }
}
