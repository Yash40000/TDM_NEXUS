package io.forgetdm.core.synth;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.BiFunction;

/** Independently implemented, bounded generator packs. No network, files, scripts or system clock.
 * Presets are explicitly marked; they are not counted as new algorithms. Identifiers are test data,
 * not issued accounts/credentials. A seeded output is not a cryptographic secret.
 */
public final class GeneratorPacks {
    @FunctionalInterface private interface Compiler { BiFunction<Long, Random, String> compile(String a, String b); }
    private record Definition(Generators.GeneratorSpec spec, List<String> types, boolean preset, Compiler compiler) {}
    private static final Map<String, Definition> DEFINITIONS = build();
    private GeneratorPacks() {}

    public static boolean contains(String name) { return DEFINITIONS.containsKey(name); }
    public static List<Generators.GeneratorSpec> specs() { return DEFINITIONS.values().stream().map(Definition::spec).toList(); }
    public static List<String> types(String name) { return DEFINITIONS.get(name).types(); }
    public static boolean preset(String name) { return contains(name) && DEFINITIONS.get(name).preset(); }
    public static BiFunction<Long, Random, String> compile(String name, String a, String b) {
        Definition d = DEFINITIONS.get(name);
        if (d == null) throw new IllegalArgumentException("Unknown generator pack entry: " + name);
        a = a == null ? "" : a; b = b == null ? "" : b;
        if (a.length() > 512 || b.length() > 512) throw bad("Parameters cannot exceed 512 characters");
        if (d.spec().param1().isEmpty() && !a.isEmpty() || d.spec().param2().isEmpty() && !b.isEmpty()) throw bad("Unused parameters must be empty");
        return d.compiler().compile(a, b);
    }
    private static Map<String, Definition> build() {
        Map<String, Definition> m = new LinkedHashMap<>();
        add(m, "FAX", "Contact", "Fictional fax endpoint shape, not a verified fax line. IN numbers may coincide with real numbers; never dial. US uses 555-01xx.", "country: US or IN", "format: E164, DIGITS or NATIONAL", "string", (a,b) -> {
            String country = option(a,"US","US","IN"), format = option(b,"E164","E164","DIGITS","NATIONAL");
            return (i,r) -> {
                if (country.equals("US")) return phone(r,"US",format);
                String[] std = {"11", "22", "33", "44", "80", "40"};
                String area = std[r.nextInt(std.length)], subscriber = "2" + digits(r,7);
                return switch(format) { case "E164" -> "+91" + area + subscriber; case "DIGITS" -> area + subscriber; default -> "0" + area + "-" + subscriber; };
            };
        });
        for (String field : CountryGeneratorPack.FIELDS) {
            add(m, "LOCALE_" + field, "Locale fixtures", "Small illustrative locale fixture (two rows per country). Postcodes are example shapes, not verified city/postcode assignments or deliverable addresses. Matching country/offset and row select the same tuple across LOCALE_* fields. Repeats every two rows. AE/QA postcode is empty. Countries: " + CountryGeneratorPack.supported(),
                    "country (US)", "profile offset (0)", "string", (a,b) -> CountryGeneratorPack.compile(field,a,b));
        }
        add(m, "LIST_CYCLE", "Combinations", "Cycle through ordered values; one-based row index, wraps at end. Not persistent across runs.", "values A|B|C", "zero-based offset (0)", "string", (a,b) -> {
            var values = choices(a, "A|B|C"); long offset = whole(b, 0, 0, 1_000_000_000);
            return (i,r) -> values[(int)((index(i) % values.length + offset % values.length) % values.length)];
        });
        add(m, "COMBINATION_VALUE", "Combinations", "Repeat each choice for stride rows, then cycle. Use strides 1,N,N*M on different fields for Cartesian combinations; not pairwise coverage.", "values A|B|C", "stride (1)", "string", (a,b) -> {
            var values = choices(a, "A|B|C"); long stride = whole(b, 1, 1, 1_000_000_000);
            return (i,r) -> values[(int)((index(i) / stride) % values.length)];
        });
        add(m, "BOUNDARY_INTEGER", "Negative & boundary", "Cycles min-1,min,min+1,max-1,max,max+1. Intentionally includes invalid values outside configured bounds.", "minimum (0)", "maximum (100)", "integer", (a,b) -> {
            long lo = whole(a, 0, -999_999_999, 999_999_999), hi = whole(b, 100, -999_999_999, 999_999_999); ordered(lo, hi);
            long[] values = {lo-1,lo,lo+1,hi-1,hi,hi+1}; return (i,r) -> Long.toString(values[(int)(index(i)%6)]);
        });
        add(m, "BOUNDARY_DECIMAL", "Negative & boundary", "Cycles min-0.01,min,min+0.01,max-0.01,max,max+0.01. Intentionally includes out-of-range values.", "minimum (0)", "maximum (100)", "number", (a,b) -> {
            BigDecimal lo = decimal(a, "0"), hi = decimal(b, "100"); ordered(lo.doubleValue(), hi.doubleValue());
            if (lo.abs().compareTo(new BigDecimal("999999999")) > 0 || hi.abs().compareTo(new BigDecimal("999999999")) > 0) throw bad("Boundary endpoints must be within +/-999999999");
            BigDecimal step = new BigDecimal("0.01"); var values = List.of(lo.subtract(step),lo,lo.add(step),hi.subtract(step),hi,hi.add(step));
            return (i,r) -> values.get((int)(index(i)%6)).toPlainString();
        });
        add(m, "BINOMIAL", "Distribution", "Number of successes from independent trials. Bounded to 1,000 trials per value.", "trials (10)", "probability (0.5)", "integer", (a,b) -> {
            int trials = (int)whole(a, 10, 0, 1000); double p = real(b, .5, 0, 1);
            return (i,r) -> { int hits=0; for(int j=0;j<trials;j++) if(r.nextDouble()<p) hits++; return Integer.toString(hits); };
        });
        add(m, "POISSON", "Distribution", "Poisson count, lambda 0..100; bounded inversion sampling.", "lambda (5)", "", "integer", (a,b) -> {
            double lambda = real(a, 5, 0, 100);
            return (i,r) -> { double p=Math.exp(-lambda), c=p, u=r.nextDouble(); int k=0; while(u>c && k<1000) { p*=lambda/++k; c+=p; } if(k==1000) throw bad("Poisson sampling bound exceeded"); return Integer.toString(k); };
        });
        add(m, "EXPONENTIAL", "Distribution", "Exponential waiting time, six decimals; values above maximum are censored to maximum (not resampled).", "rate (1)", "maximum (1000000)", "number", (a,b) -> {
            double rate=real(a,1,.000001,1_000_000), max=real(b,1_000_000,0,1_000_000_000);
            return (i,r) -> num(Math.min(max,-Math.log1p(-r.nextDouble())/rate));
        });
        add(m, "GEOMETRIC", "Distribution", "Trials until first success, probability 0.001..1.", "probability (0.5)", "", "integer", (a,b) -> {
            double p=real(a,.5,.001,1); return (i,r) -> p==1 ? "1" : Long.toString(1+(long)(Math.log1p(-r.nextDouble())/Math.log1p(-p)));
        });
        add(m, "LOG_NORMAL", "Distribution", "Log-normal value, six decimals; capped at 1 billion. Parameters are mean/stddev of underlying normal.", "log mean (0)", "log stddev (1)", "number", (a,b) -> {
            double mean=real(a,0,-20,20), sd=real(b,1,0,5); return (i,r) -> num(Math.min(1_000_000_000,Math.exp(mean+sd*r.nextGaussian())));
        });
        add(m, "TRIANGULAR", "Distribution", "Symmetric triangular distribution with mode at midpoint, six decimals.", "minimum (0)", "maximum (100)", "number", (a,b) -> {
            double lo=real(a,0,-1e9,1e9), hi=real(b,100,-1e9,1e9); ordered(lo,hi);
            return (i,r) -> num(lo+(hi-lo)*(r.nextDouble()+r.nextDouble())/2);
        });
        add(m, "BETA", "Distribution", "Beta distribution, shape parameters 1..100, six decimals.", "alpha (2)", "beta (2)", "number", (a,b) -> {
            double alpha=real(a,2,1,100), beta=real(b,2,1,100); return (i,r) -> { double x=gamma(alpha,r), y=gamma(beta,r); return num(x/(x+y)); };
        });
        add(m, "HEX_STRING", "Encoding & identifiers", "Seeded lowercase hexadecimal text; not a secret.", "characters (32)", "", "string", (a,b) -> randomText((int)whole(a,32,1,512),"0123456789abcdef"));
        add(m, "BASE64_BYTES", "Encoding & identifiers", "Base64 of seeded bytes; not encryption or a credential.", "bytes (24)", "STANDARD|URL (STANDARD)", "string", (a,b) -> {
            int size=(int)whole(a,24,1,384); String mode=option(b,"STANDARD","STANDARD","URL");
            return (i,r) -> { byte[] bytes=new byte[size]; r.nextBytes(bytes); return (mode.equals("URL")?Base64.getUrlEncoder().withoutPadding():Base64.getEncoder()).encodeToString(bytes); };
        });
        add(m, "UUID_V4", "Encoding & identifiers", "Seeded RFC variant/version-4 UUID. Reproducible, not a cryptographically secure token.", "", "", "string", (a,b) -> (i,r) -> new UUID((r.nextLong() & 0xffffffffffff0fffL)|0x4000L,(r.nextLong() & 0x3fffffffffffffffL)|0x8000000000000000L).toString());
        add(m, "SHA256_ROW", "Encoding & identifiers", "SHA-256 of prefix, row and seeded random value. Test fingerprint, not password hashing.", "prefix (test)", "", "string", (a,b) -> {
            String prefix=a.isBlank()?"test":a; return (i,r) -> digest(prefix+"|"+i+"|"+r.nextLong());
        });
        add(m, "EAN13", "Retail identifiers", "13-digit GS1-style mod-10 checksum. Random payload, not an assigned product code.", "", "", "string", (a,b) -> checksum(12));
        add(m, "UPC_A", "Retail identifiers", "12-digit mod-10 checksum. Random payload, not an assigned product code.", "", "", "string", (a,b) -> checksum(11));
        add(m, "GTIN14", "Retail identifiers", "14-digit mod-10 checksum. Not an assigned trade item.", "", "", "string", (a,b) -> checksum(13));
        add(m, "ISBN13_TEST", "Retail identifiers", "978-prefixed, checksum-valid ISBN shape. Not an assigned publication.", "", "", "string", (a,b) -> (i,r) -> mod10("978"+digits(r,9)));
        add(m, "LUHN_NUMBER", "Encoding & identifiers", "Numeric test identifier with Luhn check digit. Does not guarantee uniqueness or registration.", "total digits (16)", "numeric prefix", "string", (a,b) -> {
            int length=(int)whole(a,16,2,64); if(!b.matches("[0-9]*") || b.length()>=length) throw bad("Prefix must be digits shorter than total length");
            return (i,r) -> { String payload=b+digits(r,length-b.length()-1); int sum=0; for(int j=payload.length()-1,k=0;j>=0;j--,k++){int n=payload.charAt(j)-'0'; if(k%2==0){n*=2;if(n>9)n-=9;}sum+=n;} return payload+(10-sum%10)%10; };
        });
        add(m, "DOCUMENTATION_IPV4", "Network", "IPv4 from RFC 5737 documentation blocks only; never probes a network.", "", "", "string", (a,b) -> (i,r) -> List.of("192.0.2.","198.51.100.","203.0.113.").get(r.nextInt(3))+(1+r.nextInt(254)));
        add(m, "DOCUMENTATION_IPV6", "Network", "IPv6 under documentation prefix 2001:db8::/32; no connectivity implied.", "", "", "string", (a,b) -> (i,r) -> "2001:db8:"+Integer.toHexString(r.nextInt(65536))+":"+Integer.toHexString(r.nextInt(65536))+"::"+Integer.toHexString(1+r.nextInt(65535)));
        add(m, "HTTP_METHOD", "Network", "HTTP method vocabulary, independent of endpoint support.", "", "", "string", (a,b) -> pick("GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS"));
        add(m, "MIME_TYPE", "Network", "Common media types; content must be generated separately.", "", "", "string", (a,b) -> pick("application/json|application/xml|text/plain|text/csv|application/pdf|image/png"));
        add(m, "HTTP_TEST_URL", "Network", "HTTPS URL on reserved .test domain with encoded row path. Does not call the endpoint.", "host label (service)", "", "string", (a,b) -> {
            String host=a.isBlank()?"service":a; if(!host.matches("[a-z][a-z0-9-]{0,61}[a-z0-9]|[a-z]")) throw bad("Enter one lowercase DNS label"); return (i,r) -> "https://"+host+".test/records/"+i;
        });
        add(m, "SEMVER", "Technical", "Semantic version major.minor.patch with bounded random components.", "maximum component (20)", "", "string", (a,b) -> {
            int max=(int)whole(a,20,0,10000); return (i,r) -> r.nextInt(max+1)+"."+r.nextInt(max+1)+"."+r.nextInt(max+1);
        });
        add(m, "COLOR_HEX", "Technical", "Six-digit RGB web colour.", "", "", "string", (a,b) -> (i,r) -> String.format(Locale.ROOT,"#%06x",r.nextInt(0x1000000)));
        add(m, "UNICODE_TEXT", "Text", "Repeatable random code points from a small explicit script sample, not natural-language text.", "LATIN|GREEK|CYRILLIC|ARABIC|DEVANAGARI|HAN|EMOJI", "characters (12)", "string", (a,b) -> {
            String script=option(a,"LATIN","LATIN","GREEK","CYRILLIC","ARABIC","DEVANAGARI","HAN","EMOJI");
            String alphabet=switch(script){case "GREEK"->"αβγδεζηθικλμνξοπρστυφχψω";case "CYRILLIC"->"абвгдежзийклмнопрстуфхцчш";case "ARABIC"->"ابتثجحخدذرزسشصضطظعغفقكلمنهوي";case "DEVANAGARI"->"अआइईउऊएऐओऔकखगघचछजझ";case "HAN"->"山水木火土日月星天地人";case "EMOJI"->"😀🚀🌍✅🧪";default->"abcdefghijklmnopqrstuvwxyz";};
            return randomText((int)whole(b,12,1,256),alphabet);
        });
        add(m, "STRING_LENGTH_BOUNDARY", "Negative & boundary", "Repeated X at lengths min-1,min,min+1,max-1,max,max+1 (never negative). Tests length constraints, not realistic text.", "minimum length (1)", "maximum length (20)", "string", (a,b) -> {
            int lo=(int)whole(a,1,0,511),hi=(int)whole(b,20,0,511); ordered(lo,hi); int[] sizes={Math.max(0,lo-1),lo,lo+1,Math.max(0,hi-1),hi,hi+1};return (i,r)->"X".repeat(sizes[(int)(index(i)%6)]);
        });
        add(m, "DATE_SEQUENCE", "Date/Time", "ISO dates from explicit start (default 2000-01-01) and day step. Restarts every run.", "start ISO date", "step days (1)", "string", (a,b) -> {
            LocalDate start=date(a,"2000-01-01"); long step=whole(b,1,-36500,36500);return (i,r)->start.plusDays(Math.multiplyExact(index(i),step)).toString();
        });
        add(m, "BUSINESS_DATE", "Date/Time", "Uniform Monday-Friday dates between inclusive endpoints. Weekends excluded; public holidays are NOT modeled.", "start ISO date (2020-01-01)", "end ISO date (2030-12-31)", "string", (a,b) -> {
            LocalDate start=date(a,"2020-01-01"),end=date(b,"2030-12-31"); long days=ChronoUnit.DAYS.between(start,end); if(days<0||days>36500)throw bad("Date window must be ordered and at most 36500 days");
            List<String> dates=new ArrayList<>(); for(long d=0;d<=days;d++){var day=start.plusDays(d);if(day.getDayOfWeek().getValue()<6)dates.add(day.toString());}if(dates.isEmpty())throw bad("Window contains no weekdays");return(i,r)->dates.get(r.nextInt(dates.size()));
        });
        add(m, "MONTH_END", "Date/Time", "Last day of a sampled month in an inclusive year range.", "first year (2020)", "last year (2030)", "string", (a,b) -> {
            int lo=(int)whole(a,2020,1,9999),hi=(int)whole(b,2030,1,9999);ordered(lo,hi);return(i,r)->YearMonth.of(lo+r.nextInt(hi-lo+1),1+r.nextInt(12)).atEndOfMonth().toString();
        });
        add(m, "LEAP_DAY", "Date/Time", "February 29 in a leap year from the inclusive year range; rejects ranges without a leap year.", "first year (2000)", "last year (2040)", "string", (a,b) -> {
            int lo=(int)whole(a,2000,1,9999),hi=(int)whole(b,2040,1,9999);ordered(lo,hi);List<Integer> years=new ArrayList<>();for(int y=lo;y<=hi;y++)if(Year.isLeap(y))years.add(y);if(years.isEmpty())throw bad("No leap year in range");return(i,r)->LocalDate.of(years.get(r.nextInt(years.size())),2,29).toString();
        });
        add(m, "UTC_TIMESTAMP", "Date/Time", "Uniform second-resolution UTC instant between explicit inclusive endpoints. No system clock.", "start ISO instant (2020-01-01T00:00:00Z)", "end ISO instant (2030-01-01T00:00:00Z)", "string", (a,b) -> {
            Instant lo=instant(a,"2020-01-01T00:00:00Z"),hi=instant(b,"2030-01-01T00:00:00Z");long seconds=ChronoUnit.SECONDS.between(lo,hi);if(seconds<0||seconds>3_153_600_000L)throw bad("Timestamp window must be ordered and at most 100 years");return(i,r)->lo.plusSeconds(r.nextLong(seconds+1)).toString();
        });
        add(m, "DURATION_ISO", "Date/Time", "ISO-8601 duration sampled in whole seconds.", "minimum seconds (0)", "maximum seconds (86400)", "string", (a,b) -> {
            long lo=whole(a,0,0,1_000_000_000),hi=whole(b,86400,0,1_000_000_000);ordered(lo,hi);return(i,r)->Duration.ofSeconds(lo+r.nextLong(hi-lo+1)).toString();
        });
        // ---- Person, identity and user ------------------------------------------------------------
        add(m, "PASSWORD", "Person", "Test password of the given length. STRONG has at least one upper-case letter, lower-case letter, digit and symbol; ALNUM letters and digits; LETTERS letters only; PIN digits only. Seeded test data, not a secret.", "length (12)", "style: STRONG, ALNUM, LETTERS or PIN", "string", "Vq7#mP2x!Lr9", (a,b) -> {
            int length=(int)whole(a,12,4,128); String style=option(b,"STRONG","STRONG","ALNUM","LETTERS","PIN");
            return (i,r) -> password(r,length,style);
        });
        add(m, "NATIONAL_ID", "Person", "Format-valid national identifier: UK_NINO (never-allocated prefixes excluded, suffix A-D), CA_SIN (Luhn-valid), IN_PAN (individual, 4th letter P), IN_AADHAAR (Verhoeff-valid, starts 2-9). Values may coincide with real identifiers; use only in test environments.", "type: UK_NINO, CA_SIN, IN_PAN or IN_AADHAAR", "format: PLAIN or SPACED", "string", "AB123456C", (a,b) -> {
            String type=option(a,"UK_NINO","UK_NINO","CA_SIN","IN_PAN","IN_AADHAAR","IN_GSTIN","IN_UPI","IN_MICR","IN_VID","IN_PASSPORT","IN_VOTER_ID","IN_DRIVING_LICENCE"); boolean spaced=option(b,"PLAIN","PLAIN","SPACED").equals("SPACED");
            return (i,r) -> nationalId(r,type,spaced);
        });
        add(m, "PHONE_BY_COUNTRY", "Person", "Phone number by country. US uses the fictional 555-01xx exchange and UK the Ofcom drama range 07700 900xxx, so neither reaches a real person; IN is a format-valid mobile number (6-9 then 9 digits) that may be in use.", "country: US, UK or IN", "format: NATIONAL, E164 or DIGITS", "string", "+447700900123", (a,b) -> {
            String country=option(a,"US","US","UK","IN"); String format=option(b,"NATIONAL","NATIONAL","E164","DIGITS");
            return (i,r) -> phone(r,country,format);
        });
        // ---- Location -------------------------------------------------------------------------------
        add(m, "ADDRESS_LINE2", "Location", "Second address line (Apt, Suite, Unit, Floor) for the given share of rows; empty for the rest.", "share of rows filled % (40)", "", "string", "Apt 4B", (a,b) -> {
            int share=(int)whole(a,40,0,100);
            return (i,r) -> r.nextInt(100) >= share ? "" : switch (r.nextInt(4)) {
                case 0 -> "Apt " + (1 + r.nextInt(40)) + (r.nextBoolean() ? "" : String.valueOf((char)('A' + r.nextInt(6))));
                case 1 -> "Suite " + (100 + r.nextInt(900));
                case 2 -> "Unit " + (1 + r.nextInt(99));
                default -> "Floor " + (1 + r.nextInt(30));
            };
        });
        // ---- Date / time ----------------------------------------------------------------------------
        add(m, "TIMESTAMP_SEQUENCE", "Date/Time", "Ordered UTC timestamps: row 1 is the start and each next row is one step later (e.g. 15m, 1h, 1d, 1w) - event streams, schedules, audit trails. Restarts every run.", "start ISO instant (2024-01-01T09:00:00Z)", "step: number + s, m, h, d or w (1h)", "string", "2024-01-01T09:00:00Z", (a,b) -> {
            Instant start=instant(a,"2024-01-01T09:00:00Z"); long step=stepSeconds(b.isBlank()?"1h":b);
            return (i,r) -> start.plusSeconds(Math.multiplyExact(index(i),step)).toString();
        });
        add(m, "BUSINESS_HOURS_TIMESTAMP", "Date/Time", "Local timestamp on a Monday-Friday between 09:00 and 17:00 (whole minutes) in the inclusive date window. Public holidays are not modeled.", "start ISO date (2024-01-01)", "end ISO date (2024-12-31)", "string", "2024-03-05T10:37:00", (a,b) -> {
            LocalDate start=date(a,"2024-01-01"),end=date(b,"2024-12-31"); long days=ChronoUnit.DAYS.between(start,end); if(days<0||days>36500)throw bad("Date window must be ordered and at most 36500 days");
            List<LocalDate> weekdays=new ArrayList<>(); for(long d=0;d<=days;d++){var day=start.plusDays(d);if(day.getDayOfWeek().getValue()<6)weekdays.add(day);} if(weekdays.isEmpty())throw bad("Window contains no weekdays");
            return (i,r) -> weekdays.get(r.nextInt(weekdays.size())).atTime(9,0).plusMinutes(r.nextInt(8*60)).toString() + ":00";
        });
        // ---- Finance ------------------------------------------------------------------------------
        add(m, "CVV", "Finance", "Card security code: 3 digits (Visa, Mastercard, ...) or 4 digits (Amex).", "digits: 3 or 4 (3)", "", "string", "482", (a,b) -> {
            int digits=(int)whole(a,3,3,4); return (i,r) -> digits(r,digits);
        });
        add(m, "IFSC", "Finance", "Indian bank branch code: 4-letter bank code, 0, then a 6-character branch code. Bank codes are public; branches are random.", "bank code, e.g. HDFC (random)", "", "string", "HDFC0001234", (a,b) -> {
            String bank=a.isBlank()?"":a.trim().toUpperCase(Locale.ROOT); if(!bank.isEmpty()&&!bank.matches("[A-Z]{4}"))throw bad("Bank code must be 4 letters");
            String[] banks={"HDFC","ICIC","SBIN","UTIB","KKBK","PUNB","BARB","CNRB","IDIB","YESB","INDB","UBIN"};
            return (i,r) -> (bank.isEmpty()?banks[r.nextInt(banks.length)]:bank) + "0" + digits(r,6);
        });
        add(m, "SORT_CODE", "Finance", "UK bank sort code (six digits).", "format: DASHED or DIGITS", "", "string", "20-45-77", (a,b) -> {
            boolean dashed=option(a,"DASHED","DASHED","DIGITS").equals("DASHED");
            return (i,r) -> { String d=digits(r,6); return dashed ? d.substring(0,2)+"-"+d.substring(2,4)+"-"+d.substring(4) : d; };
        });
        add(m, "EIN", "Finance", "US Employer Identification Number NN-NNNNNNN with an IRS-assigned prefix.", "format: DASHED or DIGITS", "", "string", "27-1234567", (a,b) -> {
            boolean dashed=option(a,"DASHED","DASHED","DIGITS").equals("DASHED");
            int[] prefixes={1,2,3,4,5,6,10,11,12,13,14,15,16,20,21,22,23,24,25,26,27,30,31,32,33,34,35,36,37,38,39,40,41,42,43,44,45,46,47,48,50,51,52,53,54,55,56,57,58,59,60,61,62,63,64,65,66,67,68,71,72,73,74,75,76,77,80,81,82,83,84,85,86,87,88,90,91,92,93,94,95,98,99};
            return (i,r) -> String.format(Locale.ROOT,"%02d",prefixes[r.nextInt(prefixes.length)]) + (dashed?"-":"") + digits(r,7);
        });
        // ---- Network ----------------------------------------------------------------------------------
        add(m, "USER_AGENT", "Network", "Browser user-agent string from a small list of current desktop and mobile browsers.", "", "", "string", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) ...", (a,b) -> (i,r) -> USER_AGENTS[r.nextInt(USER_AGENTS.length)]);
        preset(m,"NAME_TITLE","Person","Mr|Ms|Mrs|Miss|Dr|Mx");
        preset(m,"CURRENCY_CODE","Finance","USD|EUR|GBP|INR|JPY|AUD|CAD|CHF|SGD|AED");
        // Industry dictionaries are illustrative presets, not standards-compliance or scenario models.
        preset(m,"BANK_ACCOUNT_TYPE","Banking","CHECKING|SAVINGS|CURRENT|FIXED_DEPOSIT|MONEY_MARKET");
        preset(m,"BANK_ACCOUNT_STATUS","Banking","ACTIVE|DORMANT|FROZEN|CLOSED|PENDING");
        preset(m,"BANK_TRANSACTION_TYPE","Banking","DEPOSIT|WITHDRAWAL|TRANSFER|PAYMENT|FEE|REVERSAL");
        preset(m,"BANK_TRANSACTION_STATUS","Banking","PENDING|POSTED|FAILED|REVERSED|DECLINED");
        preset(m,"BANK_CHANNEL","Banking","BRANCH|ATM|MOBILE|WEB|API|POS");
        preset(m,"KYC_STATUS","Banking","NOT_STARTED|PENDING|VERIFIED|REJECTED|EXPIRED");
        preset(m,"AML_REVIEW_STATUS","Banking","CLEAR|FLAGGED|UNDER_REVIEW|ESCALATED|CLOSED");
        preset(m,"LOAN_TYPE","Banking","PERSONAL|MORTGAGE|AUTO|STUDENT|BUSINESS|SECURED");
        preset(m,"LOAN_STATUS","Banking","APPLIED|APPROVED|DISBURSED|CURRENT|DELINQUENT|DEFAULTED|CLOSED");
        preset(m,"INTEREST_RATE_TYPE","Banking","FIXED|VARIABLE|FLOATING");
        preset(m,"REPAYMENT_FREQUENCY","Banking","WEEKLY|BIWEEKLY|MONTHLY|QUARTERLY|ANNUAL");
        preset(m,"CARD_STATUS","Banking","ISSUED|ACTIVE|BLOCKED|EXPIRED|CANCELLED");
        preset(m,"CARD_PRODUCT","Banking","DEBIT|CREDIT|PREPAID|VIRTUAL");
        preset(m,"PAYMENT_CHANNEL","Banking","ACH|WIRE|CARD|CASH|CHEQUE|INSTANT");
        preset(m,"PAYMENT_DECLINE_REASON","Banking","INSUFFICIENT_FUNDS|EXPIRED_CARD|LIMIT_EXCEEDED|FRAUD_SUSPECTED|INVALID_ACCOUNT");
        preset(m,"DISPUTE_STATUS","Banking","OPEN|EVIDENCE_REQUESTED|UNDER_REVIEW|RESOLVED|REJECTED");
        preset(m,"CUSTOMER_SEGMENT","Banking","RETAIL|SME|CORPORATE|PRIVATE_BANKING");
        preset(m,"BENEFICIARY_STATUS","Banking","PENDING|VERIFIED|ACTIVE|BLOCKED");
        preset(m,"INSURANCE_LINE","Insurance","AUTO|HOME|LIFE|HEALTH|TRAVEL|COMMERCIAL");
        preset(m,"POLICY_STATUS","Insurance","QUOTED|ACTIVE|LAPSED|CANCELLED|EXPIRED|RENEWED");
        preset(m,"CLAIM_STATUS","Insurance","SUBMITTED|UNDER_REVIEW|APPROVED|DENIED|PAID|CLOSED");
        preset(m,"CLAIM_TYPE","Insurance","ACCIDENT|THEFT|PROPERTY_DAMAGE|MEDICAL|LIABILITY");
        preset(m,"COVERAGE_LEVEL","Insurance","BASIC|STANDARD|PREMIUM|COMPREHENSIVE");
        preset(m,"UNDERWRITING_DECISION","Insurance","PENDING|ACCEPTED|REFERRED|DECLINED");
        preset(m,"BLOOD_GROUP","Healthcare","A+|A-|B+|B-|AB+|AB-|O+|O-");
        preset(m,"ENCOUNTER_TYPE","Healthcare","INPATIENT|OUTPATIENT|EMERGENCY|TELEHEALTH");
        preset(m,"APPOINTMENT_STATUS","Healthcare","BOOKED|CONFIRMED|ARRIVED|COMPLETED|CANCELLED|NO_SHOW");
        preset(m,"SPECIMEN_TYPE","Healthcare","BLOOD|URINE|SALIVA|TISSUE|SWAB");
        preset(m,"LAB_RESULT_FLAG","Healthcare","NORMAL|HIGH|LOW|CRITICAL|INCONCLUSIVE");
        preset(m,"OBSERVATION_UNIT","Healthcare","mg/dL|mmol/L|mmHg|bpm|kg|cm|Cel");
        preset(m,"TRIAGE_CATEGORY","Healthcare","RESUSCITATION|EMERGENT|URGENT|LESS_URGENT|NON_URGENT");
        preset(m,"INVENTORY_STATUS","Retail","IN_STOCK|LOW_STOCK|OUT_OF_STOCK|BACKORDERED|DISCONTINUED");
        preset(m,"FULFILLMENT_STATUS","Retail","UNFULFILLED|PICKING|PACKED|SHIPPED|DELIVERED|RETURNED");
        preset(m,"RETURN_REASON","Retail","DAMAGED|WRONG_ITEM|NOT_AS_DESCRIBED|UNWANTED|SIZE_ISSUE");
        preset(m,"DISCOUNT_TYPE","Retail","PERCENTAGE|FIXED_AMOUNT|FREE_SHIPPING|BUY_ONE_GET_ONE");
        preset(m,"SHIPPING_SERVICE","Retail","STANDARD|EXPRESS|OVERNIGHT|PICKUP");
        preset(m,"SUBSCRIPTION_STATUS","Telecom","TRIAL|ACTIVE|PAUSED|SUSPENDED|CANCELLED|EXPIRED");
        preset(m,"NETWORK_ACCESS_TYPE","Telecom","FIBER|DSL|CABLE|LTE|5G|SATELLITE");
        preset(m,"DEVICE_PLATFORM","Telecom","ANDROID|IOS|WINDOWS|LINUX|MACOS");
        preset(m,"SERVICE_TICKET_PRIORITY","Operations","LOW|MEDIUM|HIGH|CRITICAL");
        preset(m,"SERVICE_TICKET_STATUS","Operations","NEW|ASSIGNED|IN_PROGRESS|WAITING|RESOLVED|CLOSED");
        preset(m,"EMPLOYMENT_TYPE","Human resources","FULL_TIME|PART_TIME|CONTRACT|TEMPORARY|INTERN");
        preset(m,"EMPLOYMENT_STATUS","Human resources","ACTIVE|ON_LEAVE|TERMINATED|RETIRED");
        preset(m,"LEAVE_TYPE","Human resources","ANNUAL|SICK|PARENTAL|UNPAID|BEREAVEMENT");
        preset(m,"SHIPMENT_STATUS","Logistics","CREATED|COLLECTED|IN_TRANSIT|CUSTOMS_HOLD|DELIVERED|EXCEPTION");
        preset(m,"TRANSPORT_MODE","Logistics","ROAD|RAIL|AIR|SEA|MULTIMODAL");
        preset(m,"WAREHOUSE_ZONE","Logistics","RECEIVING|AMBIENT|CHILLED|FROZEN|HAZMAT|DISPATCH");
        preset(m,"QUALITY_INSPECTION_STATUS","Manufacturing","PENDING|PASSED|FAILED|REWORK|WAIVED");
        preset(m,"WORK_ORDER_STATUS","Manufacturing","PLANNED|RELEASED|IN_PROGRESS|PAUSED|COMPLETED|CANCELLED");
        preset(m,"COURSE_ENROLLMENT_STATUS","Education","APPLIED|ENROLLED|WAITLISTED|WITHDRAWN|COMPLETED");
        preset(m,"ASSESSMENT_RESULT","Education","PASS|FAIL|INCOMPLETE|ABSENT|EXEMPT");
        return Collections.unmodifiableMap(m);
    }
    private static void add(Map<String,Definition> m,String name,String category,String description,String p1,String p2,String type,Compiler compiler) {
        add(m,name,category,description,p1,p2,type,"",compiler);
    }
    private static void add(Map<String,Definition> m,String name,String category,String description,String p1,String p2,String type,String example,Compiler compiler) {
        var types=type.equals("integer")?List.of("integer","number","string"):type.equals("number")?List.of("number","string"):List.of(type);
        if(m.putIfAbsent(name,new Definition(new Generators.GeneratorSpec(name,category,description,p1,p2,example),types,false,compiler))!=null)throw new IllegalStateException("Duplicate pack entry: "+name);
    }

    private static final String[] USER_AGENTS = {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36 Edg/126.0.0.0",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:127.0) Gecko/20100101 Firefox/127.0",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1",
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36",
            "Mozilla/5.0 (Linux; Android 14; SM-S921B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"};

    private static final String UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ", LOWER = "abcdefghijkmnopqrstuvwxyz", DIGITS = "23456789", SYMBOLS = "!#$%&*+-=?@_";

    static String password(Random r, int length, String style) {
        String pool = switch (style) { case "PIN" -> "0123456789"; case "LETTERS" -> UPPER + LOWER; case "ALNUM" -> UPPER + LOWER + DIGITS; default -> UPPER + LOWER + DIGITS + SYMBOLS; };
        char[] out = new char[length];
        for (int k = 0; k < length; k++) out[k] = pool.charAt(r.nextInt(pool.length()));
        if (style.equals("STRONG")) {
            // One of each class at distinct random positions.
            List<Integer> positions = new ArrayList<>();
            for (int k = 0; k < length; k++) positions.add(k);
            Collections.shuffle(positions, r);
            String[] classes = {UPPER, LOWER, DIGITS, SYMBOLS};
            for (int c = 0; c < classes.length; c++) out[positions.get(c)] = classes[c].charAt(r.nextInt(classes[c].length()));
        }
        return new String(out);
    }

    /** PAN slots that a row number can own: 26^3 letter series x serials 0001-9999. */
    public static final long PAN_UNIQUE_SLOTS = 17_576L * 9_999L;   // 175,742,424

    /**
     * Rewrite a generated PAN so it is unique for its row number and still a valid PAN shape (AAAAA9999A).
     * The row number picks one series/serial slot through a fixed one-to-one shuffle, so two rows never share
     * a PAN, even across partition workers and retries, and no shared "seen" set is needed. The 4th, 5th and
     * 10th letters are kept from the generated value, so the output stays varied. A row-number suffix cannot
     * be used here because the column is only 10 characters and the loader cuts longer values to fit.
     */
    public static String uniquePan(String pan, long row) {
        if (row < 1 || row > PAN_UNIQUE_SLOTS)
            throw new IllegalArgumentException("A unique IN_PAN column can hold at most " + PAN_UNIQUE_SLOTS + " rows; row " + row + " is out of range");
        String base = pan != null && pan.matches("[A-Z]{3}[PCHABGJLFT][A-Z][0-9]{4}[A-Z]") ? pan : "AAAPA0001A";
        // 104,729 is prime and shares no factor with 2^3 * 3^2 * 11 * 13^3 * 101, so this is a bijection on the slots
        long slot = Math.floorMod(104_729L * (row - 1) + 7_919L, PAN_UNIQUE_SLOTS);
        long series = slot / 9_999L, serial = slot % 9_999L + 1;
        String letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        return "" + letters.charAt((int) (series / 676)) + letters.charAt((int) (series / 26 % 26)) + letters.charAt((int) (series % 26))
                + base.charAt(3) + base.charAt(4) + String.format(Locale.ROOT, "%04d", serial) + base.charAt(9);
    }

    public static String nationalId(Random r, String type, boolean spaced) {
        if (Set.of("IN_GSTIN","IN_UPI","IN_MICR","IN_VID","IN_PASSPORT","IN_VOTER_ID","IN_DRIVING_LICENCE").contains(type))
            return IndianIdentifiers.generate(r, type);
        switch (type) {
            case "CA_SIN" -> {
                String body = (1 + r.nextInt(7)) + digits(r, 7);
                String sin = body + luhnDigit(body);
                return spaced ? sin.substring(0, 3) + " " + sin.substring(3, 6) + " " + sin.substring(6) : sin;
            }
            case "IN_PAN" -> {
                String letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
                StringBuilder pan = new StringBuilder();
                for (int k = 0; k < 3; k++) pan.append(letters.charAt(r.nextInt(26)));
                pan.append('P').append(letters.charAt(r.nextInt(26))).append(digits(r, 4)).append(letters.charAt(r.nextInt(26)));
                return pan.toString();
            }
            case "IN_AADHAAR" -> {
                String body = (2 + r.nextInt(8)) + digits(r, 10);
                String aadhaar = body + verhoeffDigit(body);
                return spaced ? aadhaar.substring(0, 4) + " " + aadhaar.substring(4, 8) + " " + aadhaar.substring(8) : aadhaar;
            }
            default -> {
                String first = "ABCEGHJKLMNOPRSTWXYZ", second = "ABCEGHJKLMNPRSTWXYZ";
                String prefix;
                do { prefix = "" + first.charAt(r.nextInt(first.length())) + second.charAt(r.nextInt(second.length())); }
                while (Set.of("BG", "GB", "KN", "NK", "NT", "TN", "ZZ").contains(prefix));
                String number = digits(r, 6);
                char suffix = "ABCD".charAt(r.nextInt(4));
                return spaced ? prefix + " " + number.substring(0, 2) + " " + number.substring(2, 4) + " " + number.substring(4) + " " + suffix
                        : prefix + number + suffix;
            }
        }
    }

    private static final int[] US_AREA_CODES = {201, 202, 206, 212, 213, 214, 303, 305, 312, 404, 415, 469, 512, 513, 602, 617, 646, 702, 713, 718, 773, 786, 818, 917};

    static String phone(Random r, String country, String format) {
        switch (country) {
            case "UK" -> {
                String local = "7700900" + String.format(Locale.ROOT, "%03d", r.nextInt(1000));
                return switch (format) { case "E164" -> "+44" + local; case "DIGITS" -> "0" + local; default -> "0" + local.substring(0, 4) + " " + local.substring(4); };
            }
            case "IN" -> {
                String mobile = (6 + r.nextInt(4)) + digits(r, 9);
                return switch (format) { case "E164" -> "+91" + mobile; case "DIGITS" -> mobile; default -> mobile.substring(0, 5) + " " + mobile.substring(5); };
            }
            default -> {
                int area = US_AREA_CODES[r.nextInt(US_AREA_CODES.length)];
                String line = "01" + String.format(Locale.ROOT, "%02d", r.nextInt(100));
                return switch (format) { case "E164" -> "+1" + area + "555" + line; case "DIGITS" -> area + "555" + line; default -> "(" + area + ") 555-" + line; };
            }
        }
    }

    private static char luhnDigit(String body) {
        int sum = 0;
        for (int k = 0; k < body.length(); k++) {
            int d = body.charAt(body.length() - 1 - k) - '0';
            if (k % 2 == 0) { d *= 2; if (d > 9) d -= 9; }
            sum += d;
        }
        return (char) ('0' + (10 - sum % 10) % 10);
    }

    private static final int[][] VERHOEFF_D = {{0,1,2,3,4,5,6,7,8,9},{1,2,3,4,0,6,7,8,9,5},{2,3,4,0,1,7,8,9,5,6},{3,4,0,1,2,8,9,5,6,7},{4,0,1,2,3,9,5,6,7,8},{5,9,8,7,6,0,4,3,2,1},{6,5,9,8,7,1,0,4,3,2},{7,6,5,9,8,2,1,0,4,3},{8,7,6,5,9,3,2,1,0,4},{9,8,7,6,5,4,3,2,1,0}};
    private static final int[][] VERHOEFF_P = {{0,1,2,3,4,5,6,7,8,9},{1,5,7,6,2,8,3,0,9,4},{5,8,0,3,7,9,6,1,4,2},{8,9,1,6,0,4,3,5,2,7},{9,4,5,3,1,2,6,8,7,0},{4,2,8,6,5,7,3,9,0,1},{2,7,9,3,8,0,6,4,1,5},{7,0,4,6,9,1,3,2,5,8}};
    private static final int[] VERHOEFF_INV = {0,4,3,2,1,5,6,7,8,9};

    static char verhoeffDigit(String body) {
        int c = 0;
        for (int k = 0; k < body.length(); k++) c = VERHOEFF_D[c][VERHOEFF_P[(k + 1) % 8][body.charAt(body.length() - 1 - k) - '0']];
        return (char) ('0' + VERHOEFF_INV[c]);
    }

    /** "15m", "1h", "30s", "1d", "2w" or a bare number of seconds. */
    static long stepSeconds(String raw) {
        String v = raw.trim().toLowerCase(Locale.ROOT).replace(" ", "");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(-?\\d{1,9})([smhdw]?)").matcher(v);
        if (!m.matches()) throw bad("Step must be a whole number followed by s, m, h, d or w, e.g. 15m or 1h");
        long n = Long.parseLong(m.group(1));
        long unit = switch (m.group(2)) { case "m" -> 60; case "h" -> 3600; case "d" -> 86400; case "w" -> 604800; default -> 1; };
        long seconds = Math.multiplyExact(n, unit);
        if (seconds == 0 || Math.abs(seconds) > 3_153_600_000L) throw bad("Step must be non-zero and at most 100 years");
        return seconds;
    }
    private static void preset(Map<String,Definition> m,String name,String category,String values) {
        var spec=new Generators.GeneratorSpec(name,category+" presets","Vocabulary preset (not a business-rule model). Choices: "+values+". Override to match your application; related fields are not automatically coordinated.","override values separated by |","",values.split("\\|")[0]);
        m.put(name,new Definition(spec,List.of("string"),true,(a,b)->pick(a.isBlank()?values:a)));
    }
    private static BiFunction<Long,Random,String> pick(String spec) { String[] values=choices(spec,"A|B|C");return(i,r)->values[r.nextInt(values.length)]; }
    private static String[] choices(String raw,String fallback) { String[] values=(raw.isBlank()?fallback:raw).split("\\|",-1);if(values.length>128)throw bad("At most 128 choices");for(String s:values)if(s.isBlank())throw bad("Choices cannot be empty");return values; }
    private static long index(long row) { if(row<1)throw bad("Row index must be positive");return row-1; }
    private static long whole(String v,long fallback,long min,long max) { try {long n=v.isBlank()?fallback:Long.parseLong(v.trim());if(n<min||n>max)throw bad("Integer must be between "+min+" and "+max);return n;}catch(NumberFormatException e){throw bad("Expected a whole number");} }
    private static double real(String v,double fallback,double min,double max) { try{double n=v.isBlank()?fallback:Double.parseDouble(v.trim());if(!Double.isFinite(n)||n<min||n>max)throw bad("Number must be between "+min+" and "+max);return n;}catch(NumberFormatException e){throw bad("Expected a finite number");} }
    private static BigDecimal decimal(String v,String fallback) {try{BigDecimal d=new BigDecimal(v.isBlank()?fallback:v);if(d.scale()>2||d.abs().compareTo(BigDecimal.valueOf(1_000_000_000))>0)throw bad("Use at most two decimals within +/-1 billion");return d;}catch(NumberFormatException e){throw bad("Expected decimal number");} }
    private static void ordered(double lo,double hi){if(lo>hi)throw bad("Minimum cannot exceed maximum");}
    private static String option(String v,String fallback,String... allowed){String s=v.isBlank()?fallback:v.trim().toUpperCase(Locale.ROOT);if(!List.of(allowed).contains(s))throw bad("Choose "+String.join("|",allowed));return s;}
    private static LocalDate date(String v,String fallback){try{return LocalDate.parse(v.isBlank()?fallback:v);}catch(RuntimeException e){throw bad("Expected ISO date yyyy-MM-dd");}}
    private static Instant instant(String v,String fallback){try{Instant t=Instant.parse(v.isBlank()?fallback:v);if(t.getNano()!=0)throw bad("Use whole seconds");return t;}catch(RuntimeException e){throw bad("Expected ISO instant with whole seconds");}}
    private static String num(double n){if(!Double.isFinite(n))throw bad("Non-finite generated value");return BigDecimal.valueOf(n).setScale(6,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();}
    private static BiFunction<Long,Random,String> randomText(int length,String alphabet){int[] chars=alphabet.codePoints().toArray();return(i,r)->{StringBuilder out=new StringBuilder();for(int j=0;j<length;j++)out.appendCodePoint(chars[r.nextInt(chars.length)]);return out.toString();};}
    private static String digits(Random r,int count){StringBuilder out=new StringBuilder();for(int j=0;j<count;j++)out.append(r.nextInt(10));return out.toString();}
    private static BiFunction<Long,Random,String> checksum(int payload){return(i,r)->mod10(digits(r,payload));}
    private static String mod10(String payload){int sum=0;for(int i=payload.length()-1,weight=3;i>=0;i--,weight=4-weight)sum+=(payload.charAt(i)-'0')*weight;return payload+(10-sum%10)%10;}
    private static String digest(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static double gamma(double shape,Random r){double d=shape-1.0/3,c=1/Math.sqrt(9*d);for(int j=0;j<10000;j++){double x=r.nextGaussian(),v=1+c*x;if(v<=0)continue;v=v*v*v;double u=r.nextDouble();if(u<1-.0331*x*x*x*x||Math.log(u)<.5*x*x+d*(1-v+Math.log(v)))return d*v;}throw bad("Gamma sampler iteration bound exceeded");}
    private static IllegalArgumentException bad(String message){return new IllegalArgumentException(message);}
}
