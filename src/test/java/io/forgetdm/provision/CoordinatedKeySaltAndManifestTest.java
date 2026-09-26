package io.forgetdm.provision;

import io.forgetdm.common.ApiException;
import io.forgetdm.subset.SubsetService;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoordinatedKeySaltAndManifestTest {

    @Test
    void entityWideSaltReplacesTheWholeLocalKeyGroup() {
        // Job-local grouping in the core application: customers.customer_id <-> accounts.customer_id.
        Map<String, String> local = ProvisioningService.buildKeyConsistencySalts(List.of(
                new ProvisioningService.KeyEdge("customers", "customer_id", "accounts", "customer_id")));

        Map<String, String> merged = ProvisioningService.applyCoordinatedKeySalts(local,
                Map.of("customers.customer_id", "ri:x:core|customers.customer_id"));

        assertEquals("ri:x:core|customers.customer_id", merged.get("customers.customer_id"));
        assertEquals("ri:x:core|customers.customer_id", merged.get("accounts.customer_id"));
    }

    @Test
    void linkedColumnWithoutLocalJoinStillReceivesTheSharedSalt() {
        Map<String, String> merged = ProvisioningService.applyCoordinatedKeySalts(Map.of(),
                Map.of("cardholders.core_customer_id", "ri:x:core|customers.customer_id"));

        assertEquals("ri:x:core|customers.customer_id", merged.get("cardholders.core_customer_id"));
    }

    @Test
    void withoutOverridesTheJobSaltsAreUnchanged() {
        Map<String, String> local = Map.of("a.id", "ri:a.id", "b.a_id", "ri:a.id");

        assertSame(local, ProvisioningService.applyCoordinatedKeySalts(local, Map.of()));
    }

    @Test
    void unrelatedLocalGroupsKeepTheirOwnSalt() {
        Map<String, String> local = Map.of(
                "customers.customer_id", "ri:accounts.customer_id",
                "accounts.customer_id", "ri:accounts.customer_id",
                "branches.branch_id", "ri:accounts.branch_id",
                "accounts.branch_id", "ri:accounts.branch_id");

        Map<String, String> merged = ProvisioningService.applyCoordinatedKeySalts(local,
                Map.of("customers.customer_id", "ri:x:shared"));

        assertEquals("ri:x:shared", merged.get("accounts.customer_id"));
        assertEquals("ri:accounts.branch_id", merged.get("branches.branch_id"));
    }

    @Test
    void frozenPlanIsReturnedAsAnIndependentCopyAndCheckedAgainstItsDigest() {
        CoordinatedKeyManifestRegistry registry = new CoordinatedKeyManifestRegistry(Duration.ofHours(1));
        SubsetService.SubsetPlan plan = plan("CUSTOMERS", "ID", "1", "2");
        String digest = CoordinatedKeyManifestRegistry.planDigest("secret", plan);
        registry.register("ckm-1", Map.of("core", plan), Map.of("core", digest));
        plan.slices.get("CUSTOMERS").pkValues().add("99");   // later caller changes must not leak in

        SubsetService.SubsetPlan first = registry.take("ckm-1", "core", digest);
        first.slices.get("CUSTOMERS").pkValues().clear();
        SubsetService.SubsetPlan second = registry.take("ckm-1", "core", digest);

        assertEquals(List.of("1", "2"), List.copyOf(second.slices.get("CUSTOMERS").pkValues()));
        ApiException mismatch = assertThrows(ApiException.class, () -> registry.take("ckm-1", "core", "other"));
        assertTrue(mismatch.getMessage().contains("does not match"));
    }

    @Test
    void missingManifestFailsInsteadOfReselectingKeys() {
        CoordinatedKeyManifestRegistry registry = new CoordinatedKeyManifestRegistry(Duration.ofHours(1));

        ApiException missing = assertThrows(ApiException.class, () -> registry.take("ckm-gone", "core", null));

        assertTrue(missing.getMessage().contains("never re-selected"));
    }

    @Test
    void digestDependsOnSecretAndKeysButNotOnKeyOrder() {
        String a = CoordinatedKeyManifestRegistry.planDigest("secret", plan("T", "ID", "1", "2"));
        String b = CoordinatedKeyManifestRegistry.planDigest("secret", plan("T", "ID", "2", "1"));
        String otherKeys = CoordinatedKeyManifestRegistry.planDigest("secret", plan("T", "ID", "1", "3"));
        String otherSecret = CoordinatedKeyManifestRegistry.planDigest("other", plan("T", "ID", "1", "2"));

        assertEquals(a, b);
        assertNotEquals(a, otherKeys);
        assertNotEquals(a, otherSecret);
    }

    @Test
    void manifestSurvivesARestartWithTheSameSecretAndRefusesAnotherSecret() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("ckm-test-");
        SubsetService.SubsetPlan plan = plan("CARDS", "CARD_NO", "000123", "123", "4111-0000");
        String digest = CoordinatedKeyManifestRegistry.planDigest("secret", plan);
        new CoordinatedKeyManifestRegistry(dir, Duration.ofHours(1), () -> "masking-secret")
                .register("ckm-restart", Map.of("cards", plan), Map.of("cards", digest));

        CoordinatedKeyManifestRegistry afterRestart =
                new CoordinatedKeyManifestRegistry(dir, Duration.ofHours(1), () -> "masking-secret");
        SubsetService.SubsetPlan loaded = afterRestart.take("ckm-restart", "cards", digest);
        CoordinatedKeyManifestRegistry otherSecret =
                new CoordinatedKeyManifestRegistry(dir, Duration.ofHours(1), () -> "rotated-secret");

        assertEquals(List.of("000123", "123", "4111-0000"), List.copyOf(loaded.slices.get("CARDS").pkValues()));
        assertEquals("CARD_NO", loaded.slices.get("CARDS").pkColumn());
        assertEquals(3L, loaded.totalRows);
        ApiException refused = assertThrows(ApiException.class, () -> otherSecret.take("ckm-restart", "cards", digest));
        assertTrue(refused.getMessage().contains("cannot be read"));
    }

    @Test
    void numericKeysAreStoredCompactlyAndTheFileHoldsNoPlainKeys() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("ckm-test-");
        String[] keys = new String[20_000];
        for (int i = 0; i < keys.length; i++) keys[i] = Long.toString(900_000_000L + i);
        SubsetService.SubsetPlan plan = plan("CUSTOMERS", "ID", keys);
        CoordinatedKeyManifestRegistry registry = new CoordinatedKeyManifestRegistry(dir, Duration.ofHours(1), () -> "s");

        registry.register("ckm-compact", Map.of("core", plan), Map.of("core", "d"));
        byte[] file = java.nio.file.Files.readAllBytes(dir.resolve("ckm-compact.ckm"));

        assertTrue(file.length < 20_000 * 8, "sealed size " + file.length + " should be below 8 bytes per key");
        assertTrue(!new String(file, java.nio.charset.StandardCharsets.ISO_8859_1).contains("900000000"));
        assertEquals(20_000, registry.take("ckm-compact", "core", "d").slices.get("CUSTOMERS").pkValues().size());
    }

    @Test
    void manifestIsDeletedOnceEveryApplicationCompleted() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("ckm-test-");
        CoordinatedKeyManifestRegistry registry = new CoordinatedKeyManifestRegistry(dir, Duration.ofHours(1), () -> "s");
        registry.register("ckm-release", Map.of("core", plan("A", "ID", "1"), "cards", plan("B", "ID", "2")),
                Map.of("core", "d1", "cards", "d2"));

        registry.release("ckm-release", "core");
        assertTrue(registry.holds("ckm-release"));
        registry.release("ckm-release", "cards");

        assertTrue(!registry.holds("ckm-release"));
        assertTrue(!java.nio.file.Files.exists(dir.resolve("ckm-release.ckm")));
    }

    private static SubsetService.SubsetPlan plan(String table, String pk, String... keys) {
        SubsetService.SubsetPlan plan = new SubsetService.SubsetPlan();
        plan.driverTable = table;
        plan.slices.put(table, SubsetService.TableSlice.keyed(table, pk, new LinkedHashSet<>(List.of(keys))));
        plan.rowCounts.put(table, keys.length);
        plan.totalRows = keys.length;
        plan.loadOrder = List.of(table);
        return plan;
    }
}
