package io.forgetdm.demo.bank;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static io.forgetdm.demo.bank.Models.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={"spring.datasource.url=jdbc:h2:mem:legacytest;DB_CLOSE_DELAY=-1","lab.mode=bank","lab.jdbc-enabled=false","lab.mainframe-dir=${java.io.tmpdir}/nexus-batch-${random.uuid}"})
class LegacyBatchTest {
    @Autowired BankStore bank;@TempDir Path files;final ObjectMapper json=new ObjectMapper();
    @BeforeEach void reset(){bank.reset();}
    LegacyBatchService service()throws Exception{return new LegacyBatchService(bank,json,files.toString());}
    Bundle seed(){var f=new NexusDataFactory();var masked=f.mask(f.generate(2,7,"SRC","ACTIVE","BOUNDARY"),8,"MASK");bank.importQa(new ImportRequest("test",masked));return masked;}
    @Test void realCopybookRoundTripAndStrictValidation(){var codec=new LegacyFileCodec("transaction");assertEquals(254,codec.length());var row=Map.of("TRANSACTION-ID","T1","FROM-ACCOUNT","A1","TO-ACCOUNT","A2","OPERATION","TRANSFER","AMOUNT","12.34");byte[] bytes=codec.encode(List.of(row));assertEquals(List.of(row),codec.decode(bytes));assertThrows(IllegalArgumentException.class,()->codec.decode(Arrays.copyOf(bytes,bytes.length-1)));bytes[bytes.length-2]=(byte)0xff;assertThrows(IllegalArgumentException.class,()->codec.decode(bytes));var bad=new HashMap<>(row);bad.put("FROM-ACCOUNT","X".repeat(81));assertThrows(IllegalArgumentException.class,()->codec.encode(List.of(bad)));bad.put("FROM-ACCOUNT","😀");assertThrows(IllegalArgumentException.class,()->codec.encode(List.of(bad)));}
    @Test void mixedBatchMaskConsistencyAndReplay()throws Exception{var data=seed();var svc=service();String id=UUID.randomUUID().toString();var request=new LegacyBatchService.Prepare(id,"run",data.customers().stream().map(Customer::id).toList(),"MIXED_REJECTS");svc.prepare(request);var master=new LegacyFileCodec("account").decode(svc.file(id,"master-before.dat"));assertEquals(data.customers().get(0).fullName(),master.get(0).get("FULL-NAME"));var done=svc.process(id);assertEquals("COMPLETED_WITH_REJECTS",done.get("status"));var report=(Map<?,?>)done.get("report");assertEquals(2,report.get("applied"));assertEquals(2,report.get("rejected"));assertEquals(true,report.get("reconciled"));int ledger=bank.transactions().size();svc.process(id);assertEquals(ledger,bank.transactions().size());assertEquals(440,svc.file(id,"ack.dat").length);assertThrows(ApiErrors.Problem.class,()->svc.prepare(new LegacyBatchService.Prepare(id,"run",request.customerIds(),"STANDARD")));}
    @Test void malformedAndTamperedInputsNeverDebit()throws Exception{var data=seed();var svc=service();String id=UUID.randomUUID().toString();svc.prepare(new LegacyBatchService.Prepare(id,"run",data.customers().stream().map(Customer::id).toList(),"TRUNCATED_FILE"));assertEquals("REJECTED_FILE",svc.process(id).get("status"));assertEquals(0,bank.transactions().size());String second=UUID.randomUUID().toString();svc.prepare(new LegacyBatchService.Prepare(second,"run",data.customers().stream().map(Customer::id).toList(),"STANDARD"));Files.write(files.resolve(second).resolve("transactions.dat"),new byte[]{1});assertEquals("REJECTED_FILE",svc.process(second).get("status"));assertEquals(0,bank.transactions().size());assertThrows(ApiErrors.Problem.class,()->svc.file("../../etc/passwd","control.json"));}
    @Test void lostJournalAfterBankCommitResumesWithoutDoubleDebit()throws Exception{var data=seed();var svc=service();String id=UUID.randomUUID().toString();svc.prepare(new LegacyBatchService.Prepare(id,"run",data.customers().stream().map(Customer::id).toList(),"STANDARD"));svc.process(id);var balances=bank.read("QA","ALL",10).accounts();Path directory=files.resolve(id);var control=json.readValue(Files.readString(directory.resolve("control.json")),Map.class);control.put("status","PROCESSING");Files.writeString(directory.resolve("control.json"),json.writeValueAsString(control));Files.delete(directory.resolve("journal.json"));assertEquals("COMPLETED",service().process(id).get("status"));assertEquals(balances,bank.read("QA","ALL",10).accounts());assertEquals(2,bank.transactions().size());}
}
