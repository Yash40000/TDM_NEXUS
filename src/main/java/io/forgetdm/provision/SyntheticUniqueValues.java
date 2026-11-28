package io.forgetdm.provision;

import io.forgetdm.core.synth.GeneratorPacks;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/**
 * Value rules that keep generated data unique and consistent in every generation path (in-memory, single
 * worker streaming and partition workers) without a "seen" set shared between workers:
 * <ul>
 *   <li>a unique value comes from a unique index (the row number, or the key for a keyed column), so two
 *       workers never produce the same value and a rerun produces the same data;</li>
 *   <li>a value never grows past its column: the number that makes a value unique replaces the end of the
 *       value instead of being appended and then cut off by the loader;</li>
 *   <li>a keyed column takes its value from its key alone, so the same key gives the same value in any table
 *       and any run that uses the same seed and generator settings;</li>
 *   <li>values already stored in the target can be checked without holding them as strings.</li>
 * </ul>
 */
final class SyntheticUniqueValues {
    private SyntheticUniqueValues() {}

    // ------------------------------------------------------------------- keys

    /** One spelling per key: trimmed, and whole numbers without leading zeros, so "00123", "123" and "123.0" match. */
    static String normalizeKey(String key) {
        if (key == null) return null;
        String k = key.trim();
        if (k.isEmpty()) return null;
        String digits = k.startsWith("+") ? k.substring(1) : k;
        int dot = digits.indexOf('.');
        if (dot > 0 && digits.substring(dot + 1).matches("0+")) digits = digits.substring(0, dot);
        if (digits.matches("-?\\d{1,18}")) return Long.toString(Long.parseLong(digits));
        return k;
    }

    /**
     * The index a key gives its column's generator. Whole numbers (CUSTOMER_ID 1042) and numbered codes
     * (CUST-0001042) use their number, so different keys get different indexes and index-based values (PAN
     * slots, email numbers) stay unique per key. Any other key is hashed into a large range.
     */
    static long keyIndex(String key) {
        String k = normalizeKey(key);
        if (k == null) return 1L;
        int end = k.length(), start = end;
        while (start > 0 && Character.isDigit(k.charAt(start - 1))) start--;
        if (start < end && end - start <= 18) {
            long n = Long.parseLong(k.substring(start, end));
            if (n >= 1) return n;
        }
        return 1L + Math.floorMod(hash64(k), 1L << 53);
    }

    /**
     * Random stream for one keyed value. It depends only on the run seed, the generator and its settings, and
     * the key, never on the table, column or row, so the same customer gets the same PAN wherever it appears.
     */
    static Random keyRandom(long seed, String generator, String param1, String param2, String key) {
        String attribute = nz(generator).trim().toUpperCase(Locale.ROOT) + '\u0001' + nz(param1).trim()
                + '\u0001' + nz(param2).trim();
        return new Random(mix(mix(seed ^ hash64(attribute)) ^ hash64(nz(normalizeKey(key)))));
    }

    // ----------------------------------------------------------- unique values

    /** NATIONAL_ID with type IN_PAN. */
    static boolean isIndianPan(String generator, String param1) {
        return "NATIONAL_ID".equalsIgnoreCase(nz(generator).trim())
                && nz(param1).toUpperCase(Locale.ROOT).contains("IN_PAN");
    }

    /** The PAN that owns slot {@code index}. Any positive index works; indexes past the last slot wrap around. */
    static String pan(String generated, long index) {
        return GeneratorPacks.uniquePan(generated, 1L + Math.floorMod(index - 1L, GeneratorPacks.PAN_UNIQUE_SLOTS));
    }

    /**
     * Index for probe number {@code probe}: the row's own index first, then whole strides past it. With the
     * stride set past every index the run uses, a probe never lands on another row's index.
     */
    static long probe(long index, long stride, int probe) {
        if (probe <= 0) return index;
        try {
            return Math.addExact(index, Math.multiplyExact(Math.max(1L, stride), (long) probe));
        } catch (ArithmeticException e) {
            return 1L + Math.floorMod(mix(index + probe), Long.MAX_VALUE);
        }
    }

    /** Cut a value to the column length before it is checked, so the check sees what the database will store. */
    static String fit(String value, int maxLen) {
        return value == null || maxLen <= 0 || value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    /**
     * Make a value unique with its index, without growing past {@code maxLen} (0 = no limit). An email gets
     * "+index" before the "@", shortening the part before it when needed; any other value ends in "-index",
     * replacing its last characters when needed. Values made with different indexes always differ.
     */
    static String disambiguate(String value, long index, int maxLen) {
        String base = value == null ? "" : value;
        int at = base.indexOf('@');
        if (at > 0) {
            String local = base.substring(0, at), domain = base.substring(at), tag = "+" + index;
            if (maxLen <= 0 || local.length() + tag.length() + domain.length() <= maxLen) return local + tag + domain;
            int keep = maxLen - tag.length() - domain.length();
            if (keep >= 1) return local.substring(0, keep) + tag + domain;
        }
        String tag = "-" + index;
        if (maxLen <= 0 || base.length() + tag.length() <= maxLen) return base + tag;
        if (tag.length() > maxLen) {
            throw new IllegalArgumentException("a " + maxLen + "-character column cannot hold the number " + index
                    + " that keeps this value unique");
        }
        return base.substring(0, maxLen - tag.length()) + tag;
    }

    // --------------------------------------------------------- existing values

    /**
     * Values already stored in one target column, for INSERT runs that keep them. Holds 64-bit fingerprints
     * (8 bytes a value) instead of strings. Past {@link #EXACT_LIMIT} values it switches to a fixed 64 MB filter,
     * which can report a free value as taken (that row then gets another value) but never misses a stored one.
     * Matching ignores case and trailing spaces, so it also holds for case-insensitive collations and CHAR padding.
     */
    static final class Existing {
        static final int EXACT_LIMIT = 10_000_000;
        private static final int FILTER_BITS = 1 << 29;
        private static final int FILTER_HASHES = 7;

        private final int exactLimit;
        private long[] prints;
        private int size;
        private long[] filter;
        private long count;
        private boolean sealed;

        Existing() { this(EXACT_LIMIT); }

        /** {@code exactLimit}: values kept exactly before switching to the filter (smaller in tests). */
        Existing(int exactLimit) {
            this.exactLimit = Math.max(1, exactLimit);
            this.prints = new long[Math.min(1024, this.exactLimit)];
        }

        void add(String value) {
            if (value == null) return;
            if (sealed) throw new IllegalStateException("existing values are already sealed");
            long print = fingerprint(value);
            count++;
            if (filter != null) { setBits(print); return; }
            if (size == prints.length) {
                if (size >= exactLimit) { toFilter(); setBits(print); return; }
                prints = Arrays.copyOf(prints, (int) Math.min(exactLimit, size * 2L));
            }
            prints[size++] = print;
        }

        /** Finish loading: sort the fingerprints so lookups are a binary search. */
        Existing seal() {
            if (!sealed && filter == null) {
                Arrays.sort(prints, 0, size);
                int unique = 0;
                for (int i = 0; i < size; i++) if (unique == 0 || prints[unique - 1] != prints[i]) prints[unique++] = prints[i];
                size = unique;
                if (prints.length > size + 1024) prints = Arrays.copyOf(prints, size);
            }
            sealed = true;
            return this;
        }

        boolean contains(String value) {
            if (value == null) return false;
            if (!sealed) throw new IllegalStateException("seal() existing values before checking them");
            long print = fingerprint(value);
            if (filter == null) return Arrays.binarySearch(prints, 0, size, print) >= 0;
            long h2 = mix(print) | 1L;
            for (int i = 0; i < FILTER_HASHES; i++) {
                int bit = (int) Math.floorMod(print + i * h2, (long) FILTER_BITS);
                if ((filter[bit >>> 6] & (1L << (bit & 63))) == 0L) return false;
            }
            return true;
        }

        /** Values read, including repeats. */
        long count() { return count; }

        boolean exact() { return filter == null; }

        static Existing of(Iterable<String> values) {
            Existing existing = new Existing();
            for (String value : values) existing.add(value);
            return existing.seal();
        }

        private void toFilter() {
            filter = new long[FILTER_BITS >>> 6];
            for (int i = 0; i < size; i++) setBits(prints[i]);
            prints = new long[0];
            size = 0;
        }

        private void setBits(long print) {
            long h2 = mix(print) | 1L;
            for (int i = 0; i < FILTER_HASHES; i++) {
                int bit = (int) Math.floorMod(print + i * h2, (long) FILTER_BITS);
                filter[bit >>> 6] |= 1L << (bit & 63);
            }
        }

        private static long fingerprint(String value) {
            int end = value.length();
            while (end > 0 && value.charAt(end - 1) == ' ') end--;
            return hash64(value.substring(0, end).toLowerCase(Locale.ROOT));
        }
    }

    // ------------------------------------------------------------------ hashing

    static long hash64(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0, n = s.length(); i < n; i++) { h ^= s.charAt(i); h *= 0x100000001b3L; }
        return mix(h ^ s.length());
    }

    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
