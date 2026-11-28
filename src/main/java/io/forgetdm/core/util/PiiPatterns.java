package io.forgetdm.core.util;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Dual-signal PII detection (name-based + value-based).
 * confidence = 0.6 * nameSignal + 0.4 * valueSignal
 */
public final class PiiPatterns {
    private static final java.util.Set<String> IBAN_COUNTRIES = java.util.Set.of(
            "AD", "AE", "AL", "AT", "AZ", "BA", "BE", "BG", "BH", "BR", "BY",
            "CH", "CR", "CY", "CZ", "DE", "DK", "DO", "EE", "EG", "ES", "FI",
            "FO", "FR", "GB", "GE", "GI", "GL", "GR", "GT", "HR", "HU", "IE",
            "IL", "IQ", "IS", "IT", "JO", "KW", "KZ", "LB", "LC", "LI", "LT",
            "LU", "LV", "MC", "MD", "ME", "MK", "MR", "MT", "MU", "NL", "NO",
            "PK", "PL", "PS", "PT", "QA", "RO", "RS", "SA", "SC", "SE", "SI",
            "SK", "SM", "ST", "SV", "TL", "TN", "TR", "UA", "VA", "VG", "XK");

    private PiiPatterns() {}

    /** A text column (notes, comments, descriptions) with identifiers inside the text. */
    public static final String FREE_TEXT_PII = "FREE_TEXT_PII";

    /** piiType -> column-name regex */
    public static final Map<String, Pattern> NAME_HINTS = new LinkedHashMap<>();
    /** piiType -> value regex */
    public static final Map<String, Pattern> VALUE_HINTS = new LinkedHashMap<>();
    /** piiType -> suggested MaskFunction name */
    public static final Map<String, String> SUGGESTED = new LinkedHashMap<>();

    static {
        name("EMAIL", "(^|_)(e?mail)(_|$)|email_address");
        name("SSN", "(^|_)(ssn|social_sec|social_security)(_|$)");
        name("CREDIT_CARD", "(^|_)(card_?num(ber)?|card_?no|cc_?num(ber)?|ccn|credit_?card(_?(num|number|no))?|pan)(_|$)");
        name("FIRST_NAME", "(^|_)(first_?name|fname|given_?name)(_|$)");
        name("MIDDLE_NAME", "(^|_)(middle_?name|mname)(_|$)");
        name("LAST_NAME", "(^|_)(last_?name|lname|sur_?name|family_?name)(_|$)");
        name("FULL_NAME", "(^|_)(full_?name|customer_?name|name)($)");
        name("DOB", "(^|_)(dob|birth_?date|date_of_birth|birthdate)(_|$)");
        name("PHONE", "(^|_)(phone|mobile|cell|contact_no|telephone)(_|$)");
        name("FULL_ADDRESS", "(^|_)(full_?address|mailing_?address|billing_?address|shipping_?address|address_full)(_|$)|^(address|addr)$");
        // Network and electronic addresses (ip_address, mac_addr, email_address, web_address) are not postal
        // addresses; the look-behind keeps them for IP_ADDRESS, MAC_ADDRESS, EMAIL and URL.
        name("ADDRESS", "(^|_)(?<!(?:^|_)(?:ip|ipv4|ipv6|mac|email|e_mail|web)_)(address|addr|street)(_|$)|address_line");
        name("CITY", "(^|_)city(_|$)");
        name("ZIP", "(^|_)(zip|postal|pincode|postcode)(_|$)");
        name("STATE", "(^|_)state(_|$)");
        name("COMPANY", "(^|_)(company|employer|organization|org_name)(_|$)");
        // Banking / financial & other regulated identifiers
        name("IBAN", "(^|_)iban(_|$)");
        name("SWIFT_BIC", "(^|_)(swift|bic|swift_?code|bic_?code)(_|$)");
        name("BANK_ACCOUNT", "(^|_)(account_?no|account_?num|acct_?no|acct_?num|bank_?account|account_?number|iban)(_|$)");
        name("ROUTING", "(^|_)(routing|aba|sort_?code)(_|$)");
        name("IN_IFSC", "(^|_)(ifsc|ifsc_?code)(_|$)");
        name("TAX_ID", "(^|_)(national_?id|tax_?id|tin|ein|vat_?(id|no|number)|tax_?(no|number))(_|$)");
        // Country-specific national identifiers. Each has a value validator below, so a column of real
        // Aadhaar, PAN, NINO or SIN values is found even when its name says nothing.
        name("AADHAAR", "(^|_)((aadhaar|aadhar|adhar)(_?(no|number|id))?|uid_?(no|number)|uidai)(_|$)");
        name("IN_GSTIN", "(^|_)(gstin|gst_?(no|number|id))(_|$)");
        name("IN_UPI", "(^|_)(upi_?(id|vpa|address)|vpa)(_|$)");
        name("IN_MICR", "(^|_)(micr|micr_?code)(_|$)");
        name("IN_VID", "(^|_)(aadhaar_?vid|virtual_?aadhaar_?id)(_|$)");
        name("IN_PASSPORT", "(^|_)(indian_?passport)(_?(no|number))?(_|$)");
        name("IN_VOTER_ID", "(^|_)(voter_?id|epic_?(no|number))(_|$)");
        name("IN_DRIVING_LICENCE", "(^|_)(indian_?(driving_?licen[cs]e|dl))(_|$)");
        name("IN_PAN", "(^|_)(pan_?(no|number|card|id)|permanent_?account_?number|income_?tax_?pan)(_|$)");
        name("UK_NINO", "(^|_)(nino|ni_?(no|number)|national_?insurance(_?(no|number))?)(_|$)");
        name("CA_SIN", "(^|_)(sin_?(no|number)|social_?insurance(_?(no|number))?)(_|$)");
        name("IP_ADDRESS", "(^|_)(ip|ip_?addr|ip_?address|ipv4|ipv6)(_|$)");
        name("PASSPORT", "(^|_)(passport|passport_?no|passport_?number)(_|$)");
        name("DRIVER_LICENSE", "(^|_)(driver_?license|dl_?no|license_?no|licence_?no)(_|$)");
        name("USERNAME", "(^|_)(username|user_?name|login|userid|user_?id)(_|$)");
        name("PASSWORD", "(^|_)(password|passwd|pwd|secret|api_?key|token)(_|$)");
        name("MAC_ADDRESS", "(^|_)(mac|mac_?addr|mac_?address)(_|$)");
        name("GENDER", "(^|_)(gender|sex)(_|$)");
        // Healthcare / payment / privacy-regulation scope identifiers.
        name("MEDICAL_RECORD_NUMBER", "(^|_)(mrn|medical_?record|patient_?record|health_?record)(_|$)");
        name("HEALTH_PLAN_ID", "(^|_)(health_?plan|member_?health_?id|insurance_?member|beneficiary_?id)(_|$)");
        name("DIAGNOSIS_CODE", "(^|_)(diagnosis|diagnostic|icd_?10?|icd_?code)(_|$)");
        name("PRESCRIPTION_ID", "(^|_)(prescription|rx_?id|rx_?number|medication_?order)(_|$)");
        name("BIOMETRIC_ID", "(^|_)(biometric|fingerprint|face_?template|voice_?print|retina)(_|$)");
        name("GENETIC_DATA", "(^|_)(genetic|genomic|dna_?profile|gene_?sequence)(_|$)");
        name("CVV", "(^|_)(cvv|cvc|card_?security_?code)(_|$)");
        name("CARD_EXPIRY", "(^|_)(card_?expiry|card_?expiration|expiry_?date|expiration_?date)(_|$)");
        name("DEVICE_ID", "(^|_)(device_?id|advertising_?id|mobile_?device_?id)(_|$)");
        name("COOKIE_ID", "(^|_)(cookie_?id|tracking_?id|browser_?id)(_|$)");
        name("GEOLOCATION", "(^|_)(geo_?location|latitude|longitude|gps|location_?coordinates)(_|$)");
        name("RACE_ETHNICITY", "(^|_)(race|ethnicity|ethnic_?origin)(_|$)");
        name("RELIGION", "(^|_)(religion|religious_?belief)(_|$)");
        // Additional regulated-data identifiers used by HIPAA, PCI DSS and privacy-law scope profiles.
        name("FAX", "(^|_)(fax|facsimile|fax_?number)(_|$)");
        name("AGE", "(^|_)(age|patient_?age|member_?age|age_?years)(_|$)");
        name("HEALTH_DATE", "(^|_)(admission|discharge|service|treatment|procedure|death)_?date(_|$)");
        name("HEALTH_DATA", "(^|_)(medical_?condition|health_?condition|clinical_?note|lab_?result|allergy|treatment_?detail)(_|$)");
        name("PERSON_ID", "(^|_)(patient|person|consumer|subject|resident)_?(id|identifier|number)(_|$)");
        name("CERTIFICATE_LICENSE", "(^|_)(certificate|certification|professional_?license|licence|license)_?(id|no|num|number)?(_|$)");
        name("VEHICLE_ID", "(^|_)(vin|vehicle_?(id|number)|license_?plate|licence_?plate|vehicle_?registration)(_|$)");
        name("URL", "(^|_)(url|uri|website|web_?address|profile_?url)(_|$)");
        name("PHOTO_IMAGE", "(^|_)(photo|photograph|facial_?image|profile_?image|patient_?image)(_|$)");
        name("SIGNATURE", "(^|_)(signature|digital_?signature|signature_?image)(_|$)");
        name("CARD_SERVICE_CODE", "(^|_)(card_?service_?code|service_?code)(_|$)");
        name("FULL_TRACK_DATA", "(^|_)(full_?track|track_?1|track_?2|magnetic_?stripe|chip_?track)(_|$)");
        name("PIN_BLOCK", "(^|_)(pin|pin_?block|encrypted_?pin|card_?pin)(_|$)");
        name("ACCOUNT_CREDENTIAL", "(^|_)(account_?login|login_?credential|authentication_?credential|access_?credential)(_|$)");
        name("POLITICAL_OPINION", "(^|_)(political_?opinion|political_?affiliation|party_?affiliation)(_|$)");
        name("UNION_MEMBERSHIP", "(^|_)(union_?membership|trade_?union|labor_?union)(_|$)");
        name("SEXUAL_ORIENTATION", "(^|_)(sexual_?orientation|sex_?life)(_|$)");
        name("CRIMINAL_RECORD", "(^|_)(criminal_?record|criminal_?conviction|offense|offence)(_|$)");
        name("EDUCATION_RECORD", "(^|_)(education_?record|student_?record|transcript|academic_?record)(_|$)");
        name("EMPLOYMENT_DATA", "(^|_)(employment_?history|employee_?record|job_?history|salary|compensation)(_|$)");

        value("EMAIL", "^[\\w.+-]+@[\\w-]+\\.[\\w.]+$");
        value("SSN", "^\\d{3}-\\d{2}-\\d{4}$");                       // require the dashed shape (bare 9-digit is too id-like)
        value("CREDIT_CARD", "^[\\d][\\d -]{11,21}[\\d]$");
        value("DOB", "^\\d{4}-\\d{2}-\\d{2}$|^\\d{2}/\\d{2}/\\d{4}$");
        // A phone value needs phone structure: a North American 3-3-4 number (optional +1, brackets,
        // separators, extension) or an international number written with a leading +. The old
        // "7-18 digits, dots and dashes" shape also matched account, routing and passport numbers,
        // IPv4 addresses, ZIP+4 codes and dates. Bare digit strings still need a phone column name;
        // see looksLikePhone.
        value("PHONE", "^(?:\\+?1[ .-]?)?(?:\\([2-9]\\d{2}\\)|[2-9]\\d{2})[ .-]?[2-9]\\d{2}[ .-]?\\d{4}"
                + "(?:\\s*(?:x|ext\\.?)\\s*\\d{1,6})?$|^\\+[1-9][\\d ().-]{6,20}\\d$");
        value("ZIP", "^\\d{5}-\\d{4}$");                              // dashed ZIP+4; bare 5/6 digits stay name-driven only
        // UK and Canadian postcodes have letters in fixed positions, unlike bare 5/6-digit codes.
        value("POSTCODE", "^(?i:(?:[A-PR-UWYZ][0-9][0-9A-HJKPS-UW]?|[A-PR-UWYZ][A-HK-Y][0-9][0-9ABEHMNPRV-Y]?)\\s?[0-9][ABD-HJLNP-UW-Z]{2}"
                + "|[ABCEGHJ-NPRSTVXY][0-9][ABCEGHJ-NPRSTV-Z]\\s?[0-9][ABCEGHJ-NPRSTV-Z][0-9])$");
        // Street lines: a house number, up to five words, then a street-type word. P.O. boxes too.
        value("ADDRESS", "^(?i:(?:\\d{1,6}[A-Z]?(?:[-/]\\d{1,5})?,?\\s+(?:[\\p{L}0-9.'-]+\\s+){0,5}"
                + "(?:street|st|avenue|ave|road|rd|boulevard|blvd|lane|ln|drive|dr|court|ct|way|place|pl|terrace|ter"
                + "|circle|cir|highway|hwy|parkway|pkwy|square|sq|trail|trl|crescent|close|gardens|nagar|marg|colony"
                + "|layout|chowk|gali)\\b\\.?(?:[\\s,#]+(?:apt|apartment|unit|suite|ste|flat|floor|fl)\\.?\\s*[\\w-]+)?)"
                + "|p\\.?\\s?o\\.?\\s+box\\s+\\d{1,8})$");
        // A street line followed by town and a postcode/state, separated by commas.
        value("FULL_ADDRESS", "^(?i:\\d{1,6}[A-Z]?\\s+[^,]{3,60},\\s*[^,]{2,40}(?:,\\s*[^,]{2,40}){0,2},?\\s*"
                + "(?:[A-Z]{2}\\s+\\d{5}(?:-\\d{4})?|\\d{6}|[A-Z]{1,2}\\d[A-Z\\d]?\\s?\\d[A-Z]{2}|[A-Z]\\d[A-Z]\\s?\\d[A-Z]\\d))$");
        value("AADHAAR", "^[2-9]\\d{3}[ -]?\\d{4}[ -]?\\d{4}$");   // plus Verhoeff, see looksLikeAadhaar
        value("IN_PAN", "^[A-Z]{3}[ABCFGHJLPT][A-Z]\\d{4}[A-Z]$");
        value("IN_IFSC", "^[A-Z]{4}0[A-Z0-9]{6}$");
        value("IN_GSTIN", "^[0-9]{2}[A-Z]{3}[ABCFGHJLPT][A-Z][0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$");
        // A VPA-shaped candidate, not an account-existence or PSP-directory check. Dotted domains remain email.
        value("IN_UPI", "^[A-Za-z0-9][A-Za-z0-9._-]{1,255}@[A-Za-z][A-Za-z0-9-]{1,63}$");
        value("IN_PASSPORT", "^[A-Z][0-9]{7}$");
        value("IN_VOTER_ID", "^[A-Z]{3}[0-9]{7}$");
        value("IN_DRIVING_LICENCE", "^[A-Z]{2}[0-9]{2}[12][0-9]{3}[0-9]{7}$");
        value("UK_NINO", "^(?!BG|GB|KN|NK|NT|TN|ZZ)[A-CEGHJ-PR-TW-Z][A-CEGHJ-NPR-TW-Z]\\s?\\d{2}\\s?\\d{2}\\s?\\d{2}\\s?[A-D]$");
        value("CA_SIN", "^[1-79]\\d{2}[ -]?\\d{3}[ -]?\\d{3}$");    // plus Luhn, see looksLikeSin
        value("IBAN", "^[A-Z]{2}\\d{2}[A-Z0-9]{10,30}$");
        value("SWIFT_BIC", "^[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?$");
        value("IP_ADDRESS", "^(\\d{1,3}\\.){3}\\d{1,3}$|^([0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}$");
        value("MAC_ADDRESS", "^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$");
        value("URL", "^(?i:https?://|www\\.)[^\\s]+$");
        value("VEHICLE_ID", "^[A-HJ-NPR-Z0-9]{17}$");

        SUGGESTED.put("EMAIL", "EMAIL");
        SUGGESTED.put("SSN", "SSN");
        SUGGESTED.put("CREDIT_CARD", "CREDIT_CARD");
        SUGGESTED.put("FIRST_NAME", "FIRST_NAME");
        SUGGESTED.put("LAST_NAME", "LAST_NAME");
        SUGGESTED.put("FULL_NAME", "FULL_NAME");
        SUGGESTED.put("DOB", "DOB_AGE_BAND");
        SUGGESTED.put("PHONE", "PHONE");
        SUGGESTED.put("FULL_ADDRESS", "ADDRESS_US");
        SUGGESTED.put("ADDRESS", "ADDRESS_STREET");
        SUGGESTED.put("CITY", "CITY_STATE_ZIP");
        SUGGESTED.put("ZIP", "CITY_STATE_ZIP");
        SUGGESTED.put("STATE", "CITY_STATE_ZIP");
        SUGGESTED.put("COMPANY", "COMPANY");
        // No dedicated maskers for these yet — fall back to safe, format-aware functions.
        SUGGESTED.put("IBAN", "IBAN");
        SUGGESTED.put("SWIFT_BIC", "SWIFT_BIC");
        SUGGESTED.put("BANK_ACCOUNT", "BANK_ACCOUNT");
        SUGGESTED.put("ROUTING", "ABA_ROUTING");
        SUGGESTED.put("TAX_ID", "NATIONAL_ID");
        SUGGESTED.put("IP_ADDRESS", "IP_ADDRESS");
        SUGGESTED.put("PASSPORT", "CHARACTER_MAP");
        SUGGESTED.put("DRIVER_LICENSE", "CHARACTER_MAP");
        SUGGESTED.put("USERNAME", "TOKENIZE");
        SUGGESTED.put("PASSWORD", "NULLIFY");
        SUGGESTED.put("MAC_ADDRESS", "MAC_ADDRESS");
        SUGGESTED.put("GENDER", "SECURE_LOOKUP");
        SUGGESTED.put("MEDICAL_RECORD_NUMBER", "TOKENIZE");
        SUGGESTED.put("HEALTH_PLAN_ID", "TOKENIZE");
        SUGGESTED.put("DIAGNOSIS_CODE", "CHARACTER_MAP");
        SUGGESTED.put("PRESCRIPTION_ID", "TOKENIZE");
        SUGGESTED.put("BIOMETRIC_ID", "TOKENIZE");
        SUGGESTED.put("GENETIC_DATA", "TOKENIZE");
        SUGGESTED.put("CVV", "NULLIFY");
        SUGGESTED.put("CARD_EXPIRY", "CHARACTER_MAP");
        SUGGESTED.put("DEVICE_ID", "TOKENIZE");
        SUGGESTED.put("COOKIE_ID", "TOKENIZE");
        SUGGESTED.put("GEOLOCATION", "REDACT");
        SUGGESTED.put("RACE_ETHNICITY", "REDACT");
        SUGGESTED.put("RELIGION", "REDACT");
        SUGGESTED.put("FAX", "PHONE");
        SUGGESTED.put("AGE", "NUMERIC_NOISE");
        SUGGESTED.put("HEALTH_DATE", "DATE_SHIFT");
        SUGGESTED.put("HEALTH_DATA", "REDACT");
        SUGGESTED.put("PERSON_ID", "TOKENIZE");
        SUGGESTED.put("CERTIFICATE_LICENSE", "CHARACTER_MAP");
        SUGGESTED.put("VEHICLE_ID", "TOKENIZE");
        SUGGESTED.put("URL", "TOKENIZE");
        SUGGESTED.put("PHOTO_IMAGE", "NULLIFY");
        SUGGESTED.put("SIGNATURE", "NULLIFY");
        SUGGESTED.put("CARD_SERVICE_CODE", "CHARACTER_MAP");
        SUGGESTED.put("FULL_TRACK_DATA", "NULLIFY");
        SUGGESTED.put("PIN_BLOCK", "NULLIFY");
        SUGGESTED.put("ACCOUNT_CREDENTIAL", "NULLIFY");
        SUGGESTED.put("POLITICAL_OPINION", "REDACT");
        SUGGESTED.put("UNION_MEMBERSHIP", "REDACT");
        SUGGESTED.put("SEXUAL_ORIENTATION", "REDACT");
        SUGGESTED.put("CRIMINAL_RECORD", "REDACT");
        SUGGESTED.put("EDUCATION_RECORD", "REDACT");
        SUGGESTED.put("EMPLOYMENT_DATA", "REDACT");
        SUGGESTED.put("AADHAAR", "NATIONAL_ID");
        SUGGESTED.put("IN_IFSC", "NATIONAL_ID");
        for (String type : List.of("IN_GSTIN", "IN_UPI", "IN_MICR", "IN_VID", "IN_PASSPORT", "IN_VOTER_ID", "IN_DRIVING_LICENCE"))
            SUGGESTED.put(type, "NATIONAL_ID");
        SUGGESTED.put("MIDDLE_NAME", "MIDDLE_NAME");
        SUGGESTED.put("IN_PAN", "NATIONAL_ID");
        SUGGESTED.put("UK_NINO", "NATIONAL_ID");
        SUGGESTED.put("CA_SIN", "NATIONAL_ID");
        SUGGESTED.put("POSTCODE", "CHARACTER_MAP");
        // Identifiers found inside free text are masked in place; the rest of the text is kept.
        SUGGESTED.put(FREE_TEXT_PII, "PARTIAL_MASK");
    }

    private static void name(String t, String re) { NAME_HINTS.put(t, Pattern.compile(re, Pattern.CASE_INSENSITIVE)); }
    private static void value(String t, String re) { VALUE_HINTS.put(t, Pattern.compile(re)); }

    /** The original, loose phone shape. Only used for columns whose name already says phone. */
    private static final Pattern LOOSE_PHONE = Pattern.compile("^\\+?[\\d().\\- ]{7,18}$");
    private static final Pattern SSN_SHAPE = Pattern.compile("^\\d{3}-\\d{2}-\\d{4}$");

    /** Literal syntax only. No DNS or remote lookup; excludes six-group MAC addresses. */
    public static boolean looksLikeIp(String value) {
        if (value == null) return false;
        String v = value.trim();
        if (!v.contains(":")) return ipv4(v);
        if (!v.matches("[0-9a-fA-F:.]+") || v.contains(":::")) return false;
        if ((v.startsWith(":") && !v.startsWith("::")) || (v.endsWith(":") && !v.endsWith("::"))) return false;
        if (v.contains(".")) {
            int last = v.lastIndexOf(':');
            if (!ipv4(v.substring(last + 1))) return false;
            v = v.substring(0, last + 1) + "0:0";
        }
        int compressed = v.indexOf("::");
        if (compressed >= 0 && compressed != v.lastIndexOf("::")) return false;
        if (compressed < 0 && (v.startsWith(":") || v.endsWith(":"))) return false;
        String[] groups = v.split(":", -1);
        int count = 0;
        for (String group : groups) {
            if (group.isEmpty()) continue;
            if (!group.matches("[0-9a-fA-F]{1,4}")) return false;
            count++;
        }
        return compressed >= 0 ? count < 8 : count == 8;
    }

    private static boolean ipv4(String v) {
        String[] parts = v.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (!p.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(p) > 255) return false;
        }
        return true;
    }

    /** Structural GSTIN + base-36 check digit; does not verify registration or issuance. */
    public static boolean looksLikeGstin(String value) {
        if (value == null || !VALUE_HINTS.get("IN_GSTIN").matcher(value).matches()) return false;
        int state = Integer.parseInt(value.substring(0, 2));
        if (!((state >= 1 && state <= 38) || state == 97 || state == 99)) return false;
        String alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        int sum = 0, factor = 2;
        for (int i = 13; i >= 0; i--) {
            int product = alphabet.indexOf(value.charAt(i)) * factor;
            sum += product / 36 + product % 36;
            factor = 3 - factor;
        }
        return value.charAt(14) == alphabet.charAt((36 - sum % 36) % 36);
    }

    /**
     * Phone value check. A value in a phone-named column may use any common phone shape, including
     * bare digits and local formats. Elsewhere it must match the phone value pattern and carry some
     * phone formatting (a leading +, brackets, spaces, dots or dashes): a bare 10-digit string is as
     * likely an account number as a phone number. An SSN-shaped value is never taken as a phone.
     */
    public static boolean looksLikePhone(Pattern valuePattern, String value, boolean phoneNamedColumn) {
        if (value == null) return false;
        String v = value.trim();
        if (v.isEmpty()) return false;
        boolean matches = valuePattern != null && valuePattern.matcher(v).matches();
        if (phoneNamedColumn) return matches || (LOOSE_PHONE.matcher(v).matches() && !SSN_SHAPE.matcher(v).matches());
        return matches && !v.chars().allMatch(Character::isDigit);
    }

    /** Credit-card value check stronger than regex: digits length + Luhn. */
    public static boolean looksLikeCard(String v) {
        if (v == null) return false;
        String d = v.replaceAll("[ -]", "");
        return d.matches("\\d{12,19}") && Luhn.isValid(d);
    }

    /** ISO 13616 MOD-97 validation keeps ordinary references from looking like IBANs. */
    public static boolean looksLikeIban(String value) {
        if (value == null) return false;
        String iban = value.replaceAll("\\s+", "").toUpperCase(java.util.Locale.ROOT);
        if (!iban.matches("[A-Z]{2}\\d{2}[A-Z0-9]{10,30}")) return false;
        if (!IBAN_COUNTRIES.contains(iban.substring(0, 2))) return false;
        String rearranged = iban.substring(4) + iban.substring(0, 4);
        int remainder = 0;
        for (int i = 0; i < rearranged.length(); i++) {
            char ch = rearranged.charAt(i);
            if (Character.isDigit(ch)) {
                remainder = (remainder * 10 + (ch - '0')) % 97;
            } else {
                int expanded = ch - 'A' + 10;
                remainder = (remainder * 100 + expanded) % 97;
            }
        }
        return remainder == 1;
    }

    private static final int[][] VERHOEFF_D = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9}, {1, 2, 3, 4, 0, 6, 7, 8, 9, 5}, {2, 3, 4, 0, 1, 7, 8, 9, 5, 6},
            {3, 4, 0, 1, 2, 8, 9, 5, 6, 7}, {4, 0, 1, 2, 3, 9, 5, 6, 7, 8}, {5, 9, 8, 7, 6, 0, 4, 3, 2, 1},
            {6, 5, 9, 8, 7, 1, 0, 4, 3, 2}, {7, 6, 5, 9, 8, 2, 1, 0, 4, 3}, {8, 7, 6, 5, 9, 3, 2, 1, 0, 4},
            {9, 8, 7, 6, 5, 4, 3, 2, 1, 0}};
    private static final int[][] VERHOEFF_P = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9}, {1, 5, 7, 6, 2, 8, 3, 0, 9, 4}, {5, 8, 0, 3, 7, 9, 6, 1, 4, 2},
            {8, 9, 1, 6, 0, 4, 3, 5, 2, 7}, {9, 4, 5, 3, 1, 2, 6, 8, 7, 0}, {4, 2, 8, 6, 5, 7, 3, 9, 0, 1},
            {2, 7, 9, 3, 8, 0, 6, 4, 1, 5}, {7, 0, 4, 6, 9, 1, 3, 2, 5, 8}};

    /** Verhoeff check digit, used by Aadhaar. */
    public static boolean verhoeffValid(String digits) {
        int c = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(digits.length() - 1 - i) - '0';
            if (d < 0 || d > 9) return false;
            c = VERHOEFF_D[c][VERHOEFF_P[i % 8][d]];
        }
        return c == 0;
    }

    /** 12 digits, first digit 2-9, Verhoeff check digit. Optional 4-4-4 grouping. */
    public static boolean looksLikeAadhaar(String value) {
        if (value == null) return false;
        String v = value.trim();
        if (!v.matches("[2-9]\\d{3}[ -]?\\d{4}[ -]?\\d{4}")) return false;
        String d = v.replaceAll("[ -]", "");
        // Repeated or ascending fillers (2222..., 234567890123) are test values, not identities.
        if (d.chars().distinct().count() < 4) return false;
        return verhoeffValid(d);
    }

    /** Canadian SIN: 9 digits, not starting 0 or 8, Luhn. */
    public static boolean looksLikeSin(String value) {
        if (value == null) return false;
        String v = value.trim();
        if (!v.matches("[1-79]\\d{2}[ -]?\\d{3}[ -]?\\d{3}")) return false;
        String d = v.replaceAll("[ -]", "");
        return d.chars().distinct().count() >= 3 && luhn(d);
    }

    /** Luhn over any length (Luhn.isValid requires card lengths). */
    static boolean luhn(String digits) {
        int sum = 0; boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (d < 0 || d > 9) return false;
            if (alt) { d *= 2; if (d > 9) d -= 9; }
            sum += d; alt = !alt;
        }
        return sum % 10 == 0;
    }

    /**
     * US SSN/ITIN structure: area not 000 or 666, group 01-99, serial 0001-9999. Accepts the dashed
     * form, nine bare digits, and (for numeric columns that lost a leading zero) seven or eight digits.
     */
    public static boolean ssnValid(String value, boolean allowLostLeadingZeros) {
        if (value == null) return false;
        String v = value.trim();
        String d;
        if (v.matches("\\d{3}-\\d{2}-\\d{4}") || v.matches("\\d{3} \\d{2} \\d{4}")) d = v.replaceAll("[ -]", "");
        else if (v.matches("\\d{9}")) d = v;
        else if (allowLostLeadingZeros && v.matches("\\d{7,8}")) d = "0".repeat(9 - v.length()) + v;
        else return false;
        int area = Integer.parseInt(d.substring(0, 3));
        int group = Integer.parseInt(d.substring(3, 5));
        int serial = Integer.parseInt(d.substring(5));
        // 900-999 are ITINs rather than SSNs; they are taxpayer identifiers and just as sensitive.
        if (area == 0 || area == 666 || group == 0 || serial == 0) return false;
        return true;
    }

    /** Credit card with a real issuer prefix (2-6) and Luhn; stricter than looksLikeCard for numeric columns. */
    public static boolean looksLikeIssuedCard(String value) {
        if (!looksLikeCard(value)) return false;
        String d = value.replaceAll("[ -]", "");
        char first = d.charAt(0);
        return d.length() >= 13 && first >= '2' && first <= '6' && d.chars().distinct().count() > 1;
    }
}
