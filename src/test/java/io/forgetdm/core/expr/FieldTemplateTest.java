package io.forgetdm.core.expr;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FieldTemplateTest {

    private static final Map<String, String> ROW = Map.of(
            "first_name", "maya", "last_name", "PATEL", "full_name", "Maya Anne Patel",
            "card", "4111-1111-1111-1234", "street", "42 Cedar Ave", "city", "Austin", "state", "TX", "zip", "78701",
            "dob", "1990-06-15", "blank", "");

    private static String render(String template) { return FieldTemplate.compile(template).render(ROW::get); }

    @Test
    void literalTextAndFieldsConcatenate() {
        assertEquals("Maya PATEL", render("${first_name | title} ${last_name}"));
        assertEquals("42 Cedar Ave, Austin, TX 78701", render("${street}, ${city}, ${state} ${zip}"));
        assertEquals("cost $5 for maya", render("cost $$5 for ${first_name}"));
    }

    @Test
    void stringFunctions() {
        assertEquals("M", render("${first_name | left(1) | upper}"));
        assertEquals("1234", render("${card | right(4)}"));
        assertEquals("1111", render("${card | substr(6, 4)}"));
        assertEquals("4111111111111234", render("${card | digits}"));
        assertEquals("****-****-****-1234", render("${card | mask(4)}"));
        assertEquals("XXXX-XXXX-XXXX-1234", render("${card | mask(4, 'X')}"));
        assertEquals("000078701", render("${zip | pad(9)}"));
        assertEquals("TX__", render("${state | padright(4, '_')}"));
        assertEquals("42 Cedar Avenue", render("${street | replace('Ave', 'Avenue')}"));
        assertEquals("Maya|Patel|Anne", render("${full_name | first}|${full_name | last}|${full_name | rest | first}"));
        assertEquals("maya.anne.patel", render("${full_name | slug}"));
        assertEquals("n/a", render("${blank | default('n/a')}"));
        assertEquals("15/06/1990", render("${dob | date('dd/MM/yyyy')}"));
        assertEquals(String.valueOf(java.time.Period.between(LocalDate.of(1990, 6, 15), LocalDate.now()).getYears()), render("${dob | age}"));
    }

    @Test
    void legacyModifiersStillWork() {
        assertEquals("maya.patel", render("${first_name:lower}.${last_name:lower}"));
        assertEquals("Maya", render("${full_name:first}"));
        assertEquals("MAYA", render("${first_name:lower | upper}"));
    }

    @Test
    void fieldsAreReportedAndSpecialsKeptWhole() {
        assertEquals(List.of("first_name", "last_name", "domain", "rand:a|b"),
                List.copyOf(FieldTemplate.compile("${first_name}.${last_name}@${domain} ${rand:a|b}").fields()));
    }

    @Test
    void mistakesExplainThemselves() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> FieldTemplate.compile("${first_name | lft(1)}"))
                .getMessage().contains("Unknown function 'lft'"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> FieldTemplate.compile("${first_name | left}"))
                .getMessage().contains("left on ${first_name} takes 1 argument"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> FieldTemplate.compile("${first_name | left('x')}"))
                .getMessage().contains("needs a whole number"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> FieldTemplate.compile("${first_name"))
                .getMessage().contains("Missing }"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> FieldTemplate.compile("${dob | date('qqqq-ZZZZZZ-bad')}"))
                .getMessage().contains("date"));
        assertThrows(IllegalArgumentException.class, () -> FieldTemplate.compile("${ }"));
        assertThrows(IllegalArgumentException.class, () -> FieldTemplate.compile("x".repeat(FieldTemplate.MAX_TEMPLATE_LENGTH + 1)));
    }

    @Test
    void missingFieldsRenderEmptyUnlessTheResolverObjects() {
        assertEquals("[]", render("[${nope}]"));
        assertThrows(FieldTemplate.MissingFieldException.class, () -> FieldTemplate.compile("${nope}")
                .render(name -> { throw new FieldTemplate.MissingFieldException("no " + name); }));
    }
}
