package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.dto.MissingPocProjectDto;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The Admin's read-only view of projects that have no usable Status Report POC. A project is listed only if it is ACTIVE or
 * ON_HOLD (the projects that retain a POC) and either has no POC ("No POC set") or its stored POC fails the RETENTION rule today
 * ("POC no longer valid", {@link PocValidity#failure}). An ON_HOLD project whose POC is valid is NOT listed — it keeps its POC,
 * even though nobody can file for it until it is ACTIVE again. Sorted by project name. Writes nothing.
 */
@Service
@Transactional(readOnly = true)
public class StatusReportPocAdminService {

    static final Set<Project.Status> LISTED = Set.of(Project.Status.ACTIVE, Project.Status.ON_HOLD);

    private final ProjectRepository projectRepository;
    private final AppUserRepository userRepository;
    private final PocValidity validity;

    public StatusReportPocAdminService(ProjectRepository projectRepository, AppUserRepository userRepository, PocValidity validity) {
        this.projectRepository = projectRepository;
        this.userRepository = userRepository;
        this.validity = validity;
    }

    public List<MissingPocProjectDto> missing() {
        return missing(validity.today());
    }

    public List<MissingPocProjectDto> missing(LocalDate today) {
        List<Project> projects = projectRepository.findByStatusInOrderByNameAsc(LISTED);   // ACTIVE and ON_HOLD, by name
        Set<Long> pocIds = projects.stream().map(Project::getStatusReportPocId).filter(id -> id != null).collect(Collectors.toSet());
        Map<Long, AppUser> pocs = new HashMap<>();
        if (!pocIds.isEmpty()) {
            userRepository.findAllById(pocIds).forEach(u -> pocs.put(u.getId(), u));
        }
        return projects.stream()
                .map(p -> toRow(p, pocs, today))
                .filter(row -> row != null)
                .toList();
    }

    private MissingPocProjectDto toRow(Project p, Map<Long, AppUser> pocs, LocalDate today) {
        Long pocId = p.getStatusReportPocId();
        String reason;
        String pocName = null;
        if (pocId == null) {
            reason = MissingPocProjectDto.NO_POC;
        } else {
            AppUser poc = pocs.get(pocId);
            pocName = poc == null ? null : poc.getFullName();
            boolean valid = poc != null && validity.failure(p, poc, today).isEmpty();
            if (valid) {
                return null;                                                   // has a usable POC: not listed
            }
            reason = MissingPocProjectDto.POC_NO_LONGER_VALID;
        }
        AppUser pm = p.getPm();
        return new MissingPocProjectDto(p.getId(), p.getCode(), p.getName(), p.getStatus().name(),
                pm == null ? null : pm.getId(), pm == null ? null : pm.getFullName(), reason, pocName);
    }
}
