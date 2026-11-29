package io.forgetdm.demo.bank;

import io.forgetdm.core.synth.Generators;
import io.forgetdm.core.mask.*;
import java.util.*;
import java.math.BigDecimal;
import static io.forgetdm.demo.bank.Models.*;

/** Calls the repository's production engine source; no cloned masking/generator implementation. */
public class NexusDataFactory {
    private final MaskingEngine masking=new MaskingEngine("fictional-local-demo-not-a-production-secret");
    public Bundle generate(int count, long seed, String namespace, String status, String scenario) {
        List<Customer> customers=new ArrayList<>(); List<Account> accounts=new ArrayList<>();
        List<Card> cards=new ArrayList<>(); List<Profile> profiles=new ArrayList<>(); List<Loan> loans=new ArrayList<>();
        Random rng=new Random(seed);
        for (int i=1;i<=count;i++) {
            String id=namespace+"-C"+i, first=value("FIRST_NAME","IN",null,i,rng),last=value("LAST_NAME","IN",null,i,rng);
            String full=first+" "+last, email=namespace.toLowerCase()+"."+i+"@example.test";
            String address=value("STREET_ADDRESS",null,null,i,rng);
            String city=value("CITY",null,null,i,rng), state=value("STATE",null,null,i,rng), postal=value("ZIP",null,null,i,rng);
            String complete=address+", "+city+", "+state+" "+postal+", US";
            customers.add(new Customer(id,first,last,full,email,value("PHONE","202","E164",i,rng),complete,city,state,postal,"US",status,"GENERATED"));
            BigDecimal balance=scenario.equals("ZERO_BALANCE")?BigDecimal.ZERO:scenario.equals("BOUNDARY")?new BigDecimal("100.00"):new BigDecimal(value("DECIMAL_RANGE","1000","9000",i,rng));
            accounts.add(new Account(namespace+"-A"+i,id,"CHECKING",balance,"USD",scenario.equals("BLOCKED_ACCOUNT")?"FROZEN":"ACTIVE"));
            accounts.add(new Account(namespace+"-S"+i,id,"SAVINGS",new BigDecimal("500.00"),"USD","ACTIVE"));
            cards.add(new Card(namespace+"-D"+i,namespace+"-A"+i,id,full,String.format("%04d",i%10000),status));
            profiles.add(new Profile(namespace+"-P"+i,id,full,email,complete));
            loans.add(new Loan(namespace+"-L"+i,id,new BigDecimal("25000.00"),"CURRENT"));
        }
        return new Bundle(customers,accounts,cards,profiles,loans);
    }
    private String value(String name,String p1,String p2,long row,Random r) { return Generators.of(name,p1,p2).apply(row,r); }
    public Bundle mask(Bundle source,long seed,String namespace) {
        MaskingEngine engine=masking.withSeed(Long.toString(seed));
        Map<String,Customer> people=new LinkedHashMap<>(); Map<String,String> ids=new HashMap<>();
        int index=0;
        for(Customer old:source.customers()) {
            int n=++index; String id=namespace+"-C"+n;ids.put(old.id(),id);
            MaskContext ctx=new MaskContext(n);ctx.row.put("address",old.address());
            String first=engine.mask(MaskFunction.FIRST_NAME,"person.first",old.firstName(),null,null,ctx);
            String last=engine.mask(MaskFunction.LAST_NAME,"person.last",old.lastName(),null,null,ctx);
            String address=engine.mask(MaskFunction.ADDRESS_US,"person.address",old.address(),"FULL","key=address",ctx);
            String city=engine.mask(MaskFunction.ADDRESS_US,"person.address",old.address(),"CITY","key=address",ctx);
            String state=engine.mask(MaskFunction.ADDRESS_US,"person.address",old.address(),"STATE","key=address",ctx);
            String zip=engine.mask(MaskFunction.ADDRESS_US,"person.address",old.address(),"ZIP","key=address",ctx);
            String phone=engine.mask(MaskFunction.PHONE,"person.phone",old.phone(),null,null,ctx);
            String email=engine.mask(MaskFunction.EMAIL,"person.email",old.email(),null,null,ctx);
            people.put(old.id(),new Customer(id,first,last,first+" "+last,email,phone,address,city,state,zip,"US",old.status(),"MASKED"));
        }
        Map<String,String> accountIds=new HashMap<>();List<Account> accounts=new ArrayList<>();int a=0;
        for(Account old:source.accounts()){String id=namespace+"-A"+(++a);accountIds.put(old.id(),id);accounts.add(new Account(id,ids.get(old.customerId()),old.product(),old.balance(),old.currency(),old.status()));}
        List<Card> cards=new ArrayList<>();int c=0;for(Card old:source.cards()){Customer p=people.get(old.customerId());cards.add(new Card(namespace+"-D"+(++c),accountIds.get(old.accountId()),p.id(),p.fullName(),old.lastFour(),old.status()));}
        List<Profile> profiles=new ArrayList<>();int p=0;for(Profile old:source.profiles()){Customer n=people.get(old.customerId());profiles.add(new Profile(namespace+"-P"+(++p),n.id(),n.fullName(),n.email(),n.address()));}
        List<Loan> loans=new ArrayList<>();int l=0;for(Loan old:source.loans())loans.add(new Loan(namespace+"-L"+(++l),ids.get(old.customerId()),old.principal(),old.status()));
        return new Bundle(new ArrayList<>(people.values()),accounts,cards,profiles,loans);
    }
    public static Bundle merge(Bundle a,Bundle b){return new Bundle(join(a.customers(),b.customers()),join(a.accounts(),b.accounts()),join(a.cards(),b.cards()),join(a.profiles(),b.profiles()),join(a.loans(),b.loans()));}
    private static <T> List<T> join(List<T>a,List<T>b){var out=new ArrayList<T>(a);out.addAll(b);return out;}
    public static Bundle empty(){return new Bundle(List.of(),List.of(),List.of(),List.of(),List.of());}
}
