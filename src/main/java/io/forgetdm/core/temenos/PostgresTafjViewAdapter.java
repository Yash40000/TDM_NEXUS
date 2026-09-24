package io.forgetdm.core.temenos;

import java.sql.*;
import java.util.*;
import java.util.regex.*;

/** Restricted PostgreSQL xpath projection support; unknown SQL stays unresolved. */
public final class PostgresTafjViewAdapter {
    public record View(String name, String definition, TemenosViewMappings.Proposal proposal) {}
    private PostgresTafjViewAdapter() {}
    public static List<View> inspect(Connection c, String schema, String table, String payload, String key) throws Exception {
        for (String id : List.of(schema, table, payload, key)) TemenosViewMappings.identifier(id);
        List<View> views = new ArrayList<>();
        String sql = "SELECT DISTINCT v.relname, pg_get_viewdef(v.oid,true) FROM pg_catalog.pg_class v JOIN pg_catalog.pg_namespace vn ON vn.oid=v.relnamespace JOIN pg_catalog.pg_rewrite r ON r.ev_class=v.oid JOIN pg_catalog.pg_depend d ON d.objid=r.oid AND d.classid='pg_catalog.pg_rewrite'::regclass JOIN pg_catalog.pg_class t ON t.oid=d.refobjid JOIN pg_catalog.pg_namespace tn ON tn.oid=t.relnamespace WHERE v.relkind='v' AND vn.nspname=? AND tn.nspname=? AND t.relname=? AND has_table_privilege(v.oid,'SELECT') ORDER BY v.relname LIMIT 21";
        try (var s = c.prepareStatement(sql)) {
            s.setString(1,schema); s.setString(2,schema); s.setString(3,table); s.setQueryTimeout(10);
            try (var r=s.executeQuery()) {
                while(r.next()) {
                    if (views.size()==20) throw new IllegalArgumentException("More than 20 dependent views; narrow the source scope");
                    String definition=r.getString(2);
                    if(definition.length()>TemenosViewMappings.MAX_TEXT) throw new IllegalArgumentException("View definition exceeds supported size");
                    views.add(new View(r.getString(1),definition,analyze(schema,table,payload,key,definition)));
                }
            }
        }
        return List.copyOf(views);
    }
    public static TemenosViewMappings.Proposal analyze(String schema,String table,String payload,String key,String sql) {
        // Convert only the exact built-in xpath scalar form. The existing parser still checks
        // the entire SELECT, source identity and unsupported projections. Never execute SQL.
        if(sql==null||sql.length()>TemenosViewMappings.MAX_TEXT)throw new IllegalArgumentException("Invalid view definition size");
        String identifier="(?:\"[^\"]{1,128}\"|[a-zA-Z][a-zA-Z0-9_$#]{0,127})";
        Pattern expression=Pattern.compile("(?is)\\(\\s*xpath\\(\\s*'(/row/c[0-9]+(?:\\[[1-9][0-9]*])?/text\\(\\))'(?:\\s*::text)?\\s*,\\s*("+identifier+")\\.("+identifier+")\\s*\\)\\s*\\)\\s*\\[1]\\s*::text");
        Matcher matcher=expression.matcher(sql); StringBuffer converted=new StringBuffer();
        while(matcher.find())matcher.appendReplacement(converted,Matcher.quoteReplacement("extractValue("+matcher.group(2)+"."+matcher.group(3)+", '"+matcher.group(1)+"')"));
        matcher.appendTail(converted);
        String body=converted.toString().strip(); if(body.endsWith(";"))body=body.substring(0,body.length()-1);
        // PostgreSQL identifiers fold lower; quoting bare identifiers outside literals preserves
        // their actual case for the Oracle-neutral parser's exact identity comparisons.
        body=quoteIdentifiers(body);
        return TemenosViewMappings.analyze(new TemenosViewMappings.Request(schema,table,payload,key,body));
    }
    private static String quoteIdentifiers(String sql) {
        StringBuilder out=new StringBuilder();
        for(int i=0;i<sql.length();) {
            char ch=sql.charAt(i);
            if(ch=='\''||ch=='"') { char quote=ch;out.append(ch);i++;while(i<sql.length()){char next=sql.charAt(i++);out.append(next);if(next==quote){if(i<sql.length()&&sql.charAt(i)==quote){out.append(sql.charAt(i++));}else break;}} }
            else if(Character.isLetter(ch)||ch=='_') {
                int start=i++;while(i<sql.length()&&(Character.isLetterOrDigit(sql.charAt(i))||"_$#".indexOf(sql.charAt(i))>=0))i++;
                String word=sql.substring(start,i);String lower=word.toLowerCase(Locale.ROOT);
                if(Set.of("select","from","as","extractvalue","extract").contains(lower))out.append(word);else out.append('"').append(lower).append('"');
            } else {out.append(ch);i++;}
        }
        return out.toString();
    }
}
