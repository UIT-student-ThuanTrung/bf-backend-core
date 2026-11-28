package com.bf.recipe.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.CompletionStage;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
public class AccessVerificationClient {
    public static class Denied extends RuntimeException {
        private final int status;
        public Denied(int status) { super("Access verification rejected");this.status=status; }
        public int status() { return status; }
    }
    private final String uri;
    private final String credential;
    private final boolean qa;
    private final Semaphore capacity=new Semaphore(16);
    private final ThreadPoolExecutor executor=new ThreadPoolExecutor(4,8,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32),
        runnable->{Thread thread=new Thread(runnable,"access-verify-io");thread.setDaemon(true);return thread;},new ThreadPoolExecutor.AbortPolicy());
    private final HttpClient client=HttpClient.newBuilder().executor(executor).connectTimeout(Duration.ofMillis(100)).build();
    private final ObjectMapper json=new ObjectMapper();
    public AccessVerificationClient(@Value("${access.verify.uri:}") String uri,@Value("${access.verify.credential:}") String credential,
                                    @Value("${bf.service-trust.allow-loopback-http:false}") boolean qa) {
        this.uri=uri;this.credential=credential;this.qa=qa;
    }
    public long verifyUntil(String token,String method,String path) {
        long started=System.nanoTime();
        if(!capacity.tryAcquire()) throw new Denied(503);
        try {
            URI endpoint=URI.create(uri);
            boolean local=qa && System.getenv("BF_QA_RUN_ID")!=null && System.getenv("BF_QA_RUN_ID").matches("[a-f0-9]{32}")
                && Set.of("127.0.0.1","localhost","::1","[::1]").contains(endpoint.getHost());
            if((!"https".equals(endpoint.getScheme()) && !local) || endpoint.getUserInfo()!=null || endpoint.getQuery()!=null
                || endpoint.getFragment()!=null || !credential.matches("[A-Za-z0-9_-]{43}")) throw new Denied(503);
            String body=json.writeValueAsString(Map.of("credential",token,"method",method,"path",path,"profile","RECIPE"));
            var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofMillis(650)).header("Authorization","Bearer "+credential)
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var pending=client.sendAsync(request,info->new LimitedBody());
            HttpResponse<String> response;
            try { response=pending.get(650,TimeUnit.MILLISECONDS); }
            finally { if(!pending.isDone())pending.cancel(true); }
            if(response.statusCode()!=200) throw new Denied(response.statusCode()==401||response.statusCode()==403?response.statusCode():503);
            if(response.body().length()>8192) throw new Denied(503);
            var decision=json.readTree(response.body());long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
            long valid=decision.path("validForMillis").asLong();
            acceptDecision(decision.path("credentialDigest").asText(),decision.path("contextDigest").asText(),valid,token,method,path,elapsed);
            return started+TimeUnit.MILLISECONDS.toNanos(valid);

        } catch(Denied e) { throw e; }
        catch(InterruptedException e) { Thread.currentThread().interrupt();throw new Denied(503); }
        catch(Exception e) { throw new Denied(503); }
        finally { capacity.release(); }
    }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<String> {
        private final HttpResponse.BodySubscriber<String> delegate=HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        private Flow.Subscription subscription;
        private long received;
        @Override public CompletionStage<String> getBody(){return delegate.getBody();}
        @Override public void onSubscribe(Flow.Subscription value){subscription=value;delegate.onSubscribe(value);}
        @Override public void onNext(List<ByteBuffer> buffers){
            for(ByteBuffer buffer:buffers)received+=buffer.remaining();
            if(received>8192){subscription.cancel();delegate.onError(new IOException("Verification response exceeds limit"));return;}
            delegate.onNext(buffers);
        }
        @Override public void onError(Throwable failure){delegate.onError(failure);}
        @Override public void onComplete(){delegate.onComplete();}
    }
    static void acceptDecision(String tokenDigest,String contextDigest,long valid,String token,String method,String path,long elapsed) {
        if(!digest(token).equals(tokenDigest) || !digest(method+"\n"+path+"\nRECIPE").equals(contextDigest)
            || valid<=elapsed || valid>1000 || elapsed>=750 || elapsed<0) throw new Denied(503);
    }
    static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(Exception e) { throw new IllegalStateException("Digest unavailable"); }
    }
    @PreDestroy public void close() { client.shutdownNow();executor.shutdownNow(); }
}
