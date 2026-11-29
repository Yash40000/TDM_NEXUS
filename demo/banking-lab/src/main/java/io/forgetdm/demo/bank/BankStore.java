package io.forgetdm.demo.bank;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import static io.forgetdm.demo.bank.Models.*;
import static io.forgetdm.demo.bank.ApiErrors.*;

@Service @ConditionalOnProperty(name="lab.mode",havingValue="bank")
public class BankStore {
    private final JdbcTemplate db; private final TransactionTemplate tx; private final ObjectMapper json;
    public BankStore(JdbcTemplate db, org.springframework.transaction.PlatformTransactionManager manager,ObjectMapper json) {
        this.db=db;this.tx=new TransactionTemplate(manager);this.json=json;
        for(String env:List.of("SOURCE","QA")){
            for(String system:List.of("CORE","CARDS","DIGITAL"))db.execute("CREATE SCHEMA IF NOT EXISTS "+env+"_"+system);
            String core=env+"_CORE",cards=env+"_CARDS",digital=env+"_DIGITAL";
            db.execute("CREATE TABLE IF NOT EXISTS "+core+".CUSTOMERS(ID VARCHAR(80) PRIMARY KEY,FIRST_NAME VARCHAR(120),LAST_NAME VARCHAR(120),FULL_NAME VARCHAR(250),EMAIL VARCHAR(250),PHONE VARCHAR(80),ADDRESS VARCHAR(600),CITY VARCHAR(120),STATE VARCHAR(50),POSTAL VARCHAR(20),COUNTRY VARCHAR(10),STATUS VARCHAR(20),PROVENANCE VARCHAR(20))");
            db.execute("CREATE TABLE IF NOT EXISTS "+core+".ACCOUNTS(ID VARCHAR(80) PRIMARY KEY,CUSTOMER_ID VARCHAR(80) NOT NULL REFERENCES "+core+".CUSTOMERS(ID),PRODUCT VARCHAR(20),BALANCE DECIMAL(18,2) CHECK(BALANCE>=0),CURRENCY VARCHAR(3),STATUS VARCHAR(20),UNIQUE(ID,CUSTOMER_ID))");
            db.execute("CREATE TABLE IF NOT EXISTS "+cards+".CARDS(ID VARCHAR(80) PRIMARY KEY,ACCOUNT_ID VARCHAR(80),CUSTOMER_ID VARCHAR(80),HOLDER_NAME VARCHAR(250),LAST_FOUR VARCHAR(4),STATUS VARCHAR(20),FOREIGN KEY(ACCOUNT_ID,CUSTOMER_ID) REFERENCES "+core+".ACCOUNTS(ID,CUSTOMER_ID))");
            db.execute("CREATE TABLE IF NOT EXISTS "+digital+".PROFILES(ID VARCHAR(80) PRIMARY KEY,CUSTOMER_ID VARCHAR(80) NOT NULL REFERENCES "+core+".CUSTOMERS(ID),DISPLAY_NAME VARCHAR(250),EMAIL VARCHAR(250),ADDRESS VARCHAR(600))");
            db.execute("CREATE TABLE IF NOT EXISTS "+core+".LOANS(ID VARCHAR(80) PRIMARY KEY,CUSTOMER_ID VARCHAR(80) NOT NULL REFERENCES "+core+".CUSTOMERS(ID),PRINCIPAL DECIMAL(18,2),STATUS VARCHAR(20))");
        }
        db.execute("CREATE TABLE IF NOT EXISTS PUBLIC.LAB_IMPORTS(ID VARCHAR(100) PRIMARY KEY,FINGERPRINT VARCHAR(64),ROW_COUNT INT)");
        db.execute("CREATE TABLE IF NOT EXISTS QA_CORE.TRANSACTIONS(ID VARCHAR(100) PRIMARY KEY,ACCOUNT_ID VARCHAR(80) REFERENCES QA_CORE.ACCOUNTS(ID),DESTINATION_ID VARCHAR(80),AMOUNT DECIMAL(18,2),OPERATION VARCHAR(20),CREATED_AT TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        if(db.queryForObject("SELECT COUNT(*) FROM SOURCE_CORE.CUSTOMERS",Integer.class)==0){
            tx.executeWithoutResult(t->{var f=new NexusDataFactory();insert("SOURCE",f.generate(30,701,"SRC-A","ACTIVE","STANDARD"));insert("SOURCE",f.generate(10,702,"SRC-F","FAILED","STANDARD"));});
        }
        db.execute("CREATE USER IF NOT EXISTS BANK_READER PASSWORD 'fictional-bank-reader'");
        for(String schema:List.of("SOURCE_CORE","SOURCE_CARDS","SOURCE_DIGITAL"))db.execute("GRANT SELECT ON SCHEMA "+schema+" TO BANK_READER");
        db.execute("CREATE USER IF NOT EXISTS BANK_QA PASSWORD 'fictional-bank-qa'");
        for(String schema:List.of("QA_CORE","QA_CARDS","QA_DIGITAL"))db.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON SCHEMA "+schema+" TO BANK_QA");
    }
    public synchronized Map<String,Object> importQa(ImportRequest r){
        if(r==null||r.runId()==null || !r.runId().matches("[A-Za-z0-9_-]{1,100}") || r.data()==null || r.data().customers()==null || r.data().customers().size()>500)throw new Problem(400,"A run ID and at most 500 connected customers are required");
        DemoStudio.validate(r.data(),r.data().customers().size());
        String hash=hash(r.data());
        return tx.execute(t->{var existing=db.queryForList("SELECT FINGERPRINT,ROW_COUNT FROM PUBLIC.LAB_IMPORTS WHERE ID=?",r.runId());
            if(!existing.isEmpty()){if(!hash.equals(existing.get(0).get("FINGERPRINT")))throw new Problem(409,"Run ID already used with different data");return Map.of("replayed",true,"customers",existing.get(0).get("ROW_COUNT"),"runId",r.runId());}
            if(db.queryForObject("SELECT COUNT(*) FROM QA_CORE.CUSTOMERS",Integer.class)+r.data().customers().size()>500)throw new Problem(409,"QA limit is 500 customers. Reset fictional QA before another large run.");
            insert("QA",r.data()); db.update("INSERT INTO PUBLIC.LAB_IMPORTS VALUES(?,?,?)",r.runId(),hash,r.data().customers().size());
            return Map.of("replayed",false,"customers",r.data().customers().size(),"runId",r.runId());});
    }
    private void insert(String env,Bundle b){
        for(var c:b.customers())db.update("INSERT INTO "+env+"_CORE.CUSTOMERS VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",c.id(),c.firstName(),c.lastName(),c.fullName(),c.email(),c.phone(),c.address(),c.city(),c.state(),c.postal(),c.country(),c.status(),env.equals("SOURCE")?"FIXTURE":c.provenance());
        for(var a:b.accounts())db.update("INSERT INTO "+env+"_CORE.ACCOUNTS VALUES(?,?,?,?,?,?)",a.id(),a.customerId(),a.product(),a.balance(),a.currency(),a.status());
        for(var c:b.cards())db.update("INSERT INTO "+env+"_CARDS.CARDS VALUES(?,?,?,?,?,?)",c.id(),c.accountId(),c.customerId(),c.holderName(),c.lastFour(),c.status());
        for(var p:b.profiles())db.update("INSERT INTO "+env+"_DIGITAL.PROFILES VALUES(?,?,?,?,?)",p.id(),p.customerId(),p.displayName(),p.email(),p.address());
        for(var l:b.loans())db.update("INSERT INTO "+env+"_CORE.LOANS VALUES(?,?,?,?)",l.id(),l.customerId(),l.principal(),l.status());
    }
    public Bundle read(String env,String status,int limit){
        env=environment(env);if(limit<1||limit>500)throw new Problem(400,"Count must be between 1 and 500");
        final String e=env;
        List<Customer> customers=db.query("SELECT * FROM "+e+"_CORE.CUSTOMERS WHERE (?='ALL' OR STATUS=?) ORDER BY ID LIMIT ?",(r,n)->new Customer(r.getString("ID"),r.getString("FIRST_NAME"),r.getString("LAST_NAME"),r.getString("FULL_NAME"),r.getString("EMAIL"),r.getString("PHONE"),r.getString("ADDRESS"),r.getString("CITY"),r.getString("STATE"),r.getString("POSTAL"),r.getString("COUNTRY"),r.getString("STATUS"),r.getString("PROVENANCE")),status,status,limit);
        List<Account> accounts=new ArrayList<>();List<Card> cards=new ArrayList<>();List<Profile> profiles=new ArrayList<>();List<Loan> loans=new ArrayList<>();
        for(var c:customers){
            accounts.addAll(db.query("SELECT * FROM "+e+"_CORE.ACCOUNTS WHERE CUSTOMER_ID=? ORDER BY ID",(r,n)->new Account(r.getString("ID"),r.getString("CUSTOMER_ID"),r.getString("PRODUCT"),r.getBigDecimal("BALANCE"),r.getString("CURRENCY"),r.getString("STATUS")),c.id()));
            cards.addAll(db.query("SELECT * FROM "+e+"_CARDS.CARDS WHERE CUSTOMER_ID=?",(r,n)->new Card(r.getString("ID"),r.getString("ACCOUNT_ID"),r.getString("CUSTOMER_ID"),r.getString("HOLDER_NAME"),r.getString("LAST_FOUR"),r.getString("STATUS")),c.id()));
            profiles.addAll(db.query("SELECT * FROM "+e+"_DIGITAL.PROFILES WHERE CUSTOMER_ID=?",(r,n)->new Profile(r.getString("ID"),r.getString("CUSTOMER_ID"),r.getString("DISPLAY_NAME"),r.getString("EMAIL"),r.getString("ADDRESS")),c.id()));
            loans.addAll(db.query("SELECT * FROM "+e+"_CORE.LOANS WHERE CUSTOMER_ID=?",(r,n)->new Loan(r.getString("ID"),r.getString("CUSTOMER_ID"),r.getBigDecimal("PRINCIPAL"),r.getString("STATUS")),c.id()));
        }return new Bundle(customers,accounts,cards,profiles,loans);
    }
    public Map<String,Object> summary(){var out=new LinkedHashMap<String,Object>();for(String e:List.of("SOURCE","QA")){var counts=new LinkedHashMap<String,Object>();for(String table:List.of("CORE.CUSTOMERS","CORE.ACCOUNTS","CARDS.CARDS","DIGITAL.PROFILES","CORE.LOANS"))counts.put(table,db.queryForObject("SELECT COUNT(*) FROM "+e+"_"+table,Integer.class));out.put(e,counts);}return out;}
    public synchronized Map<String,Object> transact(String operation,MoneyRequest r){
        if(operation.equals("withdraw")&&r.destinationId()!=null)throw new Problem(400,"Withdrawals must not specify a destination");
        if(!List.of("withdraw","transfer").contains(operation)||r.requestId()==null||!r.requestId().matches("[A-Za-z0-9_-]{1,100}")||r.amount()==null||r.amount().signum()<=0||r.amount().scale()>2||r.amount().compareTo(new BigDecimal("1000000"))>0)throw new Problem(400,"Use a positive amount with at most two decimals and a request ID");
        return tx.execute(t->{var old=db.queryForList("SELECT * FROM QA_CORE.TRANSACTIONS WHERE ID=?",r.requestId());
            if(!old.isEmpty()){var x=old.get(0);if(!Objects.equals(x.get("ACCOUNT_ID"),r.accountId())||!Objects.equals(x.get("DESTINATION_ID"),r.destinationId())||((BigDecimal)x.get("AMOUNT")).compareTo(r.amount())!=0||!operation.equals(x.get("OPERATION")))throw new Problem(409,"Idempotency key reused with different transaction");return Map.of("status","COMPLETED","replayed",true,"requestId",r.requestId());}
            var a=account(r.accountId());if(!a.get("STATUS").equals("ACTIVE"))throw new Problem(409,"Account is frozen");
            if(((BigDecimal)a.get("BALANCE")).compareTo(r.amount())<0)throw new Problem(409,"Insufficient funds");
            if(operation.equals("transfer")){if(Objects.equals(r.accountId(),r.destinationId()))throw new Problem(400,"Select a different destination account");var b=account(r.destinationId());if(!b.get("STATUS").equals("ACTIVE")||!b.get("CURRENCY").equals(a.get("CURRENCY")))throw new Problem(409,"Destination account must be active with the same currency");db.update("UPDATE QA_CORE.ACCOUNTS SET BALANCE=BALANCE+? WHERE ID=?",r.amount(),r.destinationId());}
            db.update("UPDATE QA_CORE.ACCOUNTS SET BALANCE=BALANCE-? WHERE ID=?",r.amount(),r.accountId());
            db.update("INSERT INTO QA_CORE.TRANSACTIONS(ID,ACCOUNT_ID,DESTINATION_ID,AMOUNT,OPERATION) VALUES(?,?,?,?,?)",r.requestId(),r.accountId(),r.destinationId(),r.amount(),operation);
            return Map.of("status","COMPLETED","replayed",false,"requestId",r.requestId(),"balance",account(r.accountId()).get("BALANCE"));});
    }
    public Map<String,Object> account(String id){var rows=db.queryForList("SELECT * FROM QA_CORE.ACCOUNTS WHERE ID=? FOR UPDATE",id);if(rows.isEmpty())throw new Problem(404,"Account not found");return rows.get(0);}
    public List<Map<String,Object>> transactions(){return db.queryForList("SELECT * FROM QA_CORE.TRANSACTIONS ORDER BY CREATED_AT DESC LIMIT 100");}
    public synchronized Map<String,Object> reset(){return tx.execute(t->{db.update("DELETE FROM QA_CORE.TRANSACTIONS");for(String table:List.of("QA_DIGITAL.PROFILES","QA_CARDS.CARDS","QA_CORE.LOANS","QA_CORE.ACCOUNTS","QA_CORE.CUSTOMERS","PUBLIC.LAB_IMPORTS"))db.update("DELETE FROM "+table);return summary();});}
    private String environment(String env){if(!List.of("SOURCE","QA").contains(env))throw new Problem(400,"Environment must be SOURCE or QA");return env;}
    private String hash(Object x){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(x).getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
}
