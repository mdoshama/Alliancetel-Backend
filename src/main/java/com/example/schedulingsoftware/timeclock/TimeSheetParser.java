package com.example.schedulingsoftware.timeclock;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the time clock export the stores' system downloads ("download.xls"). Despite its name the file is an HTML
 * table: the store names first, then one row of ten cells per punch (username, name, clock in, clock out...).
 * Only two cells are used: the username (the person's NTID) and the clock-in time. Everything else is ignored.
 */
final class TimeSheetParser {

    /** One line of the sheet: who (NTID, upper case) and when they clocked in, as written on the sheet. */
    record Punch(String ntid, LocalDateTime clockIn) {
    }

    private static final int CELLS_PER_PUNCH = 10;
    private static final Pattern ROW_END = Pattern.compile("</tr\\s*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CELL = Pattern.compile("<td\\b[^>]*>(.*?)</td\\s*>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("M/d/yyyy h:mm:ss a", Locale.US);

    private TimeSheetParser() {
    }

    /** The punches on the sheet, in the sheet's order. Rows that aren't a punch (store names, notes) are skipped. */
    static List<Punch> parse(String html) {
        List<Punch> punches = new ArrayList<>();
        if (html == null) {
            return punches;
        }
        for (String row : ROW_END.split(html)) {
            List<String> cells = new ArrayList<>();
            Matcher m = CELL.matcher(row);
            while (m.find()) {
                cells.add(text(m.group(1)));
            }
            if (cells.size() != CELLS_PER_PUNCH) {
                continue;
            }
            String ntid = cells.get(0).toUpperCase(Locale.ROOT);
            LocalDateTime in = time(cells.get(2));
            if (!ntid.isEmpty() && in != null) {
                punches.add(new Punch(ntid, in));
            }
        }
        return punches;
    }

    private static String text(String cell) {
        return TAG.matcher(cell).replaceAll(" ").replace("&nbsp;", " ").replace("&amp;", "&").trim()
                .replaceAll("\\s+", " ");
    }

    private static LocalDateTime time(String value) {
        try {
            return LocalDateTime.parse(value.toUpperCase(Locale.ROOT), TIME);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }
}
