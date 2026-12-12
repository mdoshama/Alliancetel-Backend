package com.example.schedulingsoftware.config;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.schedulingsoftware.common.InputRules;
import com.example.schedulingsoftware.employee.Employee;
import com.example.schedulingsoftware.employee.EmployeeRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Names are shown with a capital first letter everywhere (see {@link InputRules#personName}). New and edited people
 * are saved that way; on startup this fixes anyone saved before that rule ("john SMITH" becomes "John Smith"). Runs
 * every start and does nothing once every name is right. Deleted accounts ("Deleted user") are left alone.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class NameCaseUpkeep implements ApplicationRunner {

    private final EmployeeRepository employees;
    private final TransactionTemplate tx;

    @Override
    public void run(ApplicationArguments args) {
        tx.executeWithoutResult(status -> {
            int fixed = 0;
            for (Employee e : employees.findAll()) {
                if (e.getDeletedAt() != null) {
                    continue;
                }
                String first = InputRules.personName(e.getFirstName());
                String last = InputRules.personName(e.getLastName());
                if (first != null && last != null
                        && (!first.equals(e.getFirstName()) || !last.equals(e.getLastName()))) {
                    e.setFirstName(first);
                    e.setLastName(last);
                    fixed++;
                }
            }
            if (fixed > 0) {
                log.info("Capitalized the names of {} people", fixed);
            }
        });
    }
}
