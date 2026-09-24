package io.forgetdm.core.synth;

import java.util.*;
import java.util.function.BiFunction;

/** Small, curated locale fixtures, not a national address directory or identity issuance service.
 * All fields select the same row by one-based row index and offset. This is intentionally independent
 * of per-column random streams so related fields agree in every consumer, not only JSON generation.
 */
final class CountryGeneratorPack {
    private record Place(String city, String region, String postal) {}
    private record Country(String name, String currency, String language, String zone, List<Place> places) {}
    private static final Map<String, Country> COUNTRIES = countries();
    static final List<String> FIELDS = List.of("COUNTRY", "COUNTRY_NAME", "CURRENCY", "LANGUAGE", "TIMEZONE", "CITY", "REGION", "POSTAL");
    static String supported() { return String.join("|", COUNTRIES.keySet()); }
    private CountryGeneratorPack() {}

    static BiFunction<Long, Random, String> compile(String field, String country, String offset) {
        String code = country.isBlank() ? "US" : country.trim().toUpperCase(Locale.ROOT);
        Country c = COUNTRIES.get(code);
        if (c == null) throw new IllegalArgumentException("Supported locale fixture countries: " + supported());
        long shift;
        try { shift = offset.isBlank() ? 0 : Long.parseLong(offset.trim()); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Profile offset must be a whole number"); }
        if (shift < 0 || shift > 1_000_000_000) throw new IllegalArgumentException("Profile offset must be 0..1000000000");
        long start = shift;
        return (row, random) -> {
            if (row < 1) throw new IllegalArgumentException("Row index must be positive");
            Place p = c.places().get((int)(((row - 1) % c.places().size() + start % c.places().size()) % c.places().size()));
            return switch (field) {
                case "COUNTRY" -> code;
                case "COUNTRY_NAME" -> c.name();
                case "CURRENCY" -> c.currency();
                case "LANGUAGE" -> c.language();
                case "TIMEZONE" -> c.zone();
                case "CITY" -> p.city();
                case "REGION" -> p.region();
                case "POSTAL" -> p.postal();
                default -> throw new IllegalArgumentException("Unknown locale field: " + field);
            };
        };
    }

    private static Map<String, Country> countries() {
        Map<String, Country> m = new LinkedHashMap<>();
        put(m, "US", "United States", "USD", "en-US", "America/New_York", "New York~NY~10001", "Brooklyn~NY~11201");
        put(m, "GB", "United Kingdom", "GBP", "en-GB", "Europe/London", "London~England~SW1A 1AA", "Edinburgh~Scotland~EH1 1YZ");
        put(m, "IN", "India", "INR", "en-IN", "Asia/Kolkata", "Mumbai~MH~400001", "Bengaluru~KA~560001");
        put(m, "DE", "Germany", "EUR", "de-DE", "Europe/Berlin", "Berlin~Berlin~10115", "Munich~Bavaria~80331");
        put(m, "FR", "France", "EUR", "fr-FR", "Europe/Paris", "Paris~Ile-de-France~75001", "Lyon~Auvergne-Rhone-Alpes~69001");
        put(m, "CA", "Canada", "CAD", "en-CA", "America/Toronto", "Toronto~ON~M5V 3L9", "Ottawa~ON~K1A 0A9");
        put(m, "AU", "Australia", "AUD", "en-AU", "Australia/Sydney", "Sydney~NSW~2000", "Newcastle~NSW~2300");
        put(m, "NZ", "New Zealand", "NZD", "en-NZ", "Pacific/Auckland", "Auckland~Auckland~1010", "Wellington~Wellington~6011");
        put(m, "JP", "Japan", "JPY", "ja-JP", "Asia/Tokyo", "Tokyo~Tokyo~100-0001", "Osaka~Osaka~530-0001");
        put(m, "SG", "Singapore", "SGD", "en-SG", "Asia/Singapore", "Singapore~Central~018956", "Singapore~Central~238801");
        put(m, "BR", "Brazil", "BRL", "pt-BR", "America/Sao_Paulo", "Sao Paulo~SP~01001-000", "Rio de Janeiro~RJ~20040-020");
        put(m, "MX", "Mexico", "MXN", "es-MX", "America/Mexico_City", "Mexico City~CDMX~06000", "Mexico City~CDMX~06700");
        put(m, "ZA", "South Africa", "ZAR", "en-ZA", "Africa/Johannesburg", "Cape Town~Western Cape~8001", "Johannesburg~Gauteng~2001");
        put(m, "ES", "Spain", "EUR", "es-ES", "Europe/Madrid", "Madrid~Madrid~28001", "Barcelona~Catalonia~08001");
        put(m, "IT", "Italy", "EUR", "it-IT", "Europe/Rome", "Rome~Lazio~00118", "Milan~Lombardy~20121");
        put(m, "NL", "Netherlands", "EUR", "nl-NL", "Europe/Amsterdam", "Amsterdam~North Holland~1012 JS", "Rotterdam~South Holland~3011 AD");
        put(m, "CH", "Switzerland", "CHF", "de-CH", "Europe/Zurich", "Zurich~Zurich~8001", "Bern~Bern~3011");
        put(m, "SE", "Sweden", "SEK", "sv-SE", "Europe/Stockholm", "Stockholm~Stockholm~111 20", "Gothenburg~Vastra Gotaland~411 03");
        put(m, "NO", "Norway", "NOK", "nb-NO", "Europe/Oslo", "Oslo~Oslo~0150", "Bergen~Vestland~5003");
        put(m, "IE", "Ireland", "EUR", "en-IE", "Europe/Dublin", "Dublin~Dublin~D02 X285", "Cork~Cork~T12 K8AF");
        put(m, "AE", "United Arab Emirates", "AED", "ar-AE", "Asia/Dubai", "Dubai~Dubai~", "Abu Dhabi~Abu Dhabi~");
        put(m, "QA", "Qatar", "QAR", "ar-QA", "Asia/Qatar", "Doha~Doha~", "Al Rayyan~Al Rayyan~");
        return Collections.unmodifiableMap(m);
    }
    private static void put(Map<String,Country> m, String code, String name, String currency, String language, String zone, String... places) {
        List<Place> rows = Arrays.stream(places).map(s -> { String[] p=s.split("~",-1); return new Place(p[0],p[1],p[2]); }).toList();
        m.put(code, new Country(name,currency,language,zone,rows));
    }
}
