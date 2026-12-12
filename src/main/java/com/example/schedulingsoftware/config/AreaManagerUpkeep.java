package com.example.schedulingsoftware.config;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.employee.EmployeeRepository;
import com.example.schedulingsoftware.employee.Role;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Area Managers work in a store like employees. The first Area Managers were added as view-only, off the schedule:
 * on startup anyone still marked that way goes on the schedule (as a floater until an admin picks their store).
 * Runs every start and does nothing once everyone is moved.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AreaManagerUpkeep implements ApplicationRunner {

    private final EmployeeRepository employees;
    private final TransactionTemplate tx;

    @Override
    public void run(ApplicationArguments args) {
        tx.executeWithoutResult(status -> {
            for (Employee e : employees.findAll()) {
                if (e.getRole() == Role.AREA_MANAGER && !e.isOnSchedule()) {
                    e.setOnSchedule(true);
                    log.info("Area Manager {} is now on the schedule", e.getEmployeeCode());
                }
            }
        });
    }
}
