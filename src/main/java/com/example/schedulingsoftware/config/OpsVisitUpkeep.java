package com.example.schedulingsoftware.config;

import javax.sql.DataSource;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Store visits used to be one store on a schedule day. They are kept by person and date now (any number of stores a
 * day, see OpsStop). On startup this carries the visits already marked on the main schedules over, once: each is
 * copied and then cleared from the schedule day, so a second run finds nothing.
 */
@Component
@Slf4j
public class OpsVisitUpkeep implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    public OpsVisitUpkeep(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            Integer waiting = jdbc.queryForObject(
                    "select count(*) from schedule_entries where visit_store_id is not null", Integer.class);
            if (waiting == null || waiting == 0) {
                return;
            }
            int copied = jdbc.update("insert into ops_stops (employee_id, work_date, store_id, position) "
                    + "select distinct e.employee_id, e.work_date, e.visit_store_id, 0 from schedule_entries e "
                    + "join weekly_schedules s on s.id = e.schedule_id "
                    + "where e.visit_store_id is not null and s.kind = 'MAIN' and not exists ("
                    + "select 1 from ops_stops o where o.employee_id = e.employee_id and o.work_date = e.work_date "
                    + "and o.store_id = e.visit_store_id)");
            jdbc.update("update schedule_entries set visit_store_id = null where visit_store_id is not null");
            log.info("Carried {} store visit(s) over to the Operations day plans", copied);
        } catch (RuntimeException e) {
            log.warn("Couldn't carry the old store visits over: {}", e.getMessage());
        }
    }
}
