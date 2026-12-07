package com.cs6650.consistency;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Assignment consistency scenarios against five real, isolated nodes. */
public final class ConsistencyProbe {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final List<String> nodes;
    private record Reply(int status, JsonNode body) {}
    public ConsistencyProbe() {
        String configured = System.getenv("TEST_NODE_URLS");
        if (configured == null) throw new IllegalArgumentException("Set TEST_NODE_URLS to five distinct private/local origins");
        nodes = Arrays.stream(configured.split(",")).map(String::trim).map(s -> s.replaceAll("/+$", "")).toList();
        if (nodes.size()!=5 || new HashSet<>(nodes).size()!=5) throw new IllegalArgumentException("Exactly five distinct nodes required");
        for (String n:nodes) {
            URI u=URI.create(n);
            require(List.of("http","https").contains(u.getScheme()) && u.getHost()!=null && u.getUserInfo()==null
                && u.getPath().isEmpty() && u.getQuery()==null && u.getFragment()==null, "Invalid node origin: "+n);
        }
    }
    private Reply request(int node,String path,Map<String,String> body) {
        CompletableFuture<HttpResponse<String>> pending=null;
        try {
            var b=HttpRequest.newBuilder(URI.create(nodes.get(node)+path)).timeout(Duration.ofSeconds(12));
            if(body!=null) b.header("Content-Type","application/json").PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            pending=client.sendAsync(b.build(),HttpResponse.BodyHandlers.ofString());
            var r=pending.get(15,TimeUnit.SECONDS);
            return new Reply(r.statusCode(),JSON.readTree(r.body()));
        } catch(Exception e) { if(pending!=null) pending.cancel(true); throw new RuntimeException("Node "+(node+1)+" "+path,e); }
    }
    private Reply write(int node,String key,String value) {
        Reply r=request(node,"/kv",Map.of("key",key,"value",value));
        require(r.status==201,"Write failed: "+r);return r;
    }
    private Reply read(int node,String key) { return request(node,"/local_read?key="+key,null); }
    private static void require(boolean ok,String message) { if(!ok) throw new AssertionError(message); }
    private static boolean matches(Reply r,Reply ack,String value) {
        return r.status==200 && r.body.path("value").asText().equals(value)
            && List.of("version","writer_id","operation_id").stream().allMatch(k -> r.body.path(k).equals(ack.body.path(k)));
    }
    private static String key() { return "consistency-"+UUID.randomUUID(); }
    private static void evidence(String test,Object details) {
        try { System.out.println(JSON.writeValueAsString(Map.of("case",test,"evidence",details))); }
        catch(Exception e) { throw new RuntimeException(e); }
    }
    public void leaderAfterAcknowledgement() {
        String k=key();Reply ack=write(0,k,"new");Reply r=request(0,"/kv?key="+k,null);
        require(matches(r,ack,"new"),"LF leader did not return acknowledged tuple: "+r);
        evidence("LF-1",Map.of("ack",ack.body,"read",r.body));
    }
    public void followersAfterAcknowledgement() {
        String k=key();Reply ack=write(0,k,"new");var reads=new ArrayList<JsonNode>();
        for(int n=1;n<5;n++) { Reply r=read(n,k);require(matches(r,ack,"new"),"LF follower "+n+" mismatched: "+r);reads.add(r.body); }
        evidence("LF-2",Map.of("ack",ack.body,"follower_reads",reads));
    }
    public void weakFollowerWindow() {
        String k=key();Reply ack=write(0,k,"new");long acknowledged=System.nanoTime();
        var pending=new ArrayList<CompletableFuture<Reply>>();
        for(int n=1;n<5;n++) {int node=n;pending.add(CompletableFuture.supplyAsync(() -> read(node,k)));}
        var early=pending.stream().map(CompletableFuture::join).toList();
        double elapsed=(System.nanoTime()-acknowledged)/1e6;
        require(elapsed<1000,"Early reads missed the required one-second window: "+elapsed+"ms");
        require(early.stream().anyMatch(r -> r.status==404 || (r.status==200 && r.body.path("version").asLong()<ack.body.path("version").asLong())),"No stale follower observed with W=1/R=1");
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);boolean converged=false;
        do {
            converged=true;for(int n=0;n<5;n++) converged &= matches(read(n,k),ack,"new");
            if(!converged) pause(50);
        } while(!converged && System.nanoTime()<deadline);
        require(converged,"W=1 followers did not eventually converge");
        evidence("LF-3",Map.of("ack",ack.body,"early_read_elapsed_ms",elapsed,"early_reads",early.stream().map(r -> Map.of("status",r.status,"body",r.body)).toList(),"all_nodes_converged",true));
    }
    public void leaderlessWindow() {
        int coordinator=new Random(42).nextInt(5);String k=key();write(coordinator,k,"old");
        long start=System.nanoTime();var pending=CompletableFuture.supplyAsync(() -> write(coordinator,k,"new"));
        var observations=new ArrayList<Map<String,Object>>();boolean oldWhilePending=false;
        long deadline=start+TimeUnit.SECONDS.toNanos(12);
        while(!pending.isDone() && System.nanoTime()<deadline) {
            var polls=new ArrayList<CompletableFuture<Reply>>();var ids=new ArrayList<Integer>();
            for(int n=0;n<5;n++) if(n!=coordinator) {int node=n;ids.add(n);polls.add(CompletableFuture.supplyAsync(() -> read(node,k)));}
            for(int i=0;i<polls.size();i++) {
                Reply r=polls.get(i).join();boolean beforeAck=!pending.isDone();
                if(beforeAck && r.status==200 && r.body.path("value").asText().equals("old")) oldWhilePending=true;
                observations.add(Map.of("node",ids.get(i)+1,"elapsed_ms",(System.nanoTime()-start)/1e6,"write_pending",beforeAck,"status",r.status,"body",r.body));
            }
            if(!pending.isDone()) pause(35);
        }
        Reply ack;
        try { ack=pending.get(15,TimeUnit.SECONDS); } catch(Exception e) {pending.cancel(true);throw new RuntimeException(e);}
        require(oldWhilePending,"No inconsistency observed while LL write was pending");
        for(int n=0;n<5;n++) require(matches(read(n,k),ack,"new"),"LL post-ack tuple mismatch at node "+(n+1));
        evidence("LL-1",Map.of("coordinator",coordinator+1,"ack",ack.body,"observations",observations,"all_nodes_match_after_ack",true));
    }
    private static void pause(long ms) {try {Thread.sleep(ms);} catch(InterruptedException e) {Thread.currentThread().interrupt();throw new RuntimeException(e);}}
    public static void main(String[] args) {
        var p=new ConsistencyProbe();if(args.length!=1) throw new IllegalArgumentException("Case: lf-w5, lf-w1 or ll-w5");
        switch(args[0]) {
            case "lf-w5" -> {p.leaderAfterAcknowledgement();p.followersAfterAcknowledgement();}
            case "lf-w1" -> p.weakFollowerWindow();
            case "ll-w5" -> p.leaderlessWindow();
            default -> throw new IllegalArgumentException("Unknown case: "+args[0]);
        }
    }
}
