package io.forgetdm.cdc;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.forgetdm.audit.AuditService;
import io.forgetdm.datasource.DataSourceEntity;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.OwnershipGuard;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real H2 + JPA + Spring proxy commits; all source/provider/target interactions are mocked. */
@SpringJUnitConfig(CdcBatchPersistenceTest.Config.class)
class CdcBatchPersistenceTest {
    @Autowired CdcCaptureRepository captures;
    @Autowired CdcChangeRepository changes;
    @Autowired CdcBatchPersistence batches;
    @Autowired AtomicBoolean failBeforeCommit;
    CdcCaptureEntity capture;

    @BeforeEach
    void reset() {
        failBeforeCommit.set(false);
        changes.deleteAll();
        captures.deleteAll();
        capture = new CdcCaptureEntity();
        capture.setDataSourceId(10L);
        capture.setSlotName("durable_test");
        capture.setSchemaName("public");
        capture.setStatus("ACTIVE");
        capture.setCaptureEpoch("epoch-one");
        capture.setConfirmedLsn("0/10");
        capture = captures.saveAndFlush(capture);
    }

    @Test
    void acknowledgementObservesCommittedBufferAndCheckpointOutsideApplicationTransaction() {
        AtomicBoolean closed = new AtomicBoolean();
        AtomicInteger acknowledgements = new AtomicInteger();
        CdcService service = service(result(() -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals("0/20", fresh().getConfirmedLsn());
            assertEquals(1, changes.count());
            assertEquals(1, fresh().getRowsCaptured());
            acknowledgements.incrementAndGet();
        }, () -> closed.set(true)));

        CdcService.PollSummary summary = service.poll(10L);

        assertEquals(1, summary.captured());
        assertEquals(1, acknowledgements.get());
        assertTrue(closed.get());
        assertEquals("epoch-one:0/12:7:1", changes.findAll().get(0).getSourceEventKey());
    }

    @Test
    void commitFailureAfterFlushRollsBackBothRowsAndCheckpointAndNeverAcknowledges() {
        failBeforeCommit.set(true);
        AtomicBoolean ack = new AtomicBoolean();
        AtomicBoolean closed = new AtomicBoolean();
        CdcService service = service(result(() -> ack.set(true), () -> closed.set(true)));

        assertThrows(RuntimeException.class, () -> service.poll(10L));

        assertFalse(ack.get());
        assertTrue(closed.get());
        assertEquals(0, changes.count());
        assertEquals("0/10", fresh().getConfirmedLsn());
        assertEquals(0, fresh().getRowsCaptured());
        assertEquals("ACTIVE", fresh().getStatus());
        assertNotNull(fresh().getLastError());
    }

    @Test
    void acknowledgementFailureDoesNotRollBackDurableBufferAndReplayDoesNotDuplicate() {
        AtomicBoolean closed = new AtomicBoolean();
        assertThrows(IllegalStateException.class, () -> service(result(() -> {
            throw new IllegalStateException("source acknowledgement unavailable");
        }, () -> closed.set(true))).poll(10L));
        assertTrue(closed.get());
        assertEquals(1, changes.count());
        assertEquals("0/20", fresh().getConfirmedLsn());
        assertTrue(fresh().getLastError().contains("durable"));

        AtomicBoolean ack = new AtomicBoolean();
        CdcService.PollSummary replay = service(result(() -> ack.set(true), () -> { })).poll(10L);
        assertEquals(0, replay.captured());
        assertTrue(ack.get());
        assertEquals(1, changes.count());
        assertEquals(1, fresh().getRowsCaptured());
    }

    @Test
    void staleConcurrentBatchCannotOverwriteACommittedCheckpoint() {
        CdcBatchPersistence.ExpectedCapture old = CdcBatchPersistence.ExpectedCapture.of(fresh());
        batches.persist(old, List.of(event("event-one", "one")), "0/20");
        assertThrows(RuntimeException.class, () -> batches.persist(old, List.of(event("event-two", "two")), "0/30"));
        assertEquals("0/20", fresh().getConfirmedLsn());
        assertEquals(1, changes.count());
    }

    @Test
    void newCaptureEpochRejectsAnOldInflightBatch() {
        CdcBatchPersistence.ExpectedCapture old = CdcBatchPersistence.ExpectedCapture.of(fresh());
        CdcCaptureEntity recreated = fresh();
        recreated.setCaptureEpoch("epoch-two");
        captures.saveAndFlush(recreated);
        assertThrows(RuntimeException.class, () -> batches.persist(old, List.of(event("event-one", "one")), "0/20"));
        assertEquals(0, changes.count());
        assertEquals("0/10", fresh().getConfirmedLsn());
    }

    @Test
    void duplicateIdentityWithDifferentContentCannotAdvanceCheckpoint() {
        batches.persist(CdcBatchPersistence.ExpectedCapture.of(fresh()), List.of(event("event-one", "one")), "0/20");
        RuntimeException failure = assertThrows(RuntimeException.class, () -> batches.persist(
                CdcBatchPersistence.ExpectedCapture.of(fresh()), List.of(event("event-one", "different")), "0/30"));
        assertTrue(failure.getMessage().contains("identity"));
        assertEquals("0/20", fresh().getConfirmedLsn());
        assertEquals(1, changes.count());
    }

    @Test
    void sameBatchDuplicatesAreDeduplicatedWithoutDroppingUnidentifiedLegacyEvents() {
        CdcBatchPersistence.StoredBatch saved = batches.persist(CdcBatchPersistence.ExpectedCapture.of(fresh()),
                List.of(event("one", "one"), event("one", "one"), event(null, "legacy"), event(null, "legacy")), "0/20");
        assertEquals(3, saved.inserted());
        assertEquals(1, saved.duplicates());
        assertEquals(3, fresh().getRowsCaptured());
    }

    @Test
    void unproxiedCollaboratorCannotSilentlyPersistOrAcknowledge() {
        CdcBatchPersistence direct = new CdcBatchPersistence(captures, changes);
        assertThrows(IllegalStateException.class, () -> direct.persist(CdcBatchPersistence.ExpectedCapture.of(fresh()),
                List.of(event("one", "one")), "0/20"));
        assertEquals(0, changes.count());
    }

    @Test
    void scopedOutEventsStillCommitCompleteCheckpointBeforeAcknowledgement() {
        CdcCaptureEntity scoped = fresh();
        scoped.setTablesJson("[\"public.other_table\"]");
        captures.saveAndFlush(scoped);
        AtomicBoolean ack = new AtomicBoolean();
        CdcService.PollSummary summary = service(result(() -> {
            assertEquals("0/20", fresh().getConfirmedLsn());
            assertEquals(0, changes.count());
            ack.set(true);
        }, () -> { })).poll(10L);
        assertEquals(0, summary.captured());
        assertEquals(1, summary.decoded());
        assertTrue(ack.get());
    }

    @Test
    void applyDoesNotPurgeHistoryNeededByOtherTargetsAndAnchors() {
        batches.persist(CdcBatchPersistence.ExpectedCapture.of(fresh()), List.of(event("one", "one")), "0/20");
        DataSourceService sources = mock(DataSourceService.class);
        DataSourceEntity target = new DataSourceEntity();
        target.setId(20L);
        target.setName("test-target");
        when(sources.get(20L)).thenReturn(target);
        CdcIncrementalApplier applier = mock(CdcIncrementalApplier.class);
        long through = changes.findAll().get(0).getId();
        when(applier.apply(eq(target), anyList())).thenReturn(new CdcIncrementalApplier.ApplyResult(1, 0, 0, 1, through));
        CdcService service = new CdcService(captures, changes, sources, List.of(), applier,
                mock(OwnershipGuard.class), mock(AuditService.class), new ObjectMapper(), batches);

        Map<String, Object> result = service.applyIncremental(10L, 20L, true);

        assertEquals(true, result.get("applied"));
        assertEquals(true, result.get("purgeDeferred"));
        assertEquals(0L, result.get("purgedFromBuffer"));
        assertNotNull(result.get("purgeDeferredReason"));
        assertEquals(1, changes.count());
    }

    private CdcCaptureEntity fresh() { return captures.findById(capture.getId()).orElseThrow(); }

    private CdcChangeEntity event(String key, String value) {
        CdcChangeEntity event = new CdcChangeEntity();
        event.setCaptureId(capture.getId());
        event.setDataSourceId(10L);
        event.setTableName("accounts");
        event.setSchemaName("public");
        event.setOp("I");
        event.setSourceEventKey(key);
        event.setLsn("0/12");
        event.setXid(7L);
        event.setPkJson("{\"id\":\"1\"}");
        event.setChangeJson("{\"id\":\"1\",\"value\":\"" + value + "\"}");
        return event;
    }

    private CdcProvider.PollResult result(Runnable acknowledge, Runnable close) {
        CdcProvider.DecodedChange event = new CdcProvider.DecodedChange();
        event.schema = "public";
        event.table = "accounts";
        event.op = "I";
        event.lsn = "0/12";
        event.xid = 7L;
        event.eventKey = "0/12:7:1";
        event.pk.put("id", "1");
        event.values.put("id", "1");
        return new CdcProvider.PollResult(List.of(event), "0/20", true, acknowledge, close);
    }

    private CdcService service(CdcProvider.PollResult result) {
        DataSourceService sources = mock(DataSourceService.class);
        DataSourceEntity source = new DataSourceEntity();
        source.setId(10L);
        source.setName("test-source");
        when(sources.get(10L)).thenReturn(source);
        CdcProvider provider = mock(CdcProvider.class);
        when(provider.supports(source)).thenReturn(true);
        when(provider.poll(eq(source), any(), anyInt(), anyLong())).thenReturn(result);
        return new CdcService(captures, changes, sources, List.of(provider), mock(CdcIncrementalApplier.class),
                mock(OwnershipGuard.class), mock(AuditService.class), new ObjectMapper(), batches);
    }

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = CdcCaptureRepository.class)
    static class Config {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource("jdbc:h2:mem:cdc-durable;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        }
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan("io.forgetdm.cdc");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
            return factory;
        }
        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
            return new JpaTransactionManager(entityManagerFactory);
        }
        @Bean AtomicBoolean failBeforeCommit() { return new AtomicBoolean(); }
        @Bean CdcBatchPersistence batches(CdcCaptureRepository captures, CdcChangeRepository changes, AtomicBoolean failBeforeCommit) {
            return new FaultInjectingBatches(captures, changes, failBeforeCommit);
        }
    }

    static class FaultInjectingBatches extends CdcBatchPersistence {
        final AtomicBoolean failBeforeCommit;
        FaultInjectingBatches(CdcCaptureRepository captures, CdcChangeRepository changes, AtomicBoolean failure) {
            super(captures, changes);
            this.failBeforeCommit = failure;
        }
        @Override @Transactional(propagation = Propagation.REQUIRES_NEW)
        public StoredBatch persist(ExpectedCapture expected, List<CdcChangeEntity> events, String position) {
            StoredBatch result = super.persist(expected, events, position);
            if (failBeforeCommit.getAndSet(false)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void beforeCommit(boolean readOnly) { throw new IllegalStateException("simulated commit failure after flush"); }
                });
            }
            return result;
        }
    }
}
