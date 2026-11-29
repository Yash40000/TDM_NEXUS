package io.forgetdm.demo.bank;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static io.forgetdm.demo.bank.Models.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={"spring.datasource.url=jdbc:h2:mem:banktest;DB_CLOSE_DELAY=-1","lab.mode=bank","lab.jdbc-enabled=false","lab.mainframe-dir=${java.io.tmpdir}/nexus-bank-test-${random.uuid}"})
class BankLabTest {
    @Autowired BankStore bank;
    NexusDataFactory factory=new NexusDataFactory();
    @BeforeEach void clean(){bank.reset();}
    @Test void deterministicAndConnected(){var a=factory.generate(10,44,"T","ACTIVE","STANDARD");assertEquals(a,factory.generate(10,44,"T","ACTIVE","STANDARD"));DemoStudio.validate(a,10);assertNotEquals(a,factory.generate(10,45,"T","ACTIVE","STANDARD"));}
    @Test void maskingIsConsistentAcrossSystems(){var original=bank.read("SOURCE","ACTIVE",10);var masked=factory.mask(original,44,"M");DemoStudio.validate(masked,10);assertEquals(masked,factory.mask(original,44,"M"));assertNotEquals(original.customers().get(0).fullName(),masked.customers().get(0).fullName());assertNotEquals(original.customers().get(0).email(),masked.customers().get(0).email());assertNotEquals(original.customers().get(0).address(),masked.customers().get(0).address());for(var c:masked.customers()){assertTrue(c.address().contains(c.city()));assertTrue(c.address().contains(c.postal()));}assertEquals(original.accounts().get(0).balance(),masked.accounts().get(0).balance());assertEquals(original,bank.read("SOURCE","ACTIVE",10));}
    @Test void importIsIdempotentAndConflictSafe(){var a=factory.generate(2,1,"T","ACTIVE","STANDARD");assertEquals(false,bank.importQa(new ImportRequest("one",a)).get("replayed"));assertEquals(true,bank.importQa(new ImportRequest("one",a)).get("replayed"));assertThrows(ApiErrors.Problem.class,()->bank.importQa(new ImportRequest("one",factory.generate(2,2,"X","ACTIVE","STANDARD"))));assertEquals(2,bank.read("QA","ALL",10).customers().size());}
    @Test void entireImportRollsBackOnLateCollision(){var a=factory.generate(1,1,"T","ACTIVE","STANDARD");bank.importQa(new ImportRequest("one",a));var b=factory.generate(1,2,"U","ACTIVE","STANDARD");var loan=b.loans().get(0);var invalid=new Bundle(b.customers(),b.accounts(),b.cards(),b.profiles(),List.of(new Loan(a.loans().get(0).id(),loan.customerId(),loan.principal(),loan.status())));assertThrows(Exception.class,()->bank.importQa(new ImportRequest("two",invalid)));assertEquals(1,bank.read("QA","ALL",10).customers().size());}
    @Test void transferAndReplayConserveMoney(){bank.importQa(new ImportRequest("one",factory.generate(1,1,"T","ACTIVE","BOUNDARY")));var request=new MoneyRequest("move","T-A1","T-S1",BigDecimal.TEN);bank.transact("transfer",request);assertEquals(true,bank.transact("transfer",request).get("replayed"));assertEquals(0,new BigDecimal("90").compareTo((BigDecimal)bank.account("T-A1").get("BALANCE")));assertEquals(0,new BigDecimal("510").compareTo((BigDecimal)bank.account("T-S1").get("BALANCE")));assertThrows(ApiErrors.Problem.class,()->bank.transact("transfer",new MoneyRequest("move","T-A1","T-S1",BigDecimal.ONE)));}
    @Test void negativeFrozenAndUnknown(){bank.importQa(new ImportRequest("one",factory.generate(1,1,"T","ACTIVE","BLOCKED_ACCOUNT")));assertEquals(409,assertThrows(ApiErrors.Problem.class,()->bank.transact("withdraw",new MoneyRequest("w","T-A1",null,BigDecimal.ONE))).status);assertThrows(ApiErrors.Problem.class,()->bank.transact("withdraw",new MoneyRequest("n","T-S1",null,new BigDecimal("-1"))));assertThrows(ApiErrors.Problem.class,()->bank.transact("withdraw",new MoneyRequest("x","missing",null,BigDecimal.ONE)));}
    @Test void simultaneousWithdrawalsCannotOverdraw()throws Exception{bank.importQa(new ImportRequest("one",factory.generate(1,1,"T","ACTIVE","BOUNDARY")));var pool=Executors.newFixedThreadPool(4);try{var tasks=new ArrayList<Callable<Boolean>>();for(int i=0;i<10;i++){String id="r"+i;tasks.add(()->{try{bank.transact("withdraw",new MoneyRequest(id,"T-A1",null,new BigDecimal("30")));return true;}catch(ApiErrors.Problem e){return false;}});}long success=0;for(var f:pool.invokeAll(tasks))if(f.get())success++;assertEquals(3,success);assertEquals(0,BigDecimal.TEN.compareTo((BigDecimal)bank.account("T-A1").get("BALANCE")));}finally{pool.shutdownNow();}}
    @Test void subsetStatusAndResetPreserveSource(){assertEquals(10,bank.read("SOURCE","FAILED",100).customers().size());bank.importQa(new ImportRequest("one",factory.generate(1,1,"T","ACTIVE","STANDARD")));bank.reset();assertEquals(0,bank.read("QA","ALL",100).customers().size());assertEquals(40,bank.read("SOURCE","ALL",100).customers().size());}
}
