package io.forgetdm.guidewire;

import io.forgetdm.common.ApiException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Fictional application transactions. Amounts are illustrative, never a carrier rating rule. */
public final class InsuranceLifecycleEngine {
    private static final LocalDate TERM_START = LocalDate.of(2026, 1, 1);
    private static final BigDecimal ANNUAL_POWER_UNIT_FEE = new BigDecimal("360.00");
    private static final Map<String, Scenario> SCENARIOS = catalog();

    private InsuranceLifecycleEngine() {}

    public enum Operation { UPLOAD, ADD, REMOVE, CANCEL, REINSTATE, RENEW, RENEW_ADJUST, REWRITE }

    public record Scenario(String code, String sequence, String family, String transactionType,
                           String title, String validation, String prerequisite, Operation operation,
                           int startingUnits, int unitChange, int effectiveDay, int processedDay) {}
    public record Vehicle(String id, String vin, String type, boolean eligible) {}
    public record Policy(String number, String predecessor, String status, String pattern,
                         String termStart, String termEnd, List<Vehicle> vehicles, BigDecimal feeBalance) {}
    public record LedgerEntry(String id, String policyNumber, String transaction, String effectiveDate,
                              String processedDate, String attributedTerm, BigDecimal amount, String explanation) {}
    public record Invoice(String id, String kind, String dueDate, BigDecimal amount,
                          int installment, int installmentCount) {}
    public record Check(String label, boolean passed, String evidence) {}
    public record Run(String id, String scenarioCode, String parentRunId, String status, String createdAt, String executedAt,
                      Policy before, Policy after, List<LedgerEntry> ledger, List<Invoice> invoices,
                      List<Check> checks) {}

    private static final Map<String, List<String>> FOLLOW_UPS = Map.ofEntries(
            Map.entry("1", List.of("2", "3")), Map.entry("2", List.of("3")),
            Map.entry("13", List.of("14A")),
            Map.entry("16", List.of("17")), Map.entry("17", List.of("18")),
            Map.entry("19", List.of("20")),
            Map.entry("21", List.of("22")), Map.entry("22", List.of("23")), Map.entry("23", List.of("24")),
            Map.entry("25", List.of("29")), Map.entry("26", List.of("27")),
            Map.entry("27", List.of("28")), Map.entry("28", List.of("29")),
            Map.entry("31", List.of("32")));

    public static List<Scenario> scenarios() { return List.copyOf(SCENARIOS.values()); }
    public static Scenario scenario(String code) {
        Scenario found = SCENARIOS.get(code);
        if (found == null) throw ApiException.notFound("Lifecycle scenario not found");
        return found;
    }
    public static BigDecimal annualPowerUnitFee() { return ANNUAL_POWER_UNIT_FEE; }
    public static List<String> followUps(String code) { return FOLLOW_UPS.getOrDefault(code, List.of()); }

    public static Run prepare(String code) {
        Scenario scenario = scenario(code);
        String id = UUID.randomUUID().toString();
        String suffix = id.substring(0, 8).toUpperCase();
        String policyNumber = "NLI-" + scenario.sequence().replaceAll("[^0-9A-Z]", "") + "-" + suffix;
        LocalDate start = scenario.operation() == Operation.RENEW_ADJUST ? TERM_START.plusYears(1) : TERM_START;
        LocalDate end = start.plusYears(1);
        List<Vehicle> vehicles = vehicles(suffix, scenario.startingUnits());
        List<LedgerEntry> ledger = new ArrayList<>();
        BigDecimal balance = ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(vehicles.size()));
        if (scenario.operation() == Operation.UPLOAD) balance = BigDecimal.ZERO.setScale(2);
        else ledger.add(new LedgerEntry("BASE", policyNumber, "PREPARED_POLICY", start.toString(),
                start.toString(), termLabel(start), balance, "Existing fictional term charge"));
        if (scenario.code().equals("9") || scenario.code().equals("14B")) {
            // One of the prepared units was added by a later transaction. The selected change is
            // subsequently inserted before that transaction in effective-date order.
            BigDecimal baseCharge = ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(vehicles.size() - 1));
            ledger.set(0, new LedgerEntry("BASE", policyNumber, "PREPARED_POLICY", start.toString(),
                    start.toString(), termLabel(start), baseCharge, "Original units before the later endorsement"));
            LocalDate laterDate = scenario.code().equals("9") ? TERM_START.plusDays(180) : TERM_START.plusDays(395);
            BigDecimal laterCharge = prorated(1, start, end, laterDate);
            ledger.add(new LedgerEntry("PREREQUISITE-LATER", policyNumber, "LATER_ENDORSEMENT",
                    laterDate.toString(), laterDate.toString(), termLabel(start), laterCharge,
                    "Previously posted later vehicle addition"));
            balance = baseCharge.add(laterCharge);
        }
        if (scenario.code().equals("14A")) {
            BigDecimal priorCharge = ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(vehicles.size()));
            ledger.add(0, new LedgerEntry("PRIOR-TERM", policyNumber, "PRIOR_TERM_CHARGE",
                    TERM_START.toString(), TERM_START.toString(), termLabel(TERM_START), priorCharge,
                    "Prior term remains available for backdated adjustment"));
            balance = balance.add(priorCharge);
        }

        String status = scenario.operation() == Operation.UPLOAD ? "DRAFT" : "ACTIVE";
        String predecessor = null;
        String pattern = scenario.code().equals("32") || scenario.code().equals("31")
                || scenario.code().equals("29") ? "NEW_PATTERN" : "STANDARD";
        if (scenario.operation() == Operation.REINSTATE || scenario.operation() == Operation.REWRITE
                || scenario.code().equals("18")) {
            int cancellationDay = scenario.code().equals("23") ? 0 : scenario.code().equals("20") ? 90 : 183;
            LocalDate cancellationDate = TERM_START.plusDays(cancellationDay);
            BigDecimal credit = prorated(vehicles.size(), TERM_START, TERM_START.plusYears(1), cancellationDate).negate();
            ledger.add(new LedgerEntry("PREREQUISITE-CANCEL", policyNumber, "CANCELLATION",
                    cancellationDate.toString(), cancellationDate.toString(), termLabel(TERM_START), credit,
                    "Fictional prerequisite cancellation"));
            balance = balance.add(credit);
            status = "CANCELLED";
            if (scenario.code().equals("18")) {
                BigDecimal restored = credit.negate();
                ledger.add(new LedgerEntry("PREREQUISITE-REINSTATE", policyNumber, "REINSTATEMENT",
                        cancellationDate.toString(), cancellationDate.plusDays(1).toString(),
                        termLabel(TERM_START), restored, "Fictional prerequisite reinstatement"));
                balance = balance.add(restored);
                status = "ACTIVE";
            }
        }
        if (scenario.code().equals("29")) predecessor = "NLI-PRIOR-" + suffix;
        if (scenario.code().equals("29")) {
            BigDecimal oldCharge = ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(vehicles.size()));
            BigDecimal oldCredit = prorated(vehicles.size(), TERM_START, TERM_START.plusYears(1),
                    TERM_START.plusDays(183)).negate();
            ledger.add(0, new LedgerEntry("PRIOR-CANCEL", predecessor, "CANCELLATION",
                    TERM_START.plusDays(183).toString(), TERM_START.plusDays(183).toString(),
                    termLabel(TERM_START), oldCredit, "Predecessor cancelled before rewrite"));
            ledger.add(0, new LedgerEntry("PRIOR-BASE", predecessor, "PREPARED_POLICY",
                    TERM_START.toString(), TERM_START.toString(), termLabel(TERM_START), oldCharge,
                    "Predecessor term charge"));
            balance = balance.add(oldCharge).add(oldCredit);
        }
        Policy before = new Policy(policyNumber, predecessor, status, pattern,
                start.toString(), end.toString(), List.copyOf(vehicles), balance.setScale(2));
        return new Run(id, code, null, "PREPARED", java.time.Instant.now().toString(), null,
                before, null, List.copyOf(ledger), List.of(), List.of());
    }

    public static Run continueFrom(Run prior, String code) {
        scenario(code);
        if (!"COMPLETED".equals(prior.status()) || prior.after() == null)
            throw ApiException.conflict("Execute and validate the previous fictional transaction first");
        if (!followUps(prior.scenarioCode()).contains(code))
            throw ApiException.conflict("This lifecycle step is not a supported continuation of the selected scenario");
        String state = prior.after().status();
        Operation operation = scenario(code).operation();
        if ((operation == Operation.REINSTATE || operation == Operation.REWRITE) && !"CANCELLED".equals(state))
            throw ApiException.conflict("Reinstatement or rewrite requires a cancelled predecessor");
        if (operation != Operation.REINSTATE && operation != Operation.REWRITE && !"ACTIVE".equals(state))
            throw ApiException.conflict("This change requires an active policy");
        return new Run(UUID.randomUUID().toString(), code, prior.id(), "PREPARED",
                java.time.Instant.now().toString(), null, prior.after(), null,
                prior.ledger(), List.of(), List.of());
    }

    public static Run execute(Run prepared) {
        if (!"PREPARED".equals(prepared.status())) return prepared;
        Scenario scenario = scenario(prepared.scenarioCode());
        Policy before = prepared.before();
        LocalDate start = LocalDate.parse(before.termStart());
        LocalDate end = LocalDate.parse(before.termEnd());
        LocalDate effective = TERM_START.plusDays(scenario.effectiveDay());
        LocalDate processed = TERM_START.plusDays(scenario.processedDay());
        List<Vehicle> afterVehicles = new ArrayList<>(before.vehicles());
        String status = before.status();
        String number = before.number();
        String predecessor = before.predecessor();
        String pattern = before.pattern();
        BigDecimal adjustment;
        LocalDate attributedStart = start;
        String explanation;

        switch (scenario.operation()) {
            case UPLOAD -> {
                afterVehicles.addAll(vehicles(prepared.id().substring(0, 8).toUpperCase(), scenario.unitChange()));
                adjustment = ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(scenario.unitChange()));
                status = "ACTIVE";
                explanation = "Eligible power units create full-term charges";
            }
            case ADD -> {
                int oldCount = afterVehicles.size();
                afterVehicles.addAll(vehicles(prepared.id().substring(0, 8).toUpperCase(),
                        oldCount, scenario.unitChange()));
                adjustment = prorated(scenario.unitChange(), start, end, effective);
                if (scenario.code().equals("9")) {
                    BigDecimal replayed = ANNUAL_POWER_UNIT_FEE
                            .add(prorated(1, start, end, effective))
                            .add(prorated(1, start, end, TERM_START.plusDays(180)));
                    adjustment = replayed.subtract(before.feeBalance());
                    explanation = "Replayed the day-90 addition before the already-posted day-180 endorsement; posted only the net difference";
                } else explanation = processed.isAfter(effective)
                        ? "Backdated addition attributed to its effective term"
                        : "Power-unit charge for remaining term days";
            }
            case REMOVE -> {
                if (scenario.unitChange() > afterVehicles.size())
                    throw ApiException.conflict("The fictional policy has too few power units for this change");
                for (int i = 0; i < scenario.unitChange(); i++) afterVehicles.remove(afterVehicles.size() - 1);
                adjustment = prorated(scenario.unitChange(), start, end, effective).negate();
                explanation = "Power-unit credit for remaining term days";
            }
            case CANCEL -> {
                adjustment = prorated(afterVehicles.size(), start, end, effective).negate();
                status = "CANCELLED";
                explanation = scenario.effectiveDay() == 0 ? "Flat cancellation reverses full-term unit charges"
                        : "Cancellation credits unearned illustrative unit charges";
            }
            case REINSTATE -> {
                adjustment = prorated(afterVehicles.size(), TERM_START, TERM_START.plusYears(1), effective);
                status = "ACTIVE";
                explanation = "Reinstatement restores the prior cancellation credit";
            }
            case RENEW -> {
                attributedStart = end;
                effective = end;
                processed = end;
                start = end;
                end = start.plusYears(1);
                adjustment = ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(afterVehicles.size()));
                explanation = "New-term charge spread across twelve fictional installments";
            }
            case RENEW_ADJUST -> {
                if (effective.isBefore(start)) attributedStart = start.minusYears(1);
                adjustment = prorated(1, attributedStart, attributedStart.plusYears(1), effective);
                explanation = effective.isBefore(start)
                        ? "Backdated adjustment attributed to the prior term; renewed-term vehicles remain unchanged"
                        : "Out-of-sequence adjustment attributed to the renewed term";
                if (!effective.isBefore(start)) afterVehicles.addAll(vehicles(
                        prepared.id().substring(0, 8).toUpperCase(), afterVehicles.size(), 1));
            }
            case REWRITE -> {
                predecessor = number;
                number = "NLI-RW-" + prepared.id().substring(0, 8).toUpperCase();
                start = effective;
                end = start.plusYears(1);
                attributedStart = start;
                adjustment = ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(afterVehicles.size()));
                status = "ACTIVE";
                pattern = "NEW_PATTERN";
                explanation = "New policy number links to the cancelled predecessor; one new-term charge";
            }
            default -> throw new IllegalStateException("Unhandled fictional transaction");
        }
        adjustment = adjustment.setScale(2, RoundingMode.HALF_UP);
        Policy after = new Policy(number, predecessor, status, pattern, start.toString(), end.toString(),
                List.copyOf(afterVehicles), before.feeBalance().add(adjustment).setScale(2));
        List<LedgerEntry> ledger = new ArrayList<>(prepared.ledger());
        ledger.add(new LedgerEntry("TX-" + prepared.id().substring(0, 8), number,
                scenario.transactionType(), effective.toString(), processed.toString(),
                termLabel(attributedStart), adjustment, explanation));
        List<Invoice> invoices = invoices(prepared.id(), adjustment, processed, scenario.operation() == Operation.RENEW);
        List<Check> checks = validate(scenario, before, after, ledger.get(ledger.size() - 1), invoices);
        boolean passed = checks.stream().allMatch(Check::passed);
        return new Run(prepared.id(), prepared.scenarioCode(), prepared.parentRunId(),
                passed ? "COMPLETED" : "FAILED",
                prepared.createdAt(), java.time.Instant.now().toString(), before, after,
                List.copyOf(ledger), invoices, checks);
    }

    private static List<Check> validate(Scenario scenario, Policy before, Policy after,
                                        LedgerEntry entry, List<Invoice> invoices) {
        int expectedUnits = switch (scenario.operation()) {
            case UPLOAD, ADD -> before.vehicles().size() + scenario.unitChange();
            case REMOVE -> before.vehicles().size() - scenario.unitChange();
            case RENEW_ADJUST -> before.vehicles().size() + (scenario.effectiveDay() < 365 ? 0 : 1);
            default -> before.vehicles().size();
        };
        BigDecimal expectedAmount = switch (scenario.operation()) {
            case UPLOAD -> ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(scenario.unitChange()));
            case ADD -> prorated(scenario.unitChange(), LocalDate.parse(before.termStart()),
                    LocalDate.parse(before.termEnd()), TERM_START.plusDays(scenario.effectiveDay()));
            case REMOVE -> prorated(scenario.unitChange(), LocalDate.parse(before.termStart()),
                    LocalDate.parse(before.termEnd()), TERM_START.plusDays(scenario.effectiveDay())).negate();
            case CANCEL -> prorated(before.vehicles().size(), LocalDate.parse(before.termStart()),
                    LocalDate.parse(before.termEnd()), TERM_START.plusDays(scenario.effectiveDay())).negate();
            case REINSTATE -> prorated(before.vehicles().size(), TERM_START, TERM_START.plusYears(1),
                    TERM_START.plusDays(scenario.effectiveDay()));
            case RENEW, REWRITE -> ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(before.vehicles().size()));
            case RENEW_ADJUST -> {
                LocalDate term = scenario.effectiveDay() < 365 ? TERM_START : TERM_START.plusYears(1);
                yield prorated(1, term, term.plusYears(1), TERM_START.plusDays(scenario.effectiveDay()));
            }
        };
        BigDecimal invoiceTotal = invoices.stream().map(Invoice::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<Check> checks = new ArrayList<>();
        checks.add(new Check("Power-unit count", after.vehicles().size() == expectedUnits,
                before.vehicles().size() + " → " + after.vehicles().size() + "; expected " + expectedUnits));
        checks.add(new Check("Illustrative fee adjustment", expectedAmount.compareTo(entry.amount()) == 0,
                entry.amount() + " posted against " + entry.attributedTerm()));
        checks.add(new Check("Invoice or credit reconciles", invoiceTotal.compareTo(entry.amount()) == 0,
                invoices.size() + " document(s); total " + invoiceTotal));
        checks.add(new Check("Unique vehicle identities", after.vehicles().stream().map(Vehicle::id).distinct().count()
                == after.vehicles().size(), "No power unit is duplicated"));
        boolean stateCorrect = switch (scenario.operation()) {
            case CANCEL -> "CANCELLED".equals(after.status());
            default -> "ACTIVE".equals(after.status());
        };
        checks.add(new Check("Policy state", stateCorrect, before.status() + " → " + after.status()));
        if (scenario.operation() == Operation.REWRITE)
            checks.add(new Check("Rewrite lineage and pattern", !Objects.equals(before.number(), after.number())
                    && Objects.equals(before.number(), after.predecessor())
                    && "NEW_PATTERN".equals(after.pattern()), before.number() + " → " + after.number()));
        if (scenario.operation() == Operation.RENEW)
            checks.add(new Check("Renewal term and amortization", invoices.size() == 12
                    && Objects.equals(before.termEnd(), after.termStart()),
                    after.termStart() + " · " + invoices.size() + " installments"));
        if (scenario.operation() == Operation.RENEW_ADJUST)
            checks.add(new Check("Effective-term attribution", Objects.equals(entry.attributedTerm(),
                    scenario.effectiveDay() < 365 ? "2026 term" : "2027 term"), entry.attributedTerm()));
        if (scenario.code().startsWith("33")) checks.add(new Check("Late-term invoice window",
                scenario.code().equals("33A") ? scenario.effectiveDay() == 335 : scenario.effectiveDay() == 355,
                ChronoUnit.DAYS.between(TERM_START.plusDays(scenario.effectiveDay()), TERM_START.plusYears(1))
                        + " days left in term"));
        return List.copyOf(checks);
    }

    private static List<Invoice> invoices(String id, BigDecimal amount, LocalDate processed, boolean installments) {
        if (!installments) return List.of(new Invoice("INV-" + id.substring(0, 8),
                amount.signum() < 0 ? "CREDIT" : "INVOICE", processed.plusDays(14).toString(), amount, 1, 1));
        List<Invoice> rows = new ArrayList<>();
        BigDecimal monthly = amount.divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP);
        BigDecimal remaining = amount;
        for (int n = 1; n <= 12; n++) {
            BigDecimal installment = n == 12 ? remaining : monthly;
            rows.add(new Invoice("INV-" + id.substring(0, 8) + "-" + n, "INSTALLMENT",
                    processed.plusMonths(n - 1).toString(), installment, n, 12));
            remaining = remaining.subtract(installment);
        }
        return List.copyOf(rows);
    }

    private static BigDecimal prorated(int units, LocalDate start, LocalDate end, LocalDate effective) {
        long termDays = ChronoUnit.DAYS.between(start, end);
        long remaining = Math.max(0, Math.min(termDays, ChronoUnit.DAYS.between(effective, end)));
        return ANNUAL_POWER_UNIT_FEE.multiply(BigDecimal.valueOf(units))
                .multiply(BigDecimal.valueOf(remaining))
                .divide(BigDecimal.valueOf(termDays), 2, RoundingMode.HALF_UP);
    }

    private static List<Vehicle> vehicles(String suffix, int count) { return vehicles(suffix, 0, count); }
    private static List<Vehicle> vehicles(String suffix, int offset, int count) {
        List<Vehicle> result = new ArrayList<>();
        for (int n = offset + 1; n <= offset + count; n++) {
            result.add(new Vehicle("PU-" + suffix + "-" + n,
                    "1HGCM82633A" + String.format("%06d", n), "POWER_UNIT", true));
        }
        return result;
    }
    private static String termLabel(LocalDate start) { return start.getYear() + " term"; }

    private static Map<String, Scenario> catalog() {
        Map<String, Scenario> result = new LinkedHashMap<>();
        add(result, "1", "Current term", "AQ upload", "AQ upload with eligible power units", "Initial policy and fee creation", "New eligible policy", Operation.UPLOAD, 0, 2, 0, 0);
        add(result, "2", "Policy change", "Add vehicle", "Add 1 vehicle mid-term", "Prorated additional fee", "Active policy · 1 power unit", Operation.ADD, 1, 1, 183, 183);
        add(result, "3", "Policy change", "Remove vehicle", "Remove 1 vehicle mid-term", "Prorated fee credit", "Active policy · 2 power units", Operation.REMOVE, 2, 1, 183, 183);
        add(result, "5", "Policy change", "Add vehicle", "Add 1 vehicle at inception", "Full-term adjustment", "Active policy · 1 power unit", Operation.ADD, 1, 1, 0, 0);
        add(result, "6", "Policy change", "Add vehicles", "Add 2 power units mid-term", "Multiple vehicle charges", "Active policy · 1 power unit", Operation.ADD, 1, 2, 183, 183);
        add(result, "7", "Policy change", "Remove vehicle", "Remove 1 vehicle backdated", "Backdated credit", "Active policy · 2 power units", Operation.REMOVE, 2, 1, 90, 210);
        add(result, "8", "Policy change", "Add vehicle", "Add 1 vehicle backdated", "Backdated fee adjustment", "Active policy · 1 power unit", Operation.ADD, 1, 1, 90, 210);
        add(result, "9", "Policy change", "Add vehicle", "Add 1 vehicle out of sequence", "OOS financial recalculation", "Active policy · later transaction already processed", Operation.ADD, 2, 1, 90, 210);
        add(result, "10", "Policy change", "Remove vehicles", "Remove 2 power units mid-term", "Multiple vehicle credits", "Active policy · 3 power units", Operation.REMOVE, 3, 2, 183, 183);
        add(result, "11", "Policy change", "Add vehicle", "Add 1 vehicle late term", "Short-period fee proration", "Active policy · 1 power unit", Operation.ADD, 1, 1, 350, 350);
        add(result, "12", "Policy change", "Remove vehicle", "Remove 1 vehicle at inception", "Inception credit / reversal", "Active policy · 2 power units", Operation.REMOVE, 2, 1, 0, 0);
        add(result, "13", "Renewal", "Renew policy", "Renew with more than 4 power units", "Renewal fee and new-term amortization", "Expiring policy · 5 power units", Operation.RENEW, 5, 0, 365, 365);
        add(result, "14A", "Renewal / OOS", "Backdated change", "Backdated renewal-related change", "Prior-term attribution and adjustment", "Renewed policy · prior term remains addressable", Operation.RENEW_ADJUST, 5, 1, 334, 420);
        add(result, "14B", "Renewal / OOS", "OOS change", "Out-of-sequence renewal-related change", "New-term attribution and adjustment", "Renewed policy · later transaction already processed", Operation.RENEW_ADJUST, 5, 1, 375, 420);
        add(result, "16", "Cancellation", "Cancel policy", "Mid-term pro-rata cancellation with 2 power units", "Prorated cancellation credit", "Active policy · 2 power units", Operation.CANCEL, 2, 0, 183, 183);
        add(result, "17", "Reinstatement", "Reinstate policy", "Reinstate after pro-rata cancellation", "Restore applicable charges", "Policy cancelled mid-term", Operation.REINSTATE, 2, 0, 183, 190);
        add(result, "18", "Policy change", "Add vehicle", "Add vehicle after reinstatement", "Post-reinstatement fee", "Policy reinstated after mid-term cancellation", Operation.ADD, 2, 1, 200, 200);
        add(result, "19", "Cancellation", "Cancel policy", "Backdated pro-rata cancellation", "Backdated cancellation credit", "Active policy · 2 power units", Operation.CANCEL, 2, 0, 90, 210);
        add(result, "20", "Reinstatement", "Reinstate policy", "Backdated reinstatement", "Backdated charge restoration", "Policy cancelled with backdated effective date", Operation.REINSTATE, 2, 0, 90, 210);
        add(result, "21", "Current term", "AQ upload", "AQ upload with multiple power units", "Flat cancellation branch prepared", "New eligible policy", Operation.UPLOAD, 0, 3, 0, 0);
        add(result, "22", "Cancellation", "Cancel policy", "Flat cancellation from inception", "Full reversal per illustrative rules", "Active policy · 2 power units", Operation.CANCEL, 2, 0, 0, 0);
        add(result, "23", "Reinstatement", "Reinstate policy", "Reinstate policy cancelled from inception", "Re-establish fees per illustrative rules", "Policy flat-cancelled from inception", Operation.REINSTATE, 2, 0, 0, 5);
        add(result, "24", "Cancellation", "Cancel policy", "Cancellation at inception with multiple vehicles", "Multiple fee reversals", "Active policy · 3 power units", Operation.CANCEL, 3, 0, 0, 0);
        add(result, "25", "Rewrite", "Rewrite policy", "Rewrite branch", "Rewrite creates linked policy", "Cancelled predecessor · 2 power units", Operation.REWRITE, 2, 0, 183, 183);
        add(result, "26", "Policy change", "Add vehicle", "Add 1 power unit mid-term", "Fee before cancellation", "Active policy · 2 power units", Operation.ADD, 2, 1, 183, 183);
        add(result, "27", "Cancellation", "Cancel policy", "Mid-term cancellation", "Establish rewrite eligibility", "Active policy · 3 power units", Operation.CANCEL, 3, 0, 200, 200);
        add(result, "28", "Rewrite", "Rewrite policy", "Rewrite after mid-term cancellation", "Rewritten policy charges", "Mid-term cancelled predecessor", Operation.REWRITE, 3, 0, 210, 210);
        add(result, "29", "Policy change", "Add vehicle", "Add vehicle through endorsement after rewrite", "Rewritten-term proration", "Active rewritten policy · 3 power units", Operation.ADD, 3, 1, 250, 250);
        add(result, "31", "Cancellation", "Cancel policy", "Cancel for rewrite eligibility", "Rewrite prerequisite", "Active policy · 2 power units", Operation.CANCEL, 2, 0, 183, 183);
        add(result, "32", "Rewrite", "Rewrite policy", "Rewrite existing new-pattern policy", "Pattern continuity / no duplication", "Cancelled new-pattern predecessor", Operation.REWRITE, 2, 0, 210, 210);
        add(result, "33A", "Policy change", "Add vehicle", "Late-term change with more than 20 days left", "Invoice for 30-day remaining window", "Active policy · 1 power unit", Operation.ADD, 1, 1, 335, 335);
        add(result, "33B", "Policy change", "Add vehicle", "Late-term change with less than 14 days left", "Invoice for 10-day remaining window", "Active policy · 1 power unit", Operation.ADD, 1, 1, 355, 355);
        add(result, "34", "Cancellation", "Cancel policy", "Cancel one day before expiration", "Near-expiration proration", "Active policy · 2 power units", Operation.CANCEL, 2, 0, 364, 364);
        return Collections.unmodifiableMap(result);
    }

    private static void add(Map<String, Scenario> catalog, String code, String family, String transactionType,
                            String title, String validation, String prerequisite, Operation operation,
                            int startingUnits, int unitChange, int effectiveDay, int processedDay) {
        catalog.put(code, new Scenario(code, code, family, transactionType, title, validation, prerequisite,
                operation, startingUnits, unitChange, effectiveDay, processedDay));
    }
}
