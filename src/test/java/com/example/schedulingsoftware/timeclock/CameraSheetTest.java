package com.example.schedulingsoftware.timeclock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;

/** Reading the camera team's Excel log and telling who a loosely written name is (no database needed). */
class CameraSheetTest {

    private static final String NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    /** A minimal .xlsx: one sheet (under a name of its own) and the shared strings its text cells point at. */
    static byte[] workbook(String sheetRows, String... strings) throws IOException {
        StringBuilder sst = new StringBuilder("<sst xmlns=\"" + NS + "\">");
        for (String s : strings) {
            sst.append("<si><t>").append(s).append("</t></si>");
        }
        sst.append("</sst>");
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("xl/workbook.xml", "<workbook xmlns=\"" + NS + "\" xmlns:r=\"http://schemas.openxmlformats.org/"
                + "officeDocument/2006/relationships\"><sheets><sheet name=\"Sheet1\" sheetId=\"1\" r:id=\"rId1\"/>"
                + "</sheets></workbook>");
        parts.put("xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/"
                + "2006/relationships\"><Relationship Id=\"rId1\" Type=\"x\" Target=\"worksheets/log.xml\"/>"
                + "</Relationships>");
        parts.put("xl/sharedStrings.xml", sst.toString());
        parts.put("xl/worksheets/log.xml", "<worksheet xmlns=\"" + NS + "\"><sheetData>" + sheetRows
                + "</sheetData></worksheet>");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, String> p : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(p.getKey()));
                zip.write(p.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    /** Excel keeps a date as the number of days since 1899-12-30. */
    static long serial(LocalDate day) {
        return ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), day);
    }

    /** A store's row: the date, the store and who was seen (shared string numbers), and the opening time. */
    static String row(int n, LocalDate day, int store, double open, int who) {
        return "<row r=\"" + n + "\"><c r=\"A" + n + "\"><v>" + serial(day) + ".0</v></c><c r=\"B" + n
                + "\" t=\"s\"><v>" + store + "</v></c><c r=\"C" + n + "\"><v>" + open + "</v></c><c r=\"D" + n
                + "\" t=\"s\"><v>" + who + "</v></c></row>";
    }

    @Test
    void readsOnlyTheRowsOfTheDayAskedFor() throws IOException {
        LocalDate day = LocalDate.of(2026, 12, 31);
        byte[] file = workbook(
                row(2, day.minusDays(1), 0, 0.40625, 1) + row(3, day, 0, 0.4125, 2)
                        + "<row r=\"4\"><c r=\"A4\" t=\"s\"><v>3</v></c><c r=\"B4\" t=\"s\"><v>0</v></c></row>",
                "Josey1", "Old 09:45", "Baibhav 08:44 &amp; Karla 08:58", "15May");
        List<CameraSheet.StoreRow> rows = CameraSheet.rowsFor(file, day);
        assertEquals(1, rows.size(), "yesterday's row and the old text date are passed over");
        assertEquals(3, rows.get(0).row());
        assertEquals("Josey1", rows.get(0).store());
        assertEquals(LocalTime.of(9, 54), rows.get(0).openTime());
        assertEquals("Baibhav 08:44 & Karla 08:58", rows.get(0).scheduled());

        assertThrows(IOException.class, () -> CameraSheet.rowsFor("not a workbook".getBytes(StandardCharsets.UTF_8), day));
    }

    @Test
    void tellsWhoWasSeenAndWhen() {
        List<CameraSheet.Seen> two = CameraSheet.people("Baibhav 08:44 & Karla 08:58", null);
        assertEquals(List.of("Baibhav", "Karla"), two.stream().map(CameraSheet.Seen::name).toList());
        assertEquals(LocalTime.of(8, 44), two.get(0).time());
        assertEquals(LocalTime.of(8, 58), two.get(1).time());
        assertFalse(two.get(0).sharedTime());

        // One time for two people: both get it, marked so it is checked.
        List<CameraSheet.Seen> shared = CameraSheet.people("Sarib & Shristi 10:03", null);
        assertEquals(LocalTime.of(10, 3), shared.get(0).time());
        assertTrue(shared.get(0).sharedTime() && shared.get(1).sharedTime());

        // The second person has no time: it stays empty, to be entered by hand.
        List<CameraSheet.Seen> half = CameraSheet.people("Aarushi 10:00 & Shristi", null);
        assertEquals(LocalTime.of(10, 0), half.get(0).time());
        assertNull(half.get(1).time());

        assertEquals(LocalTime.of(9, 47), CameraSheet.people("Shristi 09:47am", null).get(0).time());
        assertEquals(LocalTime.of(13, 15), CameraSheet.people("Karla 1:15", null).get(0).time(), "early hours are the afternoon");
        assertEquals(2, CameraSheet.people("Imaad 09:44 Saheel 10:04", null).size(), "no & between them");
        assertEquals(3, CameraSheet.people("Rista,Anam and Sarib", null).size());

        // A single name with no time opened the store: they get the opening time.
        CameraSheet.Seen opener = CameraSheet.people("Parvez bhai", LocalTime.of(9, 55)).get(0);
        assertEquals("Parvez", opener.name());
        assertEquals(LocalTime.of(9, 55), opener.time());

        assertTrue(CameraSheet.people("Offline", null).isEmpty());
        assertTrue(CameraSheet.people(null, null).isEmpty());
    }

    @Test
    void findsWhoAWrittenNameIs() {
        List<NameMatch.Person> people = List.of(
                new NameMatch.Person(1, "Shashwat", "Rai", true, true),
                new NameMatch.Person(2, "Baibhav", "K C", false, true),
                new NameMatch.Person(3, "Karla", "Torres", false, true),
                new NameMatch.Person(4, "Ali", "Aziz", false, false),
                new NameMatch.Person(5, "Ali", "Khan", true, true));
        assertEquals(Long.valueOf(1), NameMatch.find("Sahashwat", people).sure(), "one letter too many");
        assertEquals(Long.valueOf(2), NameMatch.find("Balbhav", people).sure(), "one wrong letter");
        assertEquals(Long.valueOf(3), NameMatch.find("karla", people).sure());
        assertEquals(Long.valueOf(3), NameMatch.find("Karla T", people).sure());
        assertEquals(Long.valueOf(1), NameMatch.find("Shash", people).sure(), "a short form");

        // Two people called Ali: the one scheduled at that store wins, the other stays a choice.
        NameMatch.Result ali = NameMatch.find("Ali", people);
        assertEquals(Long.valueOf(5), ali.sure());
        assertEquals(List.of(5L, 4L), ali.candidates());

        // Neither is scheduled there: nobody is picked, both are offered.
        List<NameMatch.Person> tie = List.of(new NameMatch.Person(4, "Ali", "Aziz", false, true),
                new NameMatch.Person(5, "Ali", "Khan", false, true));
        assertNull(NameMatch.find("Ali", tie).sure());
        assertEquals(2, NameMatch.find("Ali", tie).candidates().size());

        assertNull(NameMatch.find("Zed", people).sure());
        assertTrue(NameMatch.find("Zed", people).candidates().isEmpty());
    }

    @Test
    void findsTheStoreAShortNameMeans() {
        List<List<String>> stores = List.of(List.of("ATDAL100-D-JOSEY"), List.of("ATDAL123-S-JOSEY 2"),
                List.of("ATDAL85-S -ROSEMEADE"), List.of("ATDAL86-S -MARBEL"));
        assertEquals(0, NameMatch.store("Josey1", stores));
        assertEquals(1, NameMatch.store("Josey2", stores));
        assertEquals(2, NameMatch.store("Rosmeade ", stores), "one letter short");
        assertEquals(3, NameMatch.store("Marbell", stores));
        assertEquals(-1, NameMatch.store("Zang", stores));
    }
}
