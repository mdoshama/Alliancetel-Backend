package com.example.schedulingsoftware.timeclock;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads the camera team's Excel log (one workbook per area, a row per store per day, kept for years): column A the
 * date, B the store, C when the store opened, D who was seen and when ("Baibhav 08:44 &amp; Karla 08:58"). Only
 * the rows of the day asked for are read; everything else in the workbook is passed over.
 *
 * The workbook (.xlsx, a zip of XML files) is read directly, so no spreadsheet library is needed.
 */
final class CameraSheet {

    /** One store's row on the day: what the sheet says, before any matching. */
    record StoreRow(int row, String store, LocalTime openTime, String scheduled) {
    }

    /** One person written in a row's "Scheduled" cell. */
    record Seen(String name, LocalTime time, boolean sharedTime) {
    }

    /** The most XML this will unpack from one workbook (a years-long log is a few MB). */
    private static final long MAX_UNPACKED = 80L * 1024 * 1024;
    private static final LocalDate EXCEL_DAY_ZERO = LocalDate.of(1899, 12, 30);

    private CameraSheet() {
    }

    // ---------- The workbook ----------

    /** The day's rows on the workbook's first sheet, in the sheet's order. */
    static List<StoreRow> rowsFor(byte[] xlsx, LocalDate date) throws IOException {
        Map<String, byte[]> parts = unzip(xlsx);
        byte[] sheet = firstSheet(parts);
        if (sheet == null) {
            throw new IOException("Not an Excel workbook");
        }
        try {
            List<String> strings = sharedStrings(parts.get("xl/sharedStrings.xml"));
            return readRows(sheet, strings, date);
        } catch (XMLStreamException ex) {
            throw new IOException("The workbook can't be read", ex);
        }
    }

    private static Map<String, byte[]> unzip(byte[] file) throws IOException {
        Map<String, byte[]> parts = new HashMap<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(file))) {
            byte[] buffer = new byte[16 * 1024];
            for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                String name = e.getName();
                boolean wanted = name.equals("xl/workbook.xml") || name.equals("xl/_rels/workbook.xml.rels")
                        || name.equals("xl/sharedStrings.xml")
                        || (name.startsWith("xl/worksheets/") && name.endsWith(".xml") && !name.contains("_rels"));
                if (!wanted) {
                    continue;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                for (int n = zip.read(buffer); n > 0; n = zip.read(buffer)) {
                    total += n;
                    if (total > MAX_UNPACKED) {
                        throw new IOException("The workbook is too large");
                    }
                    out.write(buffer, 0, n);
                }
                parts.put(name, out.toByteArray());
            }
        }
        return parts;
    }

    /** The first sheet listed in the workbook (whatever its file is called inside the zip). */
    private static byte[] firstSheet(Map<String, byte[]> parts) throws IOException {
        byte[] workbook = parts.get("xl/workbook.xml");
        byte[] rels = parts.get("xl/_rels/workbook.xml.rels");
        if (workbook != null && rels != null) {
            try {
                String relId = null;
                XMLStreamReader r = reader(workbook);
                while (r.hasNext() && relId == null) {
                    if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("sheet")) {
                        for (int i = 0; i < r.getAttributeCount(); i++) {
                            if (r.getAttributeLocalName(i).equals("id")) {
                                relId = r.getAttributeValue(i);
                            }
                        }
                    }
                }
                r = reader(rels);
                while (r.hasNext() && relId != null) {
                    if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("Relationship")
                            && relId.equals(r.getAttributeValue(null, "Id"))) {
                        String target = r.getAttributeValue(null, "Target");
                        if (target != null) {
                            byte[] sheet = parts.get(target.startsWith("/") ? target.substring(1) : "xl/" + target);
                            if (sheet != null) {
                                return sheet;
                            }
                        }
                    }
                }
            } catch (XMLStreamException ex) {
                throw new IOException("The workbook can't be read", ex);
            }
        }
        return parts.get("xl/worksheets/sheet1.xml");
    }

    private static XMLStreamReader reader(byte[] xml) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        // The file comes from outside: no DTDs, no external entities.
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory.createXMLStreamReader(new ByteArrayInputStream(xml));
    }

    private static List<String> sharedStrings(byte[] xml) throws XMLStreamException {
        List<String> strings = new ArrayList<>();
        if (xml == null) {
            return strings;
        }
        XMLStreamReader r = reader(xml);
        StringBuilder text = null;
        boolean inText = false;
        int phonetic = 0;
        while (r.hasNext()) {
            int event = r.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                String name = r.getLocalName();
                if (name.equals("si")) {
                    text = new StringBuilder();
                } else if (name.equals("rPh")) {
                    phonetic++;
                } else if (name.equals("t")) {
                    inText = phonetic == 0;
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                String name = r.getLocalName();
                if (name.equals("si")) {
                    strings.add(text == null ? "" : text.toString());
                    text = null;
                } else if (name.equals("rPh")) {
                    phonetic--;
                } else if (name.equals("t")) {
                    inText = false;
                }
            } else if ((event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA) && inText
                    && text != null) {
                text.append(r.getText());
            }
        }
        return strings;
    }

    private static List<StoreRow> readRows(byte[] sheet, List<String> strings, LocalDate date)
            throws XMLStreamException {
        List<StoreRow> rows = new ArrayList<>();
        XMLStreamReader r = reader(sheet);
        int rowNumber = 0;
        Map<String, Object> cells = new HashMap<>();
        String column = null;
        String type = null;
        StringBuilder value = null;
        while (r.hasNext()) {
            int event = r.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                String name = r.getLocalName();
                if (name.equals("row")) {
                    rowNumber++;
                    String n = r.getAttributeValue(null, "r");
                    if (n != null && n.matches("\\d{1,7}")) {
                        rowNumber = Integer.parseInt(n);
                    }
                    cells.clear();
                } else if (name.equals("c")) {
                    String ref = r.getAttributeValue(null, "r");
                    column = ref == null ? null : ref.replaceAll("\\d", "");
                    type = r.getAttributeValue(null, "t");
                } else if ((name.equals("v") || name.equals("t")) && wanted(column)) {
                    value = new StringBuilder();
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                String name = r.getLocalName();
                if ((name.equals("v") || name.equals("t")) && value != null) {
                    Object cell = cell(value.toString(), type, strings);
                    if (cell != null) {
                        cells.put(column, cell);
                    }
                    value = null;
                } else if (name.equals("c")) {
                    column = null;
                } else if (name.equals("row")) {
                    StoreRow row = storeRow(rowNumber, cells, date);
                    if (row != null) {
                        rows.add(row);
                    }
                }
            } else if ((event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA)
                    && value != null) {
                value.append(r.getText());
            }
        }
        return rows;
    }

    /** Only the date, the store, the opening time and who was seen are read. */
    private static boolean wanted(String column) {
        return "A".equals(column) || "B".equals(column) || "C".equals(column) || "D".equals(column);
    }

    /** A cell's value: a Double for a number (dates and times are numbers in Excel), a String for text. */
    private static Object cell(String raw, String type, List<String> strings) {
        if ("s".equals(type)) {
            try {
                int index = Integer.parseInt(raw.trim());
                return index >= 0 && index < strings.size() ? strings.get(index) : null;
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        if ("str".equals(type) || "inlineStr".equals(type)) {
            return raw;
        }
        if ("b".equals(type) || "e".equals(type)) {
            return null;
        }
        try {
            return Double.valueOf(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static StoreRow storeRow(int number, Map<String, Object> cells, LocalDate date) {
        // Days written as text ("15May", in the old part of the log) have no year: they are never the day asked for.
        if (!(cells.get("A") instanceof Double day) || day < 1 || day > 200_000
                || !EXCEL_DAY_ZERO.plusDays((long) Math.floor(day)).equals(date)) {
            return null;
        }
        String store = cells.get("B") instanceof String s ? s.strip() : "";
        String scheduled = cells.get("D") instanceof String s ? s.strip() : "";
        if (store.isEmpty() && scheduled.isEmpty()) {
            return null;
        }
        LocalTime open = null;
        if (cells.get("C") instanceof Double c && c >= 0 && c < 1) {
            open = LocalTime.ofSecondOfDay((Math.round(c * 24 * 60) % (24 * 60)) * 60L);
        }
        return new StoreRow(number, store, open, scheduled);
    }

    // ---------- The "Scheduled" cell ----------

    private static final Pattern TOKEN = Pattern.compile(
            "(\\d{1,2})\\s*[:;.]\\s*(\\d{2})\\s*([aApP])?\\.?[mM]?\\.?|[&,/+]|[\\p{L}][\\p{L}'’-]*");
    /** Words that are never part of a name. */
    private static final Set<String> NOISE = Set.of("am", "pm", "by", "at", "came", "come", "is", "was", "off",
            "today", "offline", "late", "on", "leave", "the", "store", "from", "to", "in", "bhai", "bhaiya", "sir",
            "mam", "maam", "madam", "bro", "didi", "ji");

    /**
     * Who the cell says was seen, in order: "Baibhav 08:44 &amp; Karla 08:58" is two people with a time each;
     * "Sarib &amp; Shristi 10:03" is two people who share the time; "Aarushi 10:00 &amp; Shristi" leaves Shristi
     * without one. A cell with a single name and no time takes the store's opening time (they opened it).
     */
    static List<Seen> people(String cell, LocalTime openTime) {
        List<String> names = new ArrayList<>();
        List<LocalTime> times = new ArrayList<>();
        StringBuilder name = new StringBuilder();
        Matcher m = TOKEN.matcher(cell == null ? "" : cell);
        while (m.find()) {
            String token = m.group();
            if (m.group(1) != null) {
                LocalTime time = time(m.group(1), m.group(2), m.group(3));
                if (name.length() > 0) {
                    names.add(name.toString());
                    times.add(time);
                    name.setLength(0);
                }
            } else if (token.length() == 1 && "&,/+".contains(token) || token.equalsIgnoreCase("and")) {
                if (name.length() > 0) {
                    names.add(name.toString());
                    times.add(null);
                    name.setLength(0);
                }
            } else if (!NOISE.contains(token.toLowerCase(Locale.ROOT))) {
                name.append(name.length() > 0 ? " " : "").append(token);
            }
        }
        if (name.length() > 0) {
            names.add(name.toString());
            times.add(null);
        }
        // "Sarib & Shristi 10:03": the people before a time, with none of their own, share it.
        boolean[] shared = new boolean[names.size()];
        for (int i = names.size() - 1, next = -1; i >= 0; i--) {
            if (times.get(i) != null) {
                next = i;
            } else if (next >= 0) {
                times.set(i, times.get(next));
                shared[i] = true;
                shared[next] = true;
            }
        }
        if (names.size() == 1 && times.get(0) == null) {
            times.set(0, openTime);
        }
        List<Seen> seen = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            seen.add(new Seen(names.get(i), times.get(i), shared[i]));
        }
        return seen;
    }

    /** "08:44", "09:47am", "08:05pm", "09;17". A time before 7 with no am/pm is the afternoon ("1:30" = 13:30). */
    private static LocalTime time(String hours, String minutes, String half) {
        int h = Integer.parseInt(hours);
        int min = Integer.parseInt(minutes);
        if (half != null) {
            boolean pm = half.equalsIgnoreCase("p");
            if (h > 12) {
                pm = false;
            } else if (h == 12) {
                h = pm ? 12 : 0;
                pm = false;
            }
            if (pm) {
                h += 12;
            }
        } else if (h >= 1 && h < 7) {
            h += 12;
        }
        return h > 23 || min > 59 ? null : LocalTime.of(h, min);
    }
}
