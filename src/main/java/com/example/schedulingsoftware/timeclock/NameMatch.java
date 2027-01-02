package com.example.schedulingsoftware.timeclock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Finds who a loosely written name is. The camera team writes first names, short forms and the odd misspelling
 * ("Balbhav" for Baibhav); the pool to choose from is small (one area's people), so a first name nearly always
 * points at one person, and whoever is scheduled at that store that day wins a tie.
 */
final class NameMatch {

    /** Someone the name could be. {@code atStore}: scheduled at the row's store that day; {@code scheduled}: working that day. */
    record Person(long id, String firstName, String lastName, boolean atStore, boolean scheduled) {
    }

    /**
     * @param sure       the one person it is; null when nobody fits or several fit equally
     * @param candidates everyone who fits, the best first
     */
    record Result(Long sure, List<Long> candidates) {
    }

    private NameMatch() {
    }

    static Result find(String written, List<Person> people) {
        record Scored(long id, int score) {
        }
        List<Scored> scored = new ArrayList<>();
        for (Person p : people) {
            int s = score(written, p.firstName(), p.lastName());
            if (s > 0) {
                scored.add(new Scored(p.id(), s + (p.atStore() ? 10 : 0) + (p.scheduled() ? 5 : 0)));
            }
        }
        scored.sort(Comparator.comparingInt(Scored::score).reversed());
        List<Long> ids = scored.stream().map(Scored::id).toList();
        boolean oneBest = !scored.isEmpty() && (scored.size() == 1 || scored.get(0).score() > scored.get(1).score());
        return new Result(oneBest ? ids.get(0) : null, ids);
    }

    /** How well a written name fits a person: 0 = not at all, 100 = their first name exactly. */
    static int score(String written, String firstName, String lastName) {
        String[] words = written == null ? new String[0] : written.trim().split("\\s+");
        String w = key(written);
        String first = key(firstName);
        String given = key(firstName == null ? "" : firstName.trim().split("\\s+")[0]);
        String last = key(lastName);
        if (w.isEmpty() || given.isEmpty()) {
            return 0;
        }
        if (w.equals(given) || w.equals(first)) {
            return 100;
        }
        if (words.length > 1 && key(words[0]).equals(given) && !last.isEmpty()
                && last.startsWith(key(words[words.length - 1]))) {
            return 95; // "Karla T", "Karla Torres"
        }
        if (w.equals(first + last) || (!last.isEmpty() && w.equals(last))) {
            return 90;
        }
        for (String part : firstName.trim().split("\\s+")) {
            if (w.equals(key(part))) {
                return 85; // "Ali" for Syed Ali
            }
        }
        int d = distance(w, given);
        if (d <= 1 && w.length() >= 4) {
            return 75;
        }
        if (d <= 2 && w.length() >= 7) {
            return 65;
        }
        if ((w.length() >= 3 && given.startsWith(w)) || (given.length() >= 3 && w.startsWith(given))) {
            return 60; // "Shash" for Shashwat
        }
        if (!last.isEmpty() && w.length() >= 4 && distance(w, last) <= 1) {
            return 55;
        }
        return 0;
    }

    /** Letters and digits only, lower case: "Josey 2" → "josey2". */
    static String key(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{Nd}]", "");
    }

    /** How many single-letter slips apart two words are (a missing, extra, wrong or swapped letter each count one). */
    static int distance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }

    /**
     * Which of the area's stores a short name on the sheet means ("Rosmeade", "Josey1"): the index of the one
     * store that fits best, or -1 when none or several do. Each store is given by the names it goes by (its name,
     * its short code).
     */
    static int store(String written, List<List<String>> stores) {
        String w = key(written);
        if (w.isEmpty()) {
            return -1;
        }
        // "Josey1" is the first Josey: plain "Josey" in the app.
        String plain = w.length() > 1 && w.endsWith("1") && !Character.isDigit(w.charAt(w.length() - 2))
                ? w.substring(0, w.length() - 1) : w;
        int best = 0;
        int index = -1;
        boolean tie = false;
        for (int i = 0; i < stores.size(); i++) {
            int s = 0;
            for (String name : stores.get(i)) {
                s = Math.max(s, storeScore(w, plain, name));
            }
            if (s > best) {
                best = s;
                index = i;
                tie = false;
            } else if (s == best && s > 0) {
                tie = true;
            }
        }
        return tie ? -1 : index;
    }

    private static int storeScore(String w, String plain, String storeName) {
        if (storeName == null || storeName.isBlank()) {
            return 0;
        }
        String full = key(storeName);
        // "ATDAL123-S-JOSEY 2" → "josey2": the words after the store's code.
        StringBuilder tailWords = new StringBuilder();
        for (String word : storeName.trim().split("[^\\p{L}\\p{Nd}]+")) {
            boolean code = word.matches(".*\\p{L}.*") && word.matches(".*\\d.*") || word.length() == 1 && Character.isLetter(word.charAt(0));
            if (code && tailWords.length() == 0) {
                continue;
            }
            tailWords.append(word);
        }
        String tail = key(tailWords.toString());
        for (String store : tail.isEmpty() || tail.equals(full) ? List.of(full) : List.of(full, tail)) {
            if (store.equals(w)) {
                return 100;
            }
            if (store.equals(plain)) {
                return 95;
            }
            if (w.length() >= 5 && distance(w, store) <= 1) {
                return 80;
            }
            if (plain.length() >= 5 && distance(plain, store) <= 1) {
                return 75;
            }
        }
        if (plain.length() >= 4 && !tail.isEmpty() && (tail.startsWith(plain) || plain.startsWith(tail))) {
            return 50;
        }
        return 0;
    }
}
