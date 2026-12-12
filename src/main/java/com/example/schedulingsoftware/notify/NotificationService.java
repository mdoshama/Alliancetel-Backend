package com.example.schedulingsoftware.notify;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.schedulingsoftware.area.Area;
import com.example.schedulingsoftware.area.AreaService;
import com.example.schedulingsoftware.auth.AccessPolicy;
import com.example.schedulingsoftware.auth.CurrentUser;
import com.example.schedulingsoftware.common.BusinessRuleException;
import com.example.schedulingsoftware.common.InputRules;
import com.example.schedulingsoftware.common.PageResponse;
import com.example.schedulingsoftware.common.ResourceNotFoundException;
import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.employee.EmployeeRepository;
import com.example.schedulingsoftware.employee.Role;
import com.example.schedulingsoftware.notify.NotificationDtos.AnnounceResult;
import com.example.schedulingsoftware.notify.NotificationDtos.DirectMessageResult;
import com.example.schedulingsoftware.notify.NotificationDtos.NotificationResponse;
import com.example.schedulingsoftware.notify.NotificationDtos.TemplateInfo;
import com.example.schedulingsoftware.notify.NotificationDtos.WhatsAppStatus;

import lombok.RequiredArgsConstructor;

/** The Messages page: what was sent to whom (email, WhatsApp and text), announcements, and trying a message again. */
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository repository;
    private final EmployeeRepository employeeRepository;
    private final AreaService areaService;
    private final AccessPolicy accessPolicy;
    private final WhatsAppSettings settings;
    private final ScheduleNotifier notifier;
    private final EmailSettings emailSettings;
    private final SmsSettings smsSettings;

    @Transactional(readOnly = true)
    public PageResponse<NotificationResponse> page(Long requestedAreaId, NotificationStatus status,
            NotificationChannel channel, Integer page, Integer size) {
        Long areaId = accessPolicy.restrictToArea(requestedAreaId);
        return PageResponse.from(repository.search(areaId, status, channel,
                PageResponse.request(page, size, Sort.by(Sort.Direction.DESC, "id"))), NotificationResponse::from);
    }

    @Transactional(readOnly = true)
    public WhatsAppStatus status() {
        Long areaId = accessPolicy.restrictToArea(null);
        List<TemplateInfo> templates = Arrays.stream(NotificationKind.values())
                .filter(k -> ScheduleNotifier.TEMPLATE_TEXT.containsKey(k))
                .map(k -> new TemplateInfo(k, settings.template(k), ScheduleNotifier.TEMPLATE_TEXT.get(k)))
                .toList();
        List<Employee> people = areaId == null ? employeeRepository.findAll().stream().filter(Employee::isActive).toList()
                : employeeRepository.findByAreaIdAndActiveTrueAndRoleInOrderByLastNameAscFirstNameAsc(areaId,
                        EnumSet.of(Role.MANAGER, Role.MARKET_MANAGER, Role.AREA_MANAGER, Role.EMPLOYEE, Role.OPERATIONS,
                        Role.TRAINER));
        long noPhone = people.stream().filter(e -> e.getRole() != Role.ADMIN && e.getPhone() == null).count();
        long notAgreed = people.stream().filter(e -> e.getRole() != Role.ADMIN && e.getPhone() != null && !e.isWhatsappOptIn())
                .count();
        return new WhatsAppStatus(settings.isConnected(), settings.getApiVersion(), settings.getLanguage(),
                !settings.getAppUrl().isEmpty(), templates, count(areaId, NotificationStatus.QUEUED),
                count(areaId, NotificationStatus.FAILED), count(areaId, NotificationStatus.NOT_SENT), noPhone, notAgreed,
                emailSettings.isConnected(), emailSettings.getFrom(),
                people.stream().filter(e -> e.getRole() != Role.ADMIN && !e.isEmailOptIn()).count(),
                smsSettings.isConnected(), smsSettings.getSender(),
                people.stream().filter(e -> e.getRole() != Role.ADMIN && e.getPhone() != null && !e.isSmsOptIn())
                        .count(),
                settings.isTwilio() ? "twilio" : "meta", settings.getSandboxNumber(),
                settings.getSandboxNumber() == null ? null : blankToNull(settings.getTwilioSandboxJoin()),
                settings.getSenderNumber(), settings.hasAllContentTemplates());
    }

    private long count(Long areaId, NotificationStatus status) {
        return areaId == null ? repository.countByStatus(status) : repository.countByAreaIdAndStatus(areaId, status);
    }

    /** A short message to everyone active in an area (managers can message their own area). */
    @Transactional
    public AnnounceResult announce(Long areaId, String message) {
        accessPolicy.requireManagerOf(areaId);
        Area area = areaService.getArea(areaId);
        CurrentUser user = accessPolicy.current();
        List<Employee> people = employeeRepository.findByAreaIdAndActiveTrueAndRoleInOrderByLastNameAscFirstNameAsc(
                areaId, EnumSet.of(Role.MANAGER, Role.MARKET_MANAGER, Role.AREA_MANAGER, Role.EMPLOYEE, Role.OPERATIONS,
                        Role.TRAINER)).stream()
                .filter(e -> !e.getId().equals(user.id()))
                .toList();
        if (people.isEmpty()) {
            throw new BusinessRuleException("There's nobody else in " + area.getName() + " to message.");
        }
        int n = notifier.announce(area, people, user.fullName(), InputRules.clean(message));
        // Reachable: gets it by email, or by WhatsApp or text once those are connected.
        int reachable = (int) people.stream()
                .filter(e -> (e.getEmail() != null && e.isEmailOptIn())
                        || (settings.isConnected() && e.getPhone() != null && e.isWhatsappOptIn())
                        || (smsSettings.isConnected() && e.getPhone() != null && e.isSmsOptIn()))
                .count();
        return new AnnounceResult(n, reachable);
    }

    /**
     * Sends one person a message from a manager or admin, by every way they can get it: email, WhatsApp and text,
     * each only when it's set up and they agreed to it. Same area only for managers.
     */
    @Transactional
    public DirectMessageResult messagePerson(Long employeeId, String message) {
        Employee e = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee", employeeId));
        Long areaId = e.getArea() == null ? null : e.getArea().getId();
        accessPolicy.requireManagerOf(areaId);
        CurrentUser user = accessPolicy.current();
        if (e.getId().equals(user.id())) {
            throw new BusinessRuleException("You can't send a message to yourself.");
        }
        if (!e.isActive() || e.getArea() == null) {
            throw new BusinessRuleException(e.getFullName() + " can't be messaged here (inactive or not in an area).");
        }
        List<String> sent = new java.util.ArrayList<>();
        List<String> notSent = new java.util.ArrayList<>();
        if (e.getEmail() == null) {
            notSent.add("Email: no email on file");
        } else if (!e.isEmailOptIn()) {
            notSent.add("Email: they turned email off");
        } else if (!emailSettings.isConnected()) {
            notSent.add("Email: not set up yet");
        } else {
            sent.add("Email");
        }
        if (!settings.isConnected()) {
            notSent.add("WhatsApp: not set up yet");
        } else if (e.getPhone() == null) {
            notSent.add("WhatsApp: no phone number on file");
        } else if (!e.isWhatsappOptIn()) {
            notSent.add("WhatsApp: they haven't agreed to WhatsApp messages");
        } else {
            sent.add("WhatsApp");
        }
        if (!smsSettings.isConnected()) {
            notSent.add("Text: not set up yet");
        } else if (e.getPhone() == null) {
            notSent.add("Text: no phone number on file");
        } else if (!e.isSmsOptIn()) {
            notSent.add("Text: they haven't agreed to text messages");
        } else {
            sent.add("Text");
        }
        if (sent.isEmpty()) {
            throw new BusinessRuleException("Can't message " + e.getFirstName() + " right now. Try calling.");
        }
        Area area = e.getArea();
        notifier.announce(area, List.of(e), user.fullName(), InputRules.clean(message));
        return new DirectMessageResult(sent, notSent);
    }

    /**
     * Sends the same message to several people, each the way {@link #messagePerson} would ("{first}" becomes their
     * first name). Someone who can't be reached (no way to message them, not in the manager's area) is listed with why;
     * the others still get it.
     */
    @Transactional
    public NotificationDtos.MessageManyResult messageMany(List<Long> employeeIds, String message) {
        List<String> sent = new java.util.ArrayList<>();
        List<NotificationDtos.NotReached> missed = new java.util.ArrayList<>();
        for (Long id : new java.util.LinkedHashSet<>(employeeIds)) {
            Employee e = employeeRepository.findById(id).orElse(null);
            if (e == null) {
                continue;
            }
            String text = message.replace("{first}", e.getFirstName());
            try {
                messagePerson(id, text.length() > 500 ? text.substring(0, 500) : text);
                sent.add(e.getFullName());
            } catch (BusinessRuleException | org.springframework.security.access.AccessDeniedException ex) {
                missed.add(new NotificationDtos.NotReached(e.getFullName(), ex.getMessage()));
            }
        }
        return new NotificationDtos.MessageManyResult(sent, missed);
    }

    /** Admins only: removes one message from the history (not one that's still being sent). */
    @Transactional
    public void delete(Long id) {
        requireAdmin();
        Notification n = repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Message", id));
        if (n.getStatus() == NotificationStatus.QUEUED) {
            throw new BusinessRuleException("This message is still being sent. Try again in a minute.");
        }
        repository.delete(n);
    }

    /**
     * Admins only: clears messages older than the given number of days (all areas, or one), keeping any still being
     * sent. @return how many were removed
     */
    @Transactional
    public int deleteOlderThan(int days, Long areaId) {
        requireAdmin();
        if (days < 1 || days > 3650) {
            throw new BusinessRuleException("Choose between 1 and 3650 days.");
        }
        return repository.deleteOlderThan(java.time.Instant.now().minus(java.time.Duration.ofDays(days)), areaId);
    }

    private void requireAdmin() {
        if (!accessPolicy.current().isAdmin()) {
            throw new org.springframework.security.access.AccessDeniedException("Only admins can delete messages.");
        }
    }

    /** Queues a failed or unsent message again, with the person's current phone number. */
    @Transactional
    public NotificationResponse retry(Long id) {
        Notification n = repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Message", id));
        accessPolicy.requireManagerOf(n.getAreaId());
        if (n.getStatus() == NotificationStatus.SENT || n.getStatus() == NotificationStatus.QUEUED) {
            throw new BusinessRuleException("This message was already " + (n.getStatus() == NotificationStatus.SENT
                    ? "sent." : "queued."));
        }
        Employee e = n.getEmployee();
        if (e == null) {
            throw new BusinessRuleException("This person no longer exists.");
        }
        if (n.getChannel() == NotificationChannel.EMAIL) {
            if (!e.isEmailOptIn()) {
                throw new BusinessRuleException(e.getFirstName() + " turned off email updates.");
            }
            n.setEmail(e.getEmail());
        } else if (n.getChannel() == NotificationChannel.SMS) {
            if (e.getPhone() == null) {
                throw new BusinessRuleException("Add a phone number for " + e.getFirstName() + " first.");
            }
            if (!e.isSmsOptIn()) {
                throw new BusinessRuleException(e.getFirstName() + " hasn't agreed to text messages yet.");
            }
            n.setPhone(e.getPhone());
        } else {
            if (e.getPhone() == null) {
                throw new BusinessRuleException("Add a phone number for " + e.getFirstName() + " first.");
            }
            if (!e.isWhatsappOptIn()) {
                throw new BusinessRuleException(e.getFirstName() + " hasn't agreed to WhatsApp messages yet.");
            }
            n.setPhone(e.getPhone());
        }
        n.setStatus(NotificationStatus.QUEUED);
        n.setAttempts(0);
        n.setError(null);
        n.setNextAttemptAt(java.time.Instant.now());
        return NotificationResponse.from(n);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
