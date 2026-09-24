package io.forgetdm.selfservicedata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import io.forgetdm.common.ApiException;
import io.forgetdm.core.synth.Generators;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** Versioned, bounded banking composition. Pure synthetic JSON, no source DB or external actions. */
public final class BankingDataEngine {
    public static final String VERSION = "banking-v1";
    private static final ObjectMapper JSON = new ObjectMapper();
    public record Config(int customers, int accountsPerCustomer, int cardsPerAccount,
                         int transactionsPerAccount, String asOfDate, String currency) {}
    public record Result(ObjectNode snapshot, String output, String sha256) {}
    private BankingDataEngine() {}

    public static Config validate(Config c) {
        if (c == null || c.customers() < 1 || c.customers() > 1000
                || c.accountsPerCustomer() < 1 || c.accountsPerCustomer() > 3
                || c.cardsPerAccount() < 1 || c.cardsPerAccount() > 2
                || c.transactionsPerAccount() < 1 || c.transactionsPerAccount() > 20)
            throw ApiException.bad("Choose 1–1000 customers, 1–3 accounts/customer, 1–2 cards/account and 1–20 transactions/account");
        if (total(c) > 30000) throw ApiException.bad("This composition is limited to 30,000 total customer/account/card/transaction records");
        if (!Set.of("USD", "GBP", "EUR", "INR", "AED", "QAR", "CAD", "AUD").contains(Objects.toString(c.currency(), "")))
            throw ApiException.bad("Select a supported two-decimal currency: USD, GBP, EUR, INR, AED, QAR, CAD, AUD");
        try {
            LocalDate date = LocalDate.parse(c.asOfDate());
            if (date.getYear() < 1970 || date.getYear() > 2099) throw new IllegalArgumentException();
        } catch (Exception e) { throw ApiException.bad("Use a real ISO reference date between 1970 and 2099"); }
        return c;
    }
    public static long total(Config c) {
        return (long)c.customers() * (1 + (long)c.accountsPerCustomer() * (1 + c.cardsPerAccount() + c.transactionsPerAccount()));
    }
    public static Result generate(Config raw, String namespace, long start, String seed, String runId) {
        Config c = validate(raw);
        if (start < 1 || start > 1_000_000_000L - c.customers() + 1) throw ApiException.bad("Banking allocation range exhausted");
        try { UUID.fromString(namespace); UUID.fromString(runId); }
        catch (Exception e) { throw ApiException.bad("Invalid banking allocation identity"); }
        if (seed == null || seed.isBlank() || seed.length() > 128) throw ApiException.bad("Seed must contain 1–128 characters");
        var root = JSON.createObjectNode();
        root.put("engineVersion", VERSION).put("runId", runId).put("namespace", namespace).put("seed", seed);
        root.set("configuration", JSON.valueToTree(c));
        root.putObject("allocation").put("firstCustomer", start).put("lastCustomer", start+c.customers()-1);
        root.put("delivery", "JSON_ONLY").put("applicationStatePrepared", false);
        root.put("notice", "Synthetic test data. Not evidence of real application behavior. Unique IDs/PANs are allocated within this Forge allocator, not checked against external targets. Names, statuses and amounts can repeat. Never submit generated cards to live payment systems.");
        var customers = root.putArray("customers");
        var firstName = Generators.of("FIRST_NAME", "GLOBAL", "ANY");
        var lastName = Generators.of("LAST_NAME", "GLOBAL", "");
        // Fixed allocator domain, independent of user seed: advancing IDs must not reshuffle PAN space.
        long cardSeed = Long.parseUnsignedLong(ScenarioDataEngine.hash(namespace).substring(0,16),16);
        var pan = Generators.of("CREDIT_CARD_VISA", "", "", cardSeed, "banking-v1:pan");
        LocalDate anchor = LocalDate.parse(c.asOfDate());
        for (int n=0;n<c.customers();n++) {
            long customerNo = start+n;
            Random r = new Random(Long.parseUnsignedLong(ScenarioDataEngine.hash(seed+"|"+namespace+"|"+customerNo).substring(0,16),16));
            String customerId = id(namespace,"CUS",customerNo);
            String first = firstName.apply(customerNo,r), last = lastName.apply(customerNo,r);
            LocalDate created = anchor.minusDays(400+r.nextInt(330));
            var customer = customers.addObject().put("customerId",customerId).put("firstName",first).put("lastName",last)
                    .put("fullName",first+" "+last).put("email","customer."+customerNo+"."+namespace+"@example.test")
                    .put("createdOn",created.toString()).put("status","ACTIVE");
            var accounts = customer.putArray("accounts");
            for (int a=0;a<c.accountsPerCustomer();a++) {
                // Fixed strides reserve room for maximum fan-out, including across changed configurations.
                long accountNo = (customerNo-1)*3+a+1;
                String accountId = id(namespace,"ACC",accountNo);
                LocalDate opened = created.plusDays(10+r.nextInt(100));
                long opening = 100000+r.nextInt(400001), balance = opening;
                var account = accounts.addObject().put("accountId",accountId).put("customerId",customerId)
                        .put("accountType",a%2==0?"CHECKING":"SAVINGS").put("currency",c.currency())
                        .put("openedOn",opened.toString()).put("status","ACTIVE");
                money(account,"openingBalance",opening);
                var cards = account.putArray("cards");
                List<String> cardIds = new ArrayList<>();
                for (int k=0;k<c.cardsPerAccount();k++) {
                    long cardNo = (accountNo-1)*2+k+1;
                    String cardId = id(namespace,"CARD",cardNo); cardIds.add(cardId);
                    cards.addObject().put("cardId",cardId).put("accountId",accountId).put("customerId",customerId)
                            .put("cardholderName",first+" "+last).put("pan",pan.apply(cardNo,r))
                            .put("issuedOn",opened.plusDays(1).toString()).put("expiresOn",anchor.plusYears(3).toString())
                            .put("status","ACTIVE").put("currency",c.currency());
                }
                var transactions = account.putArray("transactions");
                for (int t=0;t<c.transactionsPerAccount();t++) {
                    long transactionNo = (accountNo-1)*20+t+1;
                    // Vary across accounts too: fixed 20-slot strides must not make all 4-row defaults POSTED.
                    boolean failed = ((accountNo+t) % 5)==0;
                    boolean credit = (transactionNo % 3)==0 || balance==0;
                    long amount = 100+r.nextInt(9901);
                    if (!credit) amount = Math.min(amount,balance);
                    if (!failed) balance += credit ? amount : -amount;
                    var tx = transactions.addObject().put("transactionId",id(namespace,"TXN",transactionNo))
                            .put("customerId",customerId).put("accountId",accountId).put("cardId",cardIds.get(r.nextInt(cardIds.size())))
                            .put("occurredOn",anchor.minusDays(c.transactionsPerAccount()-1L-t).toString())
                            .put("direction",credit?"CREDIT":"DEBIT").put("status",failed?"FAILED":"POSTED")
                            .put("currency",c.currency());
                    money(tx,"amount",amount); money(tx,"balanceAfter",balance);
                    if(failed) tx.put("failureReason","SIMULATED_PROCESSOR_DECLINE");
                }
                money(account,"closingBalance",balance);
            }
        }
        root.set("evidence", verify(root));
        String output = root.toString();
        if (output.length() > 16_000_000) throw ApiException.bad("Dataset exceeds the 16 MB character limit; reduce the requested fan-out");
        return new Result(root,output,ScenarioDataEngine.hash(output));
    }

    /** Separate evidence pass: never advertise validation merely because the builder completed. */
    public static ObjectNode verify(JsonNode snapshot) {
        Set<String> ids = new HashSet<>(), pans = new HashSet<>();
        int customers=0, accounts=0, cards=0, transactions=0, failed=0;
        Config expected;
        try { expected = validate(JSON.treeToValue(snapshot.path("configuration"),Config.class)); }
        catch(Exception e) { throw ApiException.bad("Missing or invalid banking configuration"); }
        LocalDate anchor=LocalDate.parse(expected.asOfDate());
        for(JsonNode customer:snapshot.path("customers")) {
            customers++; unique(ids,customer,"customerId");
            LocalDate created=LocalDate.parse(customer.path("createdOn").asText());
            for(JsonNode account:customer.path("accounts")) {
                accounts++; unique(ids,account,"accountId"); equal(customer,"customerId",account,"customerId");
                LocalDate opened=LocalDate.parse(account.path("openedOn").asText());
                require(!opened.isBefore(created)&&!opened.isAfter(anchor),"Account dates");
                require(expected.currency().equals(account.path("currency").asText()),"Account currency");
                Set<String> accountCards = new HashSet<>();
                Map<String,LocalDate> issuedDates = new HashMap<>();
                for(JsonNode card:account.path("cards")) {
                    cards++; unique(ids,card,"cardId"); accountCards.add(card.path("cardId").asText());
                    equal(account,"accountId",card,"accountId"); equal(customer,"customerId",card,"customerId");
                    equal(customer,"fullName",card,"cardholderName"); equal(account,"currency",card,"currency");
                    LocalDate issued=LocalDate.parse(card.path("issuedOn").asText());
                    issuedDates.put(card.path("cardId").asText(),issued);
                    require(!issued.isBefore(opened)&&!issued.isAfter(anchor)&&LocalDate.parse(card.path("expiresOn").asText()).isAfter(anchor),"Card dates");
                    String number=card.path("pan").asText();require(pans.add(number)&&number.matches("4[0-9]{15}")&&luhn(number),"Card PAN uniqueness/checksum");
                }
                BigDecimal balance=account.path("openingBalance").decimalValue(); require(balance.signum()>=0,"Opening balance");
                LocalDate last=opened;
                for(JsonNode tx:account.path("transactions")) {
                    transactions++; unique(ids,tx,"transactionId"); equal(account,"accountId",tx,"accountId"); equal(customer,"customerId",tx,"customerId"); equal(account,"currency",tx,"currency");
                    require(accountCards.contains(tx.path("cardId").asText()),"Transaction card reference");
                    LocalDate day=LocalDate.parse(tx.path("occurredOn").asText());require(!day.isBefore(last)&&!day.isAfter(anchor),"Transaction dates");last=day;
                    require(!day.isBefore(issuedDates.get(tx.path("cardId").asText())),"Transaction precedes card issuance");
                    BigDecimal amount=tx.path("amount").decimalValue();require(amount.signum()>0,"Positive transaction amount");
                    String direction=tx.path("direction").asText(),status=tx.path("status").asText();
                    require(Set.of("CREDIT","DEBIT").contains(direction)&&Set.of("POSTED","FAILED").contains(status),"Transaction state");
                    if(status.equals("POSTED"))balance=direction.equals("CREDIT")?balance.add(amount):balance.subtract(amount);else failed++;
                    require(balance.signum()>=0&&balance.compareTo(tx.path("balanceAfter").decimalValue())==0,"Running ledger balance");
                }
                require(balance.compareTo(account.path("closingBalance").decimalValue())==0,"Closing ledger balance");
                require(account.path("cards").size()==expected.cardsPerAccount()&&account.path("transactions").size()==expected.transactionsPerAccount(),"Account cardinality");
            }
            require(customer.path("accounts").size()==expected.accountsPerCustomer(),"Customer cardinality");
        }
        require(customers==expected.customers(),"Customer cardinality");
        return JSON.createObjectNode().put("status","PASSED").put("customers",customers).put("accounts",accounts).put("cards",cards)
                .put("transactions",transactions).put("failedTransactions",failed).put("totalRecords",customers+accounts+cards+transactions)
                .put("uniquePrimaryKeys",ids.size()).put("uniqueCardNumbers",pans.size())
                .put("relationships","PASSED").put("dates","PASSED").put("ledgerBalances","PASSED");
    }
    private static String id(String ns,String type,long n){return "FTDM-"+ns+"-"+type+"-"+n;}
    private static void money(ObjectNode node,String key,long cents){node.put(key,BigDecimal.valueOf(cents,2));}
    private static void equal(JsonNode a,String ak,JsonNode b,String bk){require(a.path(ak).equals(b.path(bk)),"Relationship "+ak+" -> "+bk);}
    private static void unique(Set<String> ids,JsonNode node,String key){require(node.path(key).isTextual()&&!node.path(key).asText().isBlank()&&ids.add(node.path(key).asText()),"Unique "+key);}
    private static void require(boolean ok,String message){if(!ok)throw ApiException.bad("Banking validation failed: "+message);}
    private static boolean luhn(String value){int sum=0;for(int i=value.length()-1,j=0;i>=0;i--,j++){int n=value.charAt(i)-'0';if(j%2==1){n*=2;if(n>9)n-=9;}sum+=n;}return sum%10==0;}
}
