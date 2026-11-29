package io.forgetdm.demo.bank;

import java.math.BigDecimal;
import java.util.List;

public final class Models {
    private Models() {}
    public record Customer(String id, String firstName, String lastName, String fullName, String email,
                           String phone, String address, String city, String state, String postal, String country,
                           String status, String provenance) {}
    public record Account(String id, String customerId, String product, BigDecimal balance, String currency, String status) {}
    public record Card(String id, String accountId, String customerId, String holderName, String lastFour, String status) {}
    public record Profile(String id, String customerId, String displayName, String email, String address) {}
    public record Loan(String id, String customerId, BigDecimal principal, String status) {}
    public record Bundle(List<Customer> customers, List<Account> accounts, List<Card> cards, List<Profile> profiles, List<Loan> loans) {}
    public record ImportRequest(String runId, Bundle data) {}
    public record MoneyRequest(String requestId, String accountId, String destinationId, BigDecimal amount) {}
    public record PlanRequest(String mode, int count, long seed, String status, String scenario, String requirement) {}
}
