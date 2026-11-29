package io.forgetdm.demo.bank;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.*;
import java.io.*;
import static io.forgetdm.demo.bank.Models.*;

/** File-backed batch simulator. Bank transactions are atomic per record, not per entire batch. */
@Service @ConditionalOnProperty(name="lab.mode",havingValue="bank")
public class LegacyBatchService {
    public record Prepare(String batchId,String runId,List<String> customerIds,String scenario) {}
    private final BankStore bank;private final ObjectMapper json;private final Path root;
    private final LegacyFileCodec accounts=new LegacyFileCodec("account"),transactions=new LegacyFileCodec("transaction"),ack=new LegacyFileCodec("ack");
    private static final Set<String> FILES=Set.of("master-before.dat","transactions.dat","master-after.dat","ack.dat","account.cpy","transaction.cpy","ack.cpy","control.json","report.json");
    public LegacyBatchService(BankStore bank,ObjectMapper json,@Value("${lab.mainframe-dir:./data/mainframe}")String directory)throws IOException{this.bank=bank;this.json=json;root=Path.of(directory).toAbsolutePath().normalize();Files.createDirectories(root);if(Files.isSymbolicLink(root))throw new IOException("Demo directory must not be a symlink");}
    public synchronized Map<String,Object> prepare(Prepare r)throws Exception{
        if(r==null||r.customerIds()==null||r.customerIds().isEmpty()||r.customerIds().size()>100||r.customerIds().stream().anyMatch(Objects::isNull)||new HashSet<>(r.customerIds()).size()!=r.customerIds().size()||!Arrays.asList("STANDARD","MIXED_REJECTS","TRUNCATED_FILE").contains(r.scenario()))throw new ApiErrors.Problem(400,"Choose 1–100 distinct customers and a supported batch scenario");
        Path dir=directory(r.batchId());String request=hash(json.writeValueAsBytes(r));
        if(Files.exists(dir.resolve("control.json"))){var old=read(dir.resolve("control.json"));if(!request.equals(old.get("requestHash")))throw new ApiErrors.Problem(409,"Batch ID belongs to another request");return detail(r.batchId());}
        Bundle data=DemoStudio.subset(bank.read("QA","ALL",500),new HashSet<>(r.customerIds()));DemoStudio.validate(data,r.customerIds().size());
        var master=master(data);var records=new ArrayList<Map<String,String>>();int seq=0;
        for(Customer customer:data.customers()){
            Account from=data.accounts().stream().filter(a->a.customerId().equals(customer.id())&&a.product().equals("CHECKING")).findFirst().orElseThrow(),to=data.accounts().stream().filter(a->a.customerId().equals(customer.id())&&a.product().equals("SAVINGS")).findFirst().orElseThrow();
            BigDecimal amount=from.balance().signum()>0?from.balance().min(new BigDecimal("25.00")):BigDecimal.ONE;
            records.add(transaction("mf-"+r.batchId()+"-"+(++seq),from.id(),to.id(),"TRANSFER",amount));
            if(r.scenario().equals("MIXED_REJECTS"))records.add(transaction("mf-"+r.batchId()+"-"+(++seq),from.id(),"","WITHDRAW",from.balance().add(BigDecimal.ONE)));
        }
        byte[] before=accounts.encode(master),input=transactions.encode(records);if(r.scenario().equals("TRUNCATED_FILE"))input=Arrays.copyOf(input,input.length-1);
        Files.createDirectories(dir);atomic(dir.resolve("master-before.dat"),before);atomic(dir.resolve("transactions.dat"),input);
        atomic(dir.resolve("account.cpy"),accounts.copybook().getBytes(StandardCharsets.US_ASCII));atomic(dir.resolve("transaction.cpy"),transactions.copybook().getBytes(StandardCharsets.US_ASCII));atomic(dir.resolve("ack.cpy"),ack.copybook().getBytes(StandardCharsets.US_ASCII));
        var manifest=new LinkedHashMap<String,Object>();manifest.put("batchId",r.batchId());manifest.put("runId",r.runId());manifest.put("requestHash",request);manifest.put("scenario",r.scenario());manifest.put("customerIds",r.customerIds());manifest.put("status","PREPARED");manifest.put("createdAt",java.time.Instant.now().toString());manifest.put("encoding","Cp037");manifest.put("recfm","FB");manifest.put("accountLrecl",accounts.length());manifest.put("transactionLrecl",transactions.length());manifest.put("ackLrecl",ack.length());manifest.put("recordCount",records.size());manifest.put("amountTotal",total(records));manifest.put("inputSha256",hash(input));manifest.put("masterSha256",hash(before));manifest.put("events",new ArrayList<>(List.of("Prepared files. No banking transactions executed.")));
        write(dir.resolve("control.json"),manifest);return detail(r.batchId());
    }
    public synchronized Map<String,Object> process(String id)throws Exception{
        Path dir=directory(id);var control=control(id);
        if(List.of("COMPLETED","COMPLETED_WITH_REJECTS","REJECTED_FILE").contains(control.get("status")))return detail(id);
        List<Map<String,String>> input,master;
        try{
            byte[] bytes=bytes(dir.resolve("transactions.dat")),before=bytes(dir.resolve("master-before.dat"));
            if(!hash(bytes).equals(control.get("inputSha256"))||!hash(before).equals(control.get("masterSha256")))throw new IllegalArgumentException("Input checksum mismatch");
            input=transactions.decode(bytes);master=accounts.decode(before);
            if(input.size()!=((Number)control.get("recordCount")).intValue()||total(input).compareTo(new BigDecimal(control.get("amountTotal").toString()))!=0)throw new IllegalArgumentException("Record count / amount control total mismatch");
            Set<String> ids=new HashSet<>(),allowed=new HashSet<>();master.forEach(a->allowed.add(a.get("ACCOUNT-ID")));
            for(var row:input){if(!ids.add(row.get("TRANSACTION-ID"))||!row.get("TRANSACTION-ID").matches("mf-"+id+"-[0-9]+")||!Set.of("TRANSFER","WITHDRAW").contains(row.get("OPERATION"))||!allowed.contains(row.get("FROM-ACCOUNT"))||(row.get("OPERATION").equals("TRANSFER")&&!allowed.contains(row.get("TO-ACCOUNT")))||new BigDecimal(row.get("AMOUNT")).signum()<=0)throw new IllegalArgumentException("Invalid or out-of-scope transaction record");}
        }catch(IllegalArgumentException e){control.put("status","REJECTED_FILE");control.put("error",e.getMessage());event(control,"Input file rejected before any transactions: "+e.getMessage());write(dir.resolve("control.json"),control);return detail(id);}
        control.put("status","PROCESSING");event(control,"Validated input length, packed fields, counts, checksums and account scope.");write(dir.resolve("control.json"),control);
        var journal=Files.exists(dir.resolve("journal.json"))?read(dir.resolve("journal.json")):new LinkedHashMap<String,Object>();
        for(var row:input){String transactionId=row.get("TRANSACTION-ID");if(journal.containsKey(transactionId))continue;
            String result="APPLIED",code="OK";boolean replayed=false;
            try{var outcome=bank.transact(row.get("OPERATION").toLowerCase(Locale.ROOT),new MoneyRequest(transactionId,row.get("FROM-ACCOUNT"),row.get("TO-ACCOUNT").isBlank()?null:row.get("TO-ACCOUNT"),new BigDecimal(row.get("AMOUNT"))));replayed=Boolean.TRUE.equals(outcome.get("replayed"));}
            catch(ApiErrors.Problem p){result="REJECTED";code=p.getMessage().contains("frozen")?"FROZEN":p.getMessage().contains("funds")?"FUNDS":p.status==404?"UNKNOWN_ACCOUNT":"INVALID";}
            catch(Exception e){control.put("status","INTERRUPTED");event(control,"Unexpected error. Resume with the same batch; banking transaction IDs are idempotent.");write(dir.resolve("control.json"),control);throw e;}
            String balance;try{balance=bank.account(row.get("FROM-ACCOUNT")).get("BALANCE").toString();}catch(ApiErrors.Problem e){balance="0.00";}
            var outcome=new LinkedHashMap<String,Object>();outcome.put("TRANSACTION-ID",transactionId);outcome.put("RESULT",result);outcome.put("CODE",code);outcome.put("BALANCE",balance);outcome.put("replayed",replayed);journal.put(transactionId,outcome);write(dir.resolve("journal.json"),journal);
        }
        var outcomes=new ArrayList<Map<String,String>>();int applied=0,rejected=0;Map<String,BigDecimal> expected=new HashMap<>();master.forEach(row->expected.put(row.get("ACCOUNT-ID"),new BigDecimal(row.get("BALANCE"))));
        for(var row:input){Map<?,?> result=(Map<?,?>)journal.get(row.get("TRANSACTION-ID"));outcomes.add(Map.of("TRANSACTION-ID",row.get("TRANSACTION-ID"),"RESULT",result.get("RESULT").toString(),"CODE",result.get("CODE").toString(),"BALANCE",result.get("BALANCE").toString()));if(result.get("RESULT").equals("APPLIED")){applied++;var amount=new BigDecimal(row.get("AMOUNT"));expected.compute(row.get("FROM-ACCOUNT"),(k,v)->v.subtract(amount));if(row.get("OPERATION").equals("TRANSFER"))expected.compute(row.get("TO-ACCOUNT"),(k,v)->v.add(amount));}else rejected++;}
        Set<String> customers=new HashSet<>();master.forEach(row->customers.add(row.get("CUSTOMER-ID")));var after=master(DemoStudio.subset(bank.read("QA","ALL",500),customers));
        boolean reconciled=after.size()==master.size();var initial=new HashMap<String,Map<String,String>>();master.forEach(row->initial.put(row.get("ACCOUNT-ID"),row));
        for(var row:after){var old=initial.get(row.get("ACCOUNT-ID"));if(old==null||expected.get(row.get("ACCOUNT-ID")).compareTo(new BigDecimal(row.get("BALANCE")))!=0)reconciled=false;else for(String field:List.of("CUSTOMER-ID","FULL-NAME","EMAIL","ADDRESS","STATUS"))if(!old.get(field).equals(row.get(field)))reconciled=false;}
        atomic(dir.resolve("ack.dat"),ack.encode(outcomes));atomic(dir.resolve("master-after.dat"),accounts.encode(after));
        var report=Map.of("applied",applied,"rejected",rejected,"records",input.size(),"reconciled",reconciled,"perRecordTransactions",true,"scope","File-backed local batch simulator; not z/OS, CICS, VSAM or a COBOL runtime");write(dir.resolve("report.json"),report);
        control.put("status",reconciled?(rejected>0?"COMPLETED_WITH_REJECTS":"COMPLETED"):"RECONCILIATION_FAILED");control.put("report",report);event(control,"Wrote acknowledgement and after-master files; reconciled="+reconciled);write(dir.resolve("control.json"),control);return detail(id);
    }
    public List<Map<String,Object>> list()throws IOException{
        var results=new ArrayList<Map<String,Object>>();try(var dirs=Files.list(root)){for(Path dir:dirs.filter(Files::isDirectory).toList())if(!Files.isSymbolicLink(dir)&&Files.exists(dir.resolve("control.json"))){var c=read(dir.resolve("control.json"));results.add(Map.of("batchId",c.get("batchId"),"runId",c.get("runId"),"status",c.get("status"),"scenario",c.get("scenario"),"createdAt",c.get("createdAt")));}}
        results.sort(Comparator.comparing((Map<String,Object> r)->r.get("createdAt").toString()).reversed());return results.stream().limit(50).toList();
    }
    public Map<String,Object> detail(String id)throws IOException{
        Path dir=directory(id);var c=control(id);c.put("files",FILES.stream().filter(name->Files.exists(dir.resolve(name))).sorted().toList());
        c.put("masterPreview",accounts.decode(bytes(dir.resolve("master-before.dat"))).stream().limit(4).toList());
        try{c.put("transactionPreview",transactions.decode(bytes(dir.resolve("transactions.dat"))).stream().limit(6).toList());}catch(IllegalArgumentException e){c.put("transactionPreview",List.of());c.put("previewError",e.getMessage());}
        if(Files.exists(dir.resolve("ack.dat")))c.put("ackPreview",ack.decode(bytes(dir.resolve("ack.dat"))).stream().limit(6).toList());
        return c;
    }
    public byte[] file(String id,String name)throws IOException{if(!FILES.contains(name))throw new ApiErrors.Problem(404,"Artifact not available");Path path=directory(id).resolve(name);if(!Files.exists(path))throw new ApiErrors.Problem(404,"Artifact not yet created");return bytes(path);}
    private Path directory(String id){if(id==null||!id.matches("[a-fA-F0-9-]{36}"))throw new ApiErrors.Problem(400,"Use a UUID batch ID");Path dir=root.resolve(id).normalize();if(!dir.startsWith(root)||Files.isSymbolicLink(dir))throw new ApiErrors.Problem(400,"Invalid demo path");return dir;}
    private Map<String,Object> control(String id)throws IOException{Path path=directory(id).resolve("control.json");if(!Files.exists(path))throw new ApiErrors.Problem(404,"Batch not found");return read(path);}
    private List<Map<String,String>> master(Bundle data){var people=new HashMap<String,Customer>();data.customers().forEach(c->people.put(c.id(),c));return data.accounts().stream().map(a->{var c=people.get(a.customerId());return Map.of("CUSTOMER-ID",c.id(),"ACCOUNT-ID",a.id(),"FULL-NAME",c.fullName(),"EMAIL",c.email(),"ADDRESS",c.address(),"BALANCE",a.balance().toPlainString(),"STATUS",a.status());}).toList();}
    private Map<String,String> transaction(String id,String from,String to,String operation,BigDecimal amount){return Map.of("TRANSACTION-ID",id,"FROM-ACCOUNT",from,"TO-ACCOUNT",to,"OPERATION",operation,"AMOUNT",amount.toPlainString());}
    private BigDecimal total(List<Map<String,String>> rows){return rows.stream().map(r->new BigDecimal(r.get("AMOUNT"))).reduce(BigDecimal.ZERO,BigDecimal::add);}
    @SuppressWarnings("unchecked") private void event(Map<String,Object> c,String text){((List<String>)c.get("events")).add(java.time.Instant.now()+" "+text);}
    @SuppressWarnings("unchecked") private Map<String,Object> read(Path p)throws IOException{return json.readValue(bytes(p),LinkedHashMap.class);}
    private byte[] bytes(Path p)throws IOException{if(Files.isSymbolicLink(p)||Files.size(p)>2_000_000)throw new IOException("Invalid demo file");return Files.readAllBytes(p);}
    private void write(Path p,Object value)throws IOException{atomic(p,json.writerWithDefaultPrettyPrinter().writeValueAsBytes(value));}
    private void atomic(Path p,byte[] value)throws IOException{Path temp=p.resolveSibling(p.getFileName()+"."+UUID.randomUUID()+".tmp");Files.write(temp,value,StandardOpenOption.CREATE_NEW);try{Files.move(temp,p,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException e){Files.move(temp,p,StandardCopyOption.REPLACE_EXISTING);}}
    private String hash(byte[] data){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));}catch(Exception e){throw new IllegalStateException(e);}}
}
