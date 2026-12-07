package com.nforceone.sync.notification;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
@Transactional
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final NotificationRepository notificationRepository;
    private final AppUserRepository userRepository;

    public NotificationService(NotificationRepository notificationRepository,
                               AppUserRepository userRepository) {
        this.notificationRepository = notificationRepository;
        this.userRepository         = userRepository;
    }

    // ── Public trigger API (called from other services) ──────────────────────

    /** Structured pointers to the record a notification is about (all optional). */
    public record Related(Long employeeId, Long pieceId, Long eodId, LocalDate eodDate) {}

    public void send(Long userId, String type, String title, String message, String link) {
        sendWithRelated(userId, type, title, message, link, null);
    }

    public void sendWithRelated(Long userId, String type, String title, String message, String link,
                                Related related) {
        try {
            AppUser user = userRepository.findById(userId).orElse(null);
            if (user == null || user.getDeletedAt() != null) return;

            Notification n = new Notification();
            n.setUser(user);
            n.setType(type);
            n.setTitle(title);
            n.setMessage(message);
            n.setLink(link);
            if (related != null) {
                n.setRelatedEmployeeId(related.employeeId());
                n.setRelatedPieceId(related.pieceId());
                n.setRelatedEodId(related.eodId());
                n.setRelatedEodDate(related.eodDate());
            }
            n.setCreatedAt(OffsetDateTime.now());
            notificationRepository.save(n);
        } catch (Exception ex) {
            // Notification failures must never abort the triggering transaction
            log.error("Failed to create notification for userId={}: {}", userId, ex.getMessage());
        }
    }

    // ── Reader endpoints ─────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<NotificationDto> list(String email, int page, int size) {
        return list(email, page, size, null, null, null, null);
    }

    /**
     * Filtered list for the bell panel and the notifications page. Every filter is optional and
     * applied in the database, so it covers all pages, not just the rows already on screen.
     *
     * @param category    null for all categories
     * @param read        null for all, true for read only, false for unread only
     * @param from        inclusive lower bound on created_at, or null
     * @param toExclusive exclusive upper bound on created_at, or null
     */
    @Transactional(readOnly = true)
    public Page<NotificationDto> list(String email, int page, int size,
                                      NotificationCategory category, Boolean read,
                                      OffsetDateTime from, OffsetDateTime toExclusive) {
        Long userId = requireUserId(email);
        Specification<Notification> spec = (root, q, cb) -> cb.equal(root.get("user").get("id"), userId);
        if (category != null) {
            spec = spec.and(categorySpec(category));
        }
        if (read != null) {
            boolean r = read;
            spec = spec.and((root, q, cb) -> cb.equal(root.get("read"), r));
        }
        if (from != null) {
            spec = spec.and((root, q, cb) -> cb.greaterThanOrEqualTo(root.get("createdAt"), from));
        }
        if (toExclusive != null) {
            spec = spec.and((root, q, cb) -> cb.lessThan(root.get("createdAt"), toExclusive));
        }
        return notificationRepository
                .findAll(spec, PageRequest.of(page, size,
                        Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id"))))
                .map(NotificationDto::from);
    }

    private static Specification<Notification> categorySpec(NotificationCategory category) {
        if (category == NotificationCategory.ACCOUNT_SYSTEM) {
            // The catch-all: anything not explicitly placed in another category.
            return (root, q, cb) -> cb.not(root.get("type").in(NotificationCategory.allMappedTypes()));
        }
        return (root, q, cb) -> root.get("type").in(category.types());
    }

    /** Unread count per category (every category present, zero when none), for the tab badges. */
    @Transactional(readOnly = true)
    public Map<String, Long> unreadCountByCategory(String email) {
        Long userId = requireUserId(email);
        Map<NotificationCategory, Long> counts = new EnumMap<>(NotificationCategory.class);
        for (NotificationCategory c : NotificationCategory.values()) counts.put(c, 0L);
        for (Object[] row : notificationRepository.countUnreadByType(userId)) {
            counts.merge(NotificationCategory.of((String) row[0]), ((Number) row[1]).longValue(), Long::sum);
        }
        Map<String, Long> out = new LinkedHashMap<>();
        counts.forEach((c, n) -> out.put(c.name(), n));
        return out;
    }

    @Transactional(readOnly = true)
    public Map<String, Long> unreadCount(String email) {
        Long userId = requireUserId(email);
        return Map.of("count", notificationRepository.countByUserIdAndReadFalse(userId));
    }

    // ── Mutations ────────────────────────────────────────────────────────────

    public void markRead(Long id, String email) {
        Long userId = requireUserId(email);
        int updated = notificationRepository.markRead(id, userId);
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Notification not found or does not belong to you");
        }
    }

    public void markAllRead(String email) {
        Long userId = requireUserId(email);
        notificationRepository.markAllRead(userId);
    }

    // ── Private ──────────────────────────────────────────────────────────────

    private Long requireUserId(String email) {
        return userRepository.findByEmailAndDeletedAtIsNull(email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Authenticated user record missing"))
                .getId();
    }
}
