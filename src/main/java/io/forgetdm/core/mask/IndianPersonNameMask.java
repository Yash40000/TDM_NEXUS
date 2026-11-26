package io.forgetdm.core.mask;

import io.forgetdm.core.util.Determinism;
import java.util.*;

/** Reviewed paired test spellings, not transliteration of arbitrary source identities. */
final class IndianPersonNameMask {
    private IndianPersonNameMask() { }
    private static final String[][] FIRST = {
        {"Asha","आशा"},{"Anand","आनंद"},{"Arjun","अर्जुन"},{"Anita","अनीता"},
        {"Kiran","किरण"},{"Kavita","कविता"},{"Deepak","दीपक"},{"Divya","दिव्या"},
        {"Ravi","रवि"},{"Riya","रिया"},{"Neha","नेहा"},{"Nitin","नितिन"},
        {"Mohan","मोहन"},{"Meena","मीना"},{"Priya","प्रिया"},{"Pooja","पूजा"},
        {"Rahul","राहुल"},{"Rohit","रोहित"},{"Suman","सुमन"},{"Sunita","सुनीता"},
        {"Vijay","विजय"},{"Vidya","विद्या"},{"Ajay","अजय"},{"Amit","अमित"},
        {"Alok","आलोक"},{"Anil","अनिल"},{"Geeta","गीता"},{"Jaya","जया"},
        {"Lata","लता"},{"Manoj","मनोज"},{"Nisha","निशा"},{"Pankaj","पंकज"},
        {"Rekha","रेखा"},{"Sanjay","संजय"},{"Seema","सीमा"},{"Varun","वरुण"}
    };
    private static final String[][] LAST = {
        {"Sharma","शर्मा"},{"Verma","वर्मा"},{"Gupta","गुप्ता"},{"Singh","सिंह"},
        {"Mishra","मिश्रा"},{"Tiwari","तिवारी"},{"Yadav","यादव"},{"Joshi","जोशी"},
        {"Pandey","पांडेय"},{"Saxena","सक्सेना"},{"Agarwal","अग्रवाल"},{"Chauhan","चौहान"},
        {"Mehta","मेहता"},{"Jain","जैन"},{"Bansal","बंसल"},{"Sinha","सिन्हा"},
        {"Kapoor","कपूर"},{"Malhotra","मल्होत्रा"},{"Khanna","खन्ना"},{"Sethi","सेठी"},
        {"Rao","राव"},{"Patel","पटेल"},{"Desai","देसाई"},{"Shah","शाह"}
    };
    record Options(boolean hindi, String key, String group) { }
    static boolean configured(String option) {
        return option != null && option.toUpperCase(Locale.ROOT).startsWith("PERSON_IN_");
    }
    static Options options(String raw) {
        String[] tokens = raw.split(";", -1);
        String mode = tokens[0].trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PERSON_IN_HI","PERSON_IN_LATIN").contains(mode)) throw new IllegalArgumentException("Choose PERSON_IN_HI or PERSON_IN_LATIN");
        Map<String,String> values = new HashMap<>();
        for (int i=1;i<tokens.length;i++) {
            String[] pair=tokens[i].trim().split("=",2);
            if (pair.length!=2 || pair[1].isBlank()) throw new IllegalArgumentException("Person name options require KEY=column; optional GROUP=name");
            String name=pair[0].trim().toUpperCase(Locale.ROOT);
            if (!Set.of("KEY","GROUP").contains(name) || values.putIfAbsent(name,pair[1].trim())!=null)
                throw new IllegalArgumentException("Unknown or duplicate person name option");
        }
        String key=values.get("KEY");
        if (key==null || !key.matches("[A-Za-z_][A-Za-z0-9_$#.]{0,127}")) throw new IllegalArgumentException("Paired names require KEY=<shared person identity column>");
        return new Options(mode.equals("PERSON_IN_HI"),key,values.getOrDefault("GROUP","person"));
    }
    static String part(String secret, String salt, String raw, MaskContext ctx, String part) {
        Options options=options(raw);
        String key=ctx==null?null:ctx.original(options.key());
        if (key==null || key.isBlank()) throw new IllegalArgumentException("Shared person identity is missing or blank");
        String[][] names=part.equals("last")?LAST:FIRST;
        int index=Determinism.pick(secret,"person.in.v1|"+salt+"|"+options.group()+"|"+part,key.trim(),names.length);
        return names[index][options.hindi()?1:0];
    }
}
