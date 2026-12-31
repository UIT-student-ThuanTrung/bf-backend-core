import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

// Standalone onboarding helper; never added to a Backend source set.
class GenerateLocalKeys {
    static final SecureRandom RANDOM = new SecureRandom();
    static String token() { byte[] b=new byte[32]; RANDOM.nextBytes(b); return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    static void pem(Path path,String kind,byte[] value) throws Exception {
        Files.writeString(path,"-----BEGIN "+kind+"-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(value)+"\n-----END "+kind+"-----\n");
    }
    static String digest(String value) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII))); }
    static String q(String value) { return "\""+value+"\""; }
    static String grant(Properties secrets,String id,String caller,String audience,String action,String scopes) throws Exception {
        return "{\"credentialId\":"+q(id)+",\"verifier\":"+q(digest(secrets.getProperty(id)))+",\"serviceId\":"+q(caller)
            +",\"audience\":"+q(audience)+",\"environment\":\"team-local\",\"actions\":["+action+"]"
            +",\"allowedScopes\":"+scopes+",\"grantRevision\":\"team-local-v1\",\"enabled\":true,\"notBefore\":"
            +q(Instant.now().minusSeconds(60).toString())+",\"expiresAt\":"+q(Instant.now().plus(7,ChronoUnit.DAYS).toString())+"}";
    }
    public static void main(String[] args) throws Exception {
        Path root=Path.of(args[0]); Files.createDirectories(root);
        Path tokenFile=root.resolve("tokens.properties"); Properties tokens=new Properties();
        String[] ids={"gateway-access","recipe-access","table-access","order-catalog","order-kitchen","order-recipe","recipe-catalog-owner","recipe-catalog-product"};
        if(Files.exists(tokenFile)) { try(var in=Files.newInputStream(tokenFile)){tokens.load(in);} }
        else {
            if(Files.exists(root.resolve("jwt-private.pem"))) throw new IllegalStateException("Incomplete state; refusing key rotation");
            var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);var keys=gen.generateKeyPair();
            pem(root.resolve("jwt-private.pem"),"PRIVATE KEY",keys.getPrivate().getEncoded());
            pem(root.resolve("jwt-public.pem"),"PUBLIC KEY",keys.getPublic().getEncoded());
            byte[] mfa=new byte[32]; RANDOM.nextBytes(mfa);
            Files.writeString(root.resolve("mfa-keyset.json"),"{\"activeKeyId\":\"local-v1\",\"keys\":{\"local-v1\":\""+Base64.getEncoder().encodeToString(mfa)+"\"}}\n");
            for(String id:ids)tokens.setProperty(id,token());
            try(var out=Files.newOutputStream(tokenFile,StandardOpenOption.CREATE_NEW)){tokens.store(out,"Per-machine local only; never share .state");}
        }
        for(String id:ids) if(tokens.getProperty(id)==null)throw new IllegalStateException("Incomplete token state");
        Map<String,String> props=new LinkedHashMap<>();
        props.put("api-gateway","access.verify.credential="+tokens.getProperty("gateway-access"));
        props.put("table-service","access.verify.credential="+tokens.getProperty("table-access"));
        props.put("recipe-service","access.verify.credential="+tokens.getProperty("recipe-access")+"\nrecipe.references.catalog-service-credential="+tokens.getProperty("recipe-catalog-owner")+"\nrecipe.catalog.product-reference.credential="+tokens.getProperty("recipe-catalog-product"));
        props.put("order-service","order.dependencies.catalog.service-credential="+tokens.getProperty("order-catalog")+"\norder.dependencies.kitchen.service-credential="+tokens.getProperty("order-kitchen")+"\norder.dependencies.recipe.service-credential="+tokens.getProperty("order-recipe"));
        for(String s:List.of("auth-service","catalog-service","kitchen-service","cashflow-service","inventory-service","ai-service"))props.put(s,"");
        for(var p:props.entrySet())Files.writeString(root.resolve(p.getKey()+".properties"),p.getValue()+"\n");
        String scope="[]",tenantScope="[]";
        if(args.length==3){
            String t=UUID.fromString(args[1]).toString(),b=UUID.fromString(args[2]).toString();
            if(!t.equals(args[1])||!b.equals(args[2]))throw new IllegalArgumentException("Canonical local tenant/branch UUID required");
            scope="[{\"tenantId\":"+q(t)+",\"branchId\":"+q(b)+"}]";
            tenantScope="[{\"scopeType\":\"TENANT_ONLY\",\"tenantId\":"+q(t)+"}]";
        }
        Map<String,List<String>> bundles=new LinkedHashMap<>();
        var access=new ArrayList<String>();
        for(var pair:List.of(new String[]{"gateway-access","api-gateway"},new String[]{"recipe-access","recipe-service"},new String[]{"table-access","table-service"}))
            access.add(grant(tokens,pair[0],pair[1],"auth-service",q("ACCESS_VERIFY"),"[]"));
        bundles.put("auth-service",access);
        bundles.put("catalog-service",args.length==3?List.of(
            grant(tokens,"order-catalog","order-service","catalog-service",q("CATALOG_SALES_QUOTE"),scope),
            grant(tokens,"recipe-catalog-owner","recipe-service","catalog-service",q("CATALOG_RECIPE_OWNER_READ"),scope)):List.of());
        bundles.put("catalog-product",args.length==3?List.of(grant(tokens,"recipe-catalog-product","recipe-service","catalog-service",q("CATALOG_RECIPE_PRODUCT_REFERENCE_READ"),tenantScope)):List.of());
        bundles.put("kitchen-service",args.length==3?List.of(grant(tokens,"order-kitchen","order-service","kitchen-service",q("KITCHEN_ROUTE_RESOLVE")+","+q("KITCHEN_TICKET_RECEIVE_DINE_IN")+","+q("KITCHEN_TICKET_RECEIVE_TAKEAWAY"),scope)):List.of());
        bundles.put("recipe-service",args.length==3?List.of(grant(tokens,"order-recipe","order-service","recipe-service",q("RECIPE_ORDER_REFERENCE_READ"),scope)):List.of());
        // .json templates have a fixed grant expiry. Refreshing the bundle does not extend credentials.
        for(var bundle:bundles.entrySet())Files.writeString(root.resolve("definition-"+bundle.getKey()+".json"),"["+String.join(",",bundle.getValue())+"]\n");
        Files.createDirectories(root.resolve("attachments"));
        System.out.println("Local keys and purpose-specific credential definitions ready. Secret values are not printed.");
    }
}
