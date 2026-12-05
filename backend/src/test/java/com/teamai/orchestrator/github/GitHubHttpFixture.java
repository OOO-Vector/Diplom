package com.teamai.orchestrator.github;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public final class GitHubHttpFixture implements AutoCloseable {
    private final ObjectMapper json;
    private final HttpServer server;
    private final Map<Integer,Map<String,Object>> issues=new ConcurrentHashMap<>();
    private final Map<String,Set<Long>> relationships=new ConcurrentHashMap<>();
    private final Map<String,String> challengeByState=new ConcurrentHashMap<>();
    public final AtomicInteger creates=new AtomicInteger();
    public final AtomicInteger exchanges=new AtomicInteger();
    public final AtomicInteger lostCreate=new AtomicInteger();
    public final AtomicInteger rejectedCreate=new AtomicInteger();
    public final AtomicInteger lostRelationship=new AtomicInteger();
    public volatile Runnable beforeInstallation=()->{};
    public volatile boolean unavailableInstallation;
    public volatile Runnable afterCreate=()->{};
    public volatile boolean suspendInstallation;
    public volatile boolean invalidPermissions;
    public volatile boolean omitIssuesFromList;
    private final java.security.KeyPair key;

    GitHubHttpFixture(ObjectMapper json) throws Exception {
        this.json=json;
        var generator=KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        key=generator.generateKeyPair();
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",this::respond);
        server.start();
    }

    @TestConfiguration(proxyBeanMethods=false)
    public static class Configuration {
        @Bean GitHubHttpFixture fixture(ObjectMapper json) throws Exception { return new GitHubHttpFixture(json); }

        @Bean @Primary GitHubClient testGitHubClient(GitHubHttpFixture fixture,ObjectMapper json,Clock clock) {
            var endpoint=URI.create("http://127.0.0.1:"+fixture.server.getAddress().getPort());
            return new GitHubClient(json,clock,endpoint,endpoint,"101","fixture-client","fixture-secret",
                    "https://app.example.test/github/callback",fixture.key.getPrivate());
        }
    }

    public String acceptAuthorizationUrl(String url) {
        var query=form(URI.create(url).getRawQuery());
        if (!"S256".equals(query.get("code_challenge_method")) || !"fixture-client".equals(query.get("client_id")))
            throw new AssertionError("Unexpected authorization URL");
        var state=query.get("state");
        challengeByState.put(state,query.get("code_challenge"));
        return state;
    }

    public void reset() {
        issues.clear();
        relationships.clear();
        challengeByState.clear();
        for (var counter : List.of(creates,exchanges,lostCreate,rejectedCreate,lostRelationship)) counter.set(0);
        afterCreate=()->{};
        beforeInstallation=()->{};
        unavailableInstallation=false;
        suspendInstallation=false;
        invalidPermissions=false;
        omitIssuesFromList=false;
    }

    public Set<String> relationshipPaths() { return Set.copyOf(relationships.keySet()); }
    public int issueCount() { return issues.size(); }
    public void duplicate() {
        var entry=issues.entrySet().iterator().next();
        var copy=new java.util.HashMap<>(entry.getValue());
        copy.put("number",900);
        copy.put("id",9900);
        copy.put("html_url","https://github.com/example/demo/issues/900");
        issues.put(900,copy);
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path=exchange.getRequestURI().getPath(), method=exchange.getRequestMethod();
            var authorization=exchange.getRequestHeaders().getFirst("Authorization");
            byte[] request=exchange.getRequestBody().readNBytes(262145);
            if (path.equals("/login/oauth/access_token") && method.equals("POST")) {
                var fields=form(new String(request,StandardCharsets.UTF_8));
                String verifier=fields.get("code_verifier");
                String challenge=verifier==null?"":GitHubClient.encode(GitHubSecrets.digest(verifier));
                if (!challengeByState.containsValue(challenge) || !"fixture-secret".equals(fields.get("client_secret"))
                        || !"https://app.example.test/github/callback".equals(fields.get("redirect_uri"))) {
                    send(exchange,400,Map.of("error","invalid_verifier"));
                    return;
                }
                exchanges.incrementAndGet();
                send(exchange,200,Map.of("access_token",fields.get("code").equals("denied")?"user_noadmin":"user_valid"));
                return;
            }
            if (!GitHubClient.VERSION.equals(exchange.getRequestHeaders().getFirst("X-GitHub-Api-Version"))
                    && exchange.getRequestHeaders().getFirst("Accept").equals("application/vnd.github+json")) {
                // Both HTTP origins are the same in this fixture, so the real client's version header is present.
                send(exchange,400,Map.of());
                return;
            }
            if (path.startsWith("/app/installations/") && !validJwt(authorization)) {
                send(exchange,401,Map.of());
                return;
            }
            if (path.equals("/user")) send(exchange,200,Map.of("id",123));
            else if (path.equals("/user/installations")) send(exchange,200,Map.of("installations",List.of(Map.of("id",501))));
            else if (path.equals("/user/installations/501/repositories")) send(exchange,200,Map.of("repositories",List.of(
                    Map.of("id",901,"permissions",Map.of("admin",!"Bearer user_noadmin".equals(authorization))),
                    Map.of("id",902,"permissions",Map.of("admin",!"Bearer user_noadmin".equals(authorization))))));
            else if (path.equals("/app/installations/501")) {
                beforeInstallation.run();
                if (unavailableInstallation) {
                    send(exchange,503,Map.of());
                    return;
                }
                var found=new java.util.HashMap<String,Object>();
                found.put("id",501);
                found.put("app_id",101);
                found.put("suspended_at",suspendInstallation?"2026-01-01T00:00:00Z":null);
                found.put("permissions",Map.of("issues",invalidPermissions?"read":"write","metadata","read"));
                send(exchange,200,found);
            } else if (path.equals("/app/installations/501/access_tokens") && method.equals("POST")) {
                var input=json.readTree(request);
                var scope=input.path("repository_ids");
                long id=scope.isArray() && scope.size()==1?scope.get(0).asLong():0;
                var permissions=input.path("permissions");
                if ((id!=901 && id!=902) || permissions.size()!=1 || !"write".equals(permissions.path("issues").asString()))
                    send(exchange,403,Map.of());
                else send(exchange,201,Map.of("token",installationToken(id),
                        "permissions",Map.of("issues","write","metadata","read")));
            } else if (path.equals("/installation/repositories") && installationId(authorization)>0) {
                send(exchange,200,Map.of("repositories",List.of(repository(installationId(authorization)))));
            } else if (path.matches("/repos/example/(demo|alternative)")
                    && installationId(authorization)==(path.endsWith("/demo")?901:902)) {
                send(exchange,200,repository(installationId(authorization)));
            } else if (path.matches("/repos/example/(demo|alternative)/issues.*")
                    && installationId(authorization)==(path.contains("/demo/")?901:902)) {
                issue(exchange,path,method,request);
            } else send(exchange,404,Map.of());
        } catch (RuntimeException e) {
            // A malformed fixture exchange fails closed. Public tests observe the HTTP failure.
            throw new IOException("Unexpected fixture request");
        }
    }

    private static long installationId(String authorization) {
        if (("Bearer "+installationToken(901)).equals(authorization)) return 901;
        if (("Bearer "+installationToken(902)).equals(authorization)) return 902;
        return 0;
    }

    private static String installationToken(long repository) {
        return repository==901 ? "ghs_101_eyJhbGciOiJSUzI1NiJ9.eyJpYXQiOjE3Njc0MzQ0MDB9.fixture_signature" : "installation_902";
    }

    private static Map<String,Object> repository(long id) {
        return Map.of("id",id,"owner",Map.of("login","example"),"name",id==901?"demo":"alternative",
                "has_issues",true,"disabled",false,"archived",false);
    }

    private boolean validJwt(String authorization) {
        if (authorization==null || !authorization.startsWith("Bearer ")) return false;
        String[] parts=authorization.substring(7).split("\\.");
        if (parts.length!=3) return false;
        try {
            var verifier=java.security.Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key.getPublic());
            verifier.update((parts[0]+"."+parts[1]).getBytes(StandardCharsets.US_ASCII));
            var decoder=java.util.Base64.getUrlDecoder();
            var claims=json.readTree(decoder.decode(parts[1]));
            return verifier.verify(decoder.decode(parts[2])) && claims.path("iss").asString().equals("101")
                    && claims.path("exp").asLong()-claims.path("iat").asLong()<=600;
        } catch (Exception e) {
            return false;
        }
    }

    private void issue(HttpExchange x,String path,String method,byte[] request) throws IOException {
        String suffix=path.substring(path.indexOf("/issues")+7);
        if (suffix.isEmpty() && method.equals("GET")) {
            send(x,200,omitIssuesFromList?List.of():new ArrayList<>(issues.values()));
            return;
        }
        if (suffix.isEmpty() && method.equals("POST")) {
            var input=json.readTree(request);
            int number=creates.incrementAndGet();
            if (rejectedCreate.getAndUpdate(n->Math.max(0,n-1))>0) {
                send(x,422,Map.of());
                return;
            }
            var issue=Map.<String,Object>of("id",1000+number,"number",number,
                    "html_url","https://github.com"+path.substring("/repos".length())+"/"+number,"state","open","body",input.path("body").asString(),
                    "updated_at","2026-01-01T00:00:00Z","performed_via_github_app",Map.of("id",101));
            issues.put(number,issue);
            afterCreate.run();
            if (lostCreate.getAndUpdate(n->Math.max(0,n-1))>0) send(x,503,Map.of());
            else send(x,201,issue);
            return;
        }
        if (suffix.matches("/[0-9]+")) {
            var found=issues.get(Integer.parseInt(suffix.substring(1)));
            send(x,found==null?404:200,found==null?Map.of():found);
        } else if (suffix.endsWith("/sub_issues") || suffix.endsWith("/dependencies/blocked_by")) {
            var links=relationships.computeIfAbsent(path,ignored->ConcurrentHashMap.newKeySet());
            if (method.equals("POST")) {
                var body=json.readTree(request);
                long id=body.path(path.endsWith("sub_issues")?"sub_issue_id":"issue_id").asLong();
                if (lostRelationship.getAndUpdate(n->Math.max(0,n-1))>0) {
                    send(x,503,Map.of());
                    return;
                }
                links.add(id);
                send(x,201,Map.of("id",id));
            } else send(x,200,links.stream().map(id->Map.of("id",id)).toList());
        } else send(x,404,Map.of());
    }

    private void send(HttpExchange x,int status,Object payload) throws IOException {
        var bytes=json.writeValueAsBytes(payload);
        x.getResponseHeaders().set("Content-Type","application/json");
        x.sendResponseHeaders(status,bytes.length);
        x.getResponseBody().write(bytes);
    }

    private static Map<String,String> form(String encoded) {
        return java.util.Arrays.stream(encoded.split("&")).map(field->field.split("=",2)).collect(Collectors.toMap(
                item->URLDecoder.decode(item[0],StandardCharsets.UTF_8),
                item->URLDecoder.decode(item[1],StandardCharsets.UTF_8)));
    }

    @Override public void close() { server.stop(0); }
}
