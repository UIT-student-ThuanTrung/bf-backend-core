package com.bf.catalog.evidence;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;

/** Restricted, bounded BF_US18_CANON_V2 profile. Does not change Recipe binding bytes. */
public final class EvidenceJson {
    public static final int MAX_BYTES=1048576;
    static final ObjectMapper JSON=new ObjectMapper(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16).maxStringLength(1024).maxNumberLength(1024).build()).build());
    // Stored envelopes contain canonicalJson strings larger than a metadata leaf.
    private static final ObjectMapper STORED=new ObjectMapper();
    private EvidenceJson() {}
    public static ObjectNode parse(byte[] bytes) {
        try {
            if(bytes.length>MAX_BYTES) throw new EvidenceFailure(422,"RESOURCE_LIMIT");
            var p=JSON.createParser(bytes);var n=JSON.readTree(p);
            if(!(n instanceof ObjectNode o)||p.nextToken()!=null) throw new EvidenceFailure(400,"INVALID_SCHEMA");
            canonical(o);return o;
        } catch(EvidenceFailure e){throw e;}
        catch(com.fasterxml.jackson.core.exc.StreamConstraintsException e){throw new EvidenceFailure(422,"RESOURCE_LIMIT");}
        catch(Exception e){throw new EvidenceFailure(400,"INVALID_SCHEMA");}
    }
    static ObjectNode object(){return JSON.createObjectNode();}
    static ObjectNode stored(String s){try{return (ObjectNode)STORED.readTree(s);}catch(Exception e){throw new IllegalStateException("Stored evidence invalid",e);}}
    static Map<String,Object> wire(ObjectNode n){return STORED.convertValue(n,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});}
    static String time(Instant t){return new DateTimeFormatterBuilder().appendInstant(9).toFormatter().format(t);}
    public static String hash(String domain,String canonical) {
        try {var d=MessageDigest.getInstance("SHA-256");d.update(("BF:US18:"+domain+":1\n").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public static UUID uuid(String s){try{var id=UUID.fromString(s);if(!id.toString().equals(s))throw new IllegalArgumentException();return id;}
        catch(Exception e){throw new EvidenceFailure(400,"CANONICAL_FORM_INVALID");}}
    static UUID id(ObjectNode n,String field){if(!n.path(field).isTextual())throw new EvidenceFailure(400,"INVALID_SCHEMA");return uuid(n.path(field).textValue());}
    static String digest(ObjectNode n,String field){var x=n.path(field);if(!x.isTextual()||!x.textValue().matches("[0-9a-f]{64}"))throw new EvidenceFailure(400,"INVALID_SCHEMA");return x.textValue();}
    static void fields(ObjectNode n,String... names){
        var expected=Set.of(names);var actual=new HashSet<String>();n.fieldNames().forEachRemaining(actual::add);
        if(!actual.equals(expected))throw new EvidenceFailure(400,"INVALID_SCHEMA");
    }
    static void version(ObjectNode n){if(!n.path("schemaVersion").isInt()||n.path("schemaVersion").intValue()!=1)throw new EvidenceFailure(400,"INVALID_SCHEMA");}
    public static String canonical(JsonNode n){var out=new StringBuilder();encode(n,out,0,new int[]{0});
        String s=out.toString();if(s.getBytes(StandardCharsets.UTF_8).length>MAX_BYTES)throw new EvidenceFailure(422,"RESOURCE_LIMIT");return s;}
    private static void encode(JsonNode n,StringBuilder out,int depth,int[] elements){
        if(depth>16||++elements[0]>4096)throw new EvidenceFailure(422,"RESOURCE_LIMIT");
        if(n.isObject()){
            out.append('{');var keys=new TreeSet<String>();n.fieldNames().forEachRemaining(keys::add);boolean first=true;
            for(var k:keys){if(!first)out.append(',');first=false;string(k,out);out.append(':');encode(n.get(k),out,depth+1,elements);}out.append('}');
        }else if(n.isArray()){
            out.append('[');boolean first=true;for(var v:n){if(!first)out.append(',');first=false;encode(v,out,depth+1,elements);}out.append(']');
        }else if(n.isTextual())string(n.textValue(),out);
        else if(n.isNull()||n.isBoolean()||(n.isIntegralNumber()&&n.canConvertToInt()))out.append(n.toString());
        else throw new EvidenceFailure(400,"CANONICAL_FORM_INVALID");
        if(out.length()>MAX_BYTES)throw new EvidenceFailure(422,"RESOURCE_LIMIT");
    }
    private static void string(String s,StringBuilder out){
        if(s.length()>1024||s.getBytes(StandardCharsets.UTF_8).length>1024)throw new EvidenceFailure(422,"RESOURCE_LIMIT");
        for(int i=0;i<s.length();i++){char c=s.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=s.length()||!Character.isLowSurrogate(s.charAt(i)))throw new EvidenceFailure(400,"CANONICAL_FORM_INVALID");}
            else if(Character.isLowSurrogate(c))throw new EvidenceFailure(400,"CANONICAL_FORM_INVALID");}
        try{out.append(JSON.writeValueAsString(s));}catch(Exception e){throw new EvidenceFailure(400,"CANONICAL_FORM_INVALID");}
    }
}
