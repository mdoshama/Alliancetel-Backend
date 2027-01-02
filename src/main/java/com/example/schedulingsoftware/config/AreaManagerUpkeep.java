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
 * The Area Manager role was removed. Area Managers worked in a store like employees, so on startup anyone who still
 * has the role becomes an Employee: they stay on the schedule at their store and keep their days off, and lose
 * only the area view and the change requests. Runs every start and does nothing once nobody has the role.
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
                if (e.getRole() == Role.AREA_MANAGER) {
                    e.setRole(Role.EMPLOYEE);
                    e.setOnSchedule(true);
                    log.info("Area Manager {} is now an Employee (the Area Manager role was removed)",
                            e.getEmployeeCode());
                }
            }
        });
    }
}
