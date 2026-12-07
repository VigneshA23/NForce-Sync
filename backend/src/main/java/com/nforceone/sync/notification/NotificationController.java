package com.nforceone.sync.notification;

import com.nforceone.sync.config.BusinessClock;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Map;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    private final NotificationService notificationService;
    private final BusinessClock clock;

    public NotificationController(NotificationService notificationService, BusinessClock clock) {
        this.notificationService = notificationService;
        this.clock = clock;
    }

    /**
     * Optional filters, all applied server-side: {@code category} (see {@link NotificationCategory}),
     * {@code read} ({@code all} | {@code unread} | {@code read}), and an inclusive {@code from} /
     * {@code to} date range read in the business zone.
     */
    @GetMapping
    public Page<NotificationDto> list(
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String read,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        NotificationCategory cat = null;
        if (category != null && !category.isBlank() && !"all".equalsIgnoreCase(category)) {
            cat = NotificationCategory.parse(category).orElseThrow(() ->
                    new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown category: " + category));
        }
        Boolean readFilter = null;
        if (read != null && !read.isBlank() && !"all".equalsIgnoreCase(read)) {
            if ("unread".equalsIgnoreCase(read)) readFilter = false;
            else if ("read".equalsIgnoreCase(read)) readFilter = true;
            else throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "read must be all, unread or read");
        }
        if (from != null && to != null && to.isBefore(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "to must not be before from");
        }
        return notificationService.list(email(), Math.max(page, 0), Math.min(Math.max(size, 1), 100),
                cat, readFilter,
                from == null ? null : clock.toOffset(from.atStartOfDay()),
                to == null ? null : clock.toOffset(to.plusDays(1).atStartOfDay()));
    }

    @GetMapping("/unread-count")
    public Map<String, Long> unreadCount() {
        return notificationService.unreadCount(email());
    }

    @GetMapping("/unread-count/by-category")
    public Map<String, Long> unreadCountByCategory() {
        return notificationService.unreadCountByCategory(email());
    }

    @PatchMapping("/{id}/read")
    public void markRead(@PathVariable Long id) {
        notificationService.markRead(id, email());
    }

    @PatchMapping("/read-all")
    public void markAllRead() {
        notificationService.markAllRead(email());
    }

    private String email() {
        return (String) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}
