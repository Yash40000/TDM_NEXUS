package io.forgetdm.demo.bank;

import io.forgetdm.core.copybook.*;
import io.forgetdm.core.copybook.codec.*;
import java.math.BigDecimal;
import java.nio.charset.*;
import java.util.*;
import java.io.*;

/** Strict demo boundary around the actual Nexus copybook codecs. FB: no newline or RDW. */
public final class LegacyFileCodec {
    private final RecordCodec codec;private final byte[] template;private final String source;
    public LegacyFileCodec(String name){
        if(!Set.of("account","transaction","ack").contains(name))throw new IllegalArgumentException("Unknown demo copybook");
        try(var input=getClass().getResourceAsStream("/mainframe/"+name+".cpy")){if(input==null)throw new IllegalStateException("Copybook missing");source=new String(input.readAllBytes(),StandardCharsets.US_ASCII);}catch(IOException e){throw new IllegalStateException(e);}
        var record=CopybookParser.parse(source).primaryRecord();codec=new RecordCodec(record,new Ebcdic("Cp037"));template=new byte[record.length()];Arrays.fill(template,(byte)0x40);
        for(Field f:record.children())if(f.effectiveUsage()==Usage.COMP3){byte[] zero=PackedDecimal.encode(BigDecimal.ZERO,f.length(),f.picture().scale(),true);System.arraycopy(zero,0,template,f.offset(),zero.length);}
    }
    public int length(){return template.length;}public String copybook(){return source;}
    public byte[] encode(List<Map<String,String>> rows){
        var out=new ByteArrayOutputStream();var blank=codec.decode(template);
        for(var values:rows){
            if(!values.keySet().equals(blank.asMap().keySet()))throw new IllegalArgumentException("File fields must exactly match copybook");
            for(var f:blank.fields()){
                String value=Objects.requireNonNull(values.get(f.path()),"Missing value");
                if(f.numeric()){BigDecimal n=new BigDecimal(value).setScale(2,java.math.RoundingMode.UNNECESSARY);if(n.precision()>11)throw new IllegalArgumentException("Packed amount exceeds declared PIC");}
                else{var encoder=Charset.forName("Cp037").newEncoder();if(!encoder.canEncode(value)||value.getBytes(Charset.forName("Cp037")).length>f.length()||value.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Text does not fit the EBCDIC field: "+f.path());}
            }
            out.writeBytes(codec.encodeOverlay(blank,template,values));
        }return out.toByteArray();
    }
    public List<Map<String,String>> decode(byte[] bytes){
        if(bytes.length%length()!=0)throw new IllegalArgumentException("Truncated FB file: length is not a multiple of LRECL "+length());
        var result=new ArrayList<Map<String,String>>();
        for(int offset=0;offset<bytes.length;offset+=length()){
            byte[] row=Arrays.copyOfRange(bytes,offset,offset+length());
            // Core codec accepts some legacy noncanonical values; the demo rejects corrupt packed data.
            for(Field f:codec.record().children())if(f.effectiveUsage()==Usage.COMP3){for(int n=0;n<f.length()*2-1;n++){int v=row[f.offset()+n/2]&255;int digit=n%2==0?v>>>4:v&15;if(digit>9)throw new IllegalArgumentException("Invalid packed decimal digit");}int sign=row[f.offset()+f.length()-1]&15;if(!Set.of(10,11,12,13,14,15).contains(sign))throw new IllegalArgumentException("Invalid packed decimal sign");}
            var values=new LinkedHashMap<String,String>();codec.decode(row).asMap().forEach((k,v)->values.put(k,v.stripTrailing()));result.add(values);
        }return result;
    }
}
