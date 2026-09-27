package io.forgetdm.core.util;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Value evidence for person-name columns whose names give nothing away (NM1, PARTY_TXT, COL_07).
 * <p>
 * A small list of common given names and surnames (US, UK, Hispanic, Indian, European, East Asian)
 * is enough to tell a column of people's names from a column of codes, cities or product names when
 * it is combined with a shape check: every value must look like a name (letters, apostrophes,
 * hyphens, periods, 1-4 words) and a minimum share must hit the list. The list will never cover a
 * real population, so this signal is weaker than a column name and never overrides one.
 */
public final class PersonNames {
    private PersonNames() {}

    private static final Pattern NAME_SHAPE = Pattern.compile("^[\\p{L}][\\p{L}'’.-]*(\\s+[\\p{L}][\\p{L}'’.-]*){0,3}$");
    private static final Set<String> HONORIFICS = Set.of("mr", "mrs", "ms", "miss", "dr", "prof", "sir", "shri", "smt", "kumari");

    public static final Set<String> GIVEN = words("""
            james john robert michael william david richard joseph thomas charles christopher daniel matthew anthony
            mark donald steven paul andrew joshua kenneth kevin brian george timothy ronald edward jason jeffrey ryan
            jacob gary nicholas eric jonathan stephen larry justin scott brandon benjamin samuel gregory alexander
            frank patrick raymond jack dennis jerry tyler aaron jose adam nathan henry douglas zachary peter kyle
            walter ethan jeremy harold keith christian roger noah gerald carl terry sean austin arthur lawrence
            jesse dylan bryan joe jordan billy bruce albert willie gabriel logan alan juan wayne roy ralph randy
            eugene vincent russell elijah louis bobby philip johnny mary patricia jennifer linda elizabeth barbara
            susan jessica sarah karen lisa nancy betty margaret sandra ashley kimberly emily donna michelle carol
            amanda dorothy melissa deborah stephanie rebecca sharon laura cynthia kathleen amy angela shirley anna
            brenda pamela emma nicole helen samantha katherine christine debra rachel carolyn janet catherine maria
            heather diane ruth julie olivia joyce virginia victoria kelly lauren christina joan evelyn judith megan
            andrea cheryl hannah jacqueline martha gloria teresa ann sara madison frances kathryn janice jean abigail
            alice judy sophia grace denise amber doris marilyn danielle beverly isabella theresa diana natalie
            brittany charlotte marie kayla alexis lori oliver harry jacob charlie thomas oscar leo freddie archie
            amelia isla ava mia poppy ella lily sophie
            rahul amit rajesh suresh ramesh mahesh vijay sanjay anil sunil ajay arun ashok deepak manoj vinod
            ravi kiran prakash rakesh mukesh dinesh naresh sachin rohit vikas vivek nitin gaurav pankaj sandeep
            sunita anita priya pooja neha kavita rekha geeta meena seema shweta divya deepa lakshmi asha usha
            jyoti swati preeti nisha anjali sneha yash yashpal arjun aditya karan rohan aarav vihaan ishaan
            ananya diya aadhya saanvi kriti shreya riya tanvi harish girish venkat srinivas krishna ganesh
            murali balaji karthik prasad ravindra mohan gopal hari shankar siva subramanian lalitha padma
            mohammed muhammad ahmed ali omar hassan hussein fatima aisha zainab ibrahim yusuf khalid
            carlos luis miguel jorge pedro antonio francisco manuel javier alejandro diego fernando ricardo
            rafael sergio eduardo roberto andres ana carmen rosa lucia sofia isabel elena laura paula marta
            hans peter klaus jurgen wolfgang stefan andreas markus thomas anna ursula petra sabine monika
            pierre jean michel philippe alain nicolas francois marie sophie camille chloe giovanni marco luca
            giuseppe francesco alessandro matteo chiara giulia francesca wei li ming jing hui yan lei jun
            hiroshi takashi kenji yuki haruto sakura yuto aoi minjun seoyeon jiwoo
            """);

    public static final Set<String> FAMILY = words("""
            smith johnson williams brown jones garcia miller davis rodriguez martinez hernandez lopez gonzalez
            wilson anderson thomas taylor moore jackson martin lee perez thompson white harris sanchez clark
            ramirez lewis robinson walker young allen king wright scott torres nguyen hill flores green adams
            nelson baker hall rivera campbell mitchell carter roberts gomez phillips evans turner diaz parker
            cruz edwards collins reyes stewart morris morales murphy cook rogers gutierrez ortiz morgan cooper
            peterson bailey reed kelly howard ramos kim cox ward richardson watson brooks chavez wood james
            bennett gray mendoza ruiz hughes price alvarez castillo sanders patel myers long ross foster jimenez
            powell jenkins perry russell sullivan bell coleman butler henderson barnes fisher vasquez simmons
            graham marshall owens harrison gibson wallace hamilton murray ford
            sharma verma gupta singh kumar yadav mishra pandey shukla tiwari joshi mehta shah desai jain agarwal
            agrawal bansal goel mittal saxena srivastava chauhan rathore solanki chaudhary choudhary reddy rao
            naidu nair menon pillai iyer iyengar krishnan subramaniam raman natarajan banerjee chatterjee
            mukherjee das bose ghosh sen dutta roy sinha thakur malhotra kapoor khanna chopra bhatia sethi
            arora kaur gill sandhu dhillon grewal bhatt trivedi dave parikh modi kulkarni deshpande patil
            pawar jadhav shinde more gaikwad khan ahmed hussain qureshi siddiqui ansari sheikh
            muller schmidt schneider fischer weber meyer wagner becker schulz hoffmann koch richter klein wolf
            dubois durand leroy moreau laurent lefebvre rossi russo ferrari esposito bianchi romano colombo
            ricci marino greco wang zhang liu chen yang huang zhao zhou wu xu sun ma zhu hu guo lin
            tanaka suzuki takahashi watanabe ito yamamoto nakamura kobayashi park choi jung kang cho yoon
            oconnor obrien murphy kelly walsh byrne ryan doyle mcdonald macdonald campbell stewart
            """);

    private static Set<String> words(String block) {
        Set<String> out = new HashSet<>();
        for (String w : block.trim().split("\\s+")) if (!w.isBlank()) out.add(w.toLowerCase(Locale.ROOT));
        return Collections.unmodifiableSet(out);
    }

    /** Letters-only words, 1-4 of them, with optional honorific. Rejects digits, @, and long text. */
    public static boolean looksLikeNameShape(String value) {
        if (value == null) return false;
        String v = value.trim();
        if (v.length() < 2 || v.length() > 60) return false;
        return NAME_SHAPE.matcher(v).matches();
    }

    /** Lower-cased words of a value, honorifics and initials removed. */
    public static List<String> nameWords(String value) {
        List<String> out = new ArrayList<>();
        if (value == null) return out;
        for (String raw : value.trim().split("[\\s,]+")) {
            String w = raw.toLowerCase(Locale.ROOT).replaceAll("[.'’-]", "");
            if (w.length() < 2 || HONORIFICS.contains(w)) continue;
            out.add(w);
        }
        return out;
    }

    public static boolean isGiven(String word) { return word != null && GIVEN.contains(word.toLowerCase(Locale.ROOT)); }
    public static boolean isFamily(String word) { return word != null && FAMILY.contains(word.toLowerCase(Locale.ROOT)); }
}
