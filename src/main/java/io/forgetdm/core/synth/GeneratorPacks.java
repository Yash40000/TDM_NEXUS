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
        var types=type.equals("integer")?List.of("integer","number","string"):type.equals("number")?List.of("number","string"):List.of(type);
        if(m.putIfAbsent(name,new Definition(new Generators.GeneratorSpec(name,category,description,p1,p2,""),types,false,compiler))!=null)throw new IllegalStateException("Duplicate pack entry: "+name);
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
