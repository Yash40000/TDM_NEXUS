package io.forgetdm.core.synth;

import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

class GeneratorPacksTest {
    private List<String> sample(String name, String a, String b, long seed, int size) {
        var generator = Generators.of(name,a,b,seed,"test.value");
        Random r = new Random(seed); List<String> out = new ArrayList<>();
        for(long i=1;i<=size;i++) out.add(generator.apply(i,r));
        return out;
    }
    @TestFactory Stream<DynamicTest> everyEntryIsImplementedBoundedAndRepeatable() {
        return GeneratorPacks.specs().stream().map(spec -> DynamicTest.dynamicTest(spec.name(), () -> {
            assertDoesNotThrow(() -> Generators.validateConfiguration(spec.name(),"",""));
            var first = sample(spec.name(),"","",42,100);
            assertEquals(first,sample(spec.name(),"","",42,100));
            assertTrue(first.stream().allMatch(v -> v != null && v.length() <= 1024));
            assertTrue(Generators.catalog().contains(spec.name()));
            assertThrows(IllegalArgumentException.class,()->Generators.of(spec.name(),"X".repeat(513),""));
            if(spec.param2().isEmpty()) assertThrows(IllegalArgumentException.class,()->Generators.of(spec.name(),"","unused"));
        }));
    }
    @Test void namesAreUniqueAndPresetsAreHonestlyLabeled() {
        assertEquals(Generators.catalog().size(),new HashSet<>(Generators.catalog()).size());
        for(var spec:GeneratorPacks.specs()) if(GeneratorPacks.preset(spec.name())) {
            assertTrue(spec.category().endsWith("presets"));
            assertTrue(spec.description().contains("not a business-rule model"));
            assertEquals(List.of("CUSTOM","CUSTOM"),sample(spec.name(),"CUSTOM","",4,2));
        }
    }
    @Test void distributionsRespectSupportAndHavePlausibleMeans() {
        assertEquals(Set.of("0"),new HashSet<>(sample("BINOMIAL","100","0",2,100)));
        assertEquals(Set.of("100"),new HashSet<>(sample("BINOMIAL","100","1",2,100)));
        assertEquals(Set.of("0"),new HashSet<>(sample("POISSON","0","",2,100)));
        assertEquals(Set.of("1"),new HashSet<>(sample("GEOMETRIC","1","",2,100)));
        Map<String,Double> expected=Map.of("BINOMIAL",5d,"POISSON",5d,"EXPONENTIAL",1d,"GEOMETRIC",2d,"TRIANGULAR",50d,"BETA",.5d);
        expected.forEach((name,mean)->{
            var numbers=sample(name,"","",91,10000).stream().mapToDouble(Double::parseDouble).toArray();
            assertEquals(mean,Arrays.stream(numbers).average().orElseThrow(),Math.max(.05,mean*.05),name);
            assertTrue(Arrays.stream(numbers).allMatch(v->Double.isFinite(v)&&v>=0),name);
        });
        assertTrue(sample("BETA","1","100",7,1000).stream().mapToDouble(Double::parseDouble).allMatch(v->v>=0&&v<=1));
    }
    @Test void invalidParametersFailBeforeGenerating() {
        for(String[] c:List.of(new String[]{"BINOMIAL","1001",".5"},new String[]{"POISSON","101",""},new String[]{"EXPONENTIAL","0",""},
            new String[]{"GEOMETRIC","0",""},new String[]{"BETA","NaN","2"},new String[]{"LOG_NORMAL","0","-1"},
            new String[]{"TRIANGULAR","2","1"},new String[]{"BASE64_BYTES","385",""},new String[]{"BASE64_BYTES","10","OTHER"},
            new String[]{"LUHN_NUMBER","4","1234"},new String[]{"LIST_CYCLE","A||B",""},new String[]{"COMBINATION_VALUE","A|B","0"},
            new String[]{"BUSINESS_DATE","2026-09-26","2026-09-27"},new String[]{"LEAP_DAY","2100","2100"},
            new String[]{"UTC_TIMESTAMP","2026-01-01T00:00:00.100Z",""},new String[]{"DATE_SEQUENCE","2026-02-30",""},
            new String[]{"HTTP_TEST_URL","https://real.example/path",""},new String[]{"LOCALE_POSTAL","ZZ",""})) {
            assertThrows(IllegalArgumentException.class,()->Generators.validateConfiguration(c[0],c[1],c[2]),Arrays.toString(c));
            assertThrows(IllegalArgumentException.class,()->Generators.of(c[0],c[1],c[2]),Arrays.toString(c));
        }
    }
    @Test void cartesianStridesEnumerateAllCombinationsBeforeRepeating() {
        var a=sample("COMBINATION_VALUE","A|B","1",2,6);
        var b=sample("COMBINATION_VALUE","X|Y|Z","2",2,6);
        Set<String> combinations=new HashSet<>();for(int i=0;i<6;i++)combinations.add(a.get(i)+b.get(i));
        assertEquals(Set.of("AX","BX","AY","BY","AZ","BZ"),combinations);
        assertEquals(List.of("B","C","A","B"),sample("LIST_CYCLE","A|B|C","1",2,4));
        assertEquals(List.of("9","10","11","19","20","21"),sample("BOUNDARY_INTEGER","10","20",2,6));
        assertEquals(List.of("0.99","1","1.01","1.99","2","2.01"),sample("BOUNDARY_DECIMAL","1","2",2,6));
    }
    @Test void checksumsAreVerifiedIndependently() {
        Map<String,Integer> lengths=Map.of("EAN13",13,"UPC_A",12,"GTIN14",14,"ISBN13_TEST",13);
        lengths.forEach((name,length)->sample(name,"","",81,100).forEach(value->{
            assertTrue(value.matches("[0-9]{"+length+"}"));
            // Walk the entire number from the check digit, weighted 1,3,1,3...
            int sum=0;for(int i=value.length()-1,j=0;i>=0;i--,j++)sum+=(value.charAt(i)-'0')*(j%2==0?1:3);
            assertEquals(0,sum%10,name);
        }));
        for(String value:sample("LUHN_NUMBER","16","42",71,100)) {
            assertTrue(value.startsWith("42"));int sum=0;
            for(int i=value.length()-1,j=0;i>=0;i--,j++){int n=value.charAt(i)-'0';if(j%2==1){n*=2;if(n>9)n-=9;}sum+=n;}
            assertEquals(0,sum%10);
        }
    }
    @Test void timeRulesAreClockIndependentAndCalendarCorrect() {
        assertEquals(List.of("2000-02-28","2000-02-29","2000-03-01"),sample("DATE_SEQUENCE","2000-02-28","1",1,3));
        for(String s:sample("LEAP_DAY","2000","2400",3,100)) {var d=LocalDate.parse(s);assertTrue(d.isLeapYear());assertEquals(29,d.getDayOfMonth());}
        for(String s:sample("MONTH_END","2020","2030",3,100)) {var d=LocalDate.parse(s);assertEquals(d.lengthOfMonth(),d.getDayOfMonth());}
        assertEquals(Set.of("2026-09-25","2026-09-28"),new HashSet<>(sample("BUSINESS_DATE","2026-09-25","2026-09-28",3,100)));
        assertEquals(Set.of("2026-01-01T00:00:00Z"),new HashSet<>(sample("UTC_TIMESTAMP","2026-01-01T00:00:00Z","2026-01-01T00:00:00Z",1,10)));
        sample("DURATION_ISO","0","86400",1,20).forEach(Duration::parse);
    }
    @Test void identifiersAndEncodingsHaveThePromisedShape() {
        sample("UUID_V4","","",4,20).forEach(s->{var id=UUID.fromString(s);assertEquals(4,id.version());assertEquals(2,id.variant());});
        sample("BASE64_BYTES","24","",4,20).forEach(s->assertEquals(24,Base64.getDecoder().decode(s).length));
        sample("BASE64_BYTES","24","URL",4,20).forEach(s->assertEquals(24,Base64.getUrlDecoder().decode(s).length));
        sample("DOCUMENTATION_IPV4","","",4,100).forEach(s->assertTrue(s.startsWith("192.0.2.")||s.startsWith("198.51.100.")||s.startsWith("203.0.113.")));
        sample("DOCUMENTATION_IPV6","","",4,20).forEach(s->assertTrue(s.startsWith("2001:db8:")));
        sample("UNICODE_TEXT","EMOJI","30",4,20).forEach(s->assertEquals(30,s.codePointCount(0,s.length())));
        assertNotEquals(sample("UUID_V4","","",1,5),sample("UUID_V4","","",2,5));
    }
    @Test void localeFixturesStayCoherentAcrossColumnSeedsAndExposeTheirSmallScope() {
        for(String country:CountryGeneratorPack.supported().split("\\|")) {
            for(String field:CountryGeneratorPack.FIELDS) {
                String name="LOCALE_"+field;
                assertEquals(sample(name,country,"1",1,5),sample(name,country,"1",99,5));
                assertEquals(sample(name,country,"",1,5).subList(1,5),sample(name,country,"1",99,4));
            }
            sample("LOCALE_TIMEZONE",country,"",1,2).forEach(ZoneId::of);
            sample("LOCALE_CURRENCY",country,"",1,2).forEach(Currency::getInstance);
        }
        assertEquals(List.of("Mumbai","Bengaluru"),sample("LOCALE_CITY","IN","",1,2));
        assertEquals(List.of("MH","KA"),sample("LOCALE_REGION","IN","",99,2));
        assertEquals(List.of("400001","560001"),sample("LOCALE_POSTAL","IN","",71,2));
        assertEquals(List.of("",""),sample("LOCALE_POSTAL","QA","",71,2));
    }
}
