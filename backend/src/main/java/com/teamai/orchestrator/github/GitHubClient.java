package com.teamai.orchestrator.github;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPrivateCrtKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

@Component
class GitHubClient {
    static final int PAGE_LIMIT = 10;
    static final Duration REQUEST_LIMIT = Duration.ofSeconds(5);
    static final String VERSION = "2026-03-10";

    enum Reason { AUTHORIZATION, FORBIDDEN, NOT_FOUND, RATE_LIMITED, REJECTED, UNAVAILABLE, INVALID_RESPONSE }
    static final class Failure extends RuntimeException {
        final Reason reason;
        Failure(Reason reason) { super("GitHub request failed"); this.reason = reason; }
        boolean definitiveRejection() {
            return switch (reason) {
                case AUTHORIZATION, FORBIDDEN, NOT_FOUND, RATE_LIMITED, REJECTED -> true;
                default -> false;
            };
        }
    }

    record Repository(long id, long installation, String owner, String name) {
        String path() { return "/repos/" + owner + "/" + name; }
    }
    record Issue(long id, int number, String url, String state, java.time.Instant updatedAt) {}
    record Match(Issue issue, boolean ambiguous) {}

    private final ObjectMapper json;
    private final Clock clock;
    private final HttpClient http;
    private final URI api;
    private final URI oauth;
    private final String appId;
    private final String clientId;
    private final String clientSecret;
    private final String redirect;
    private final PrivateKey key;

    @org.springframework.beans.factory.annotation.Autowired
    GitHubClient(ObjectMapper json, Clock clock,
                 @Value("${teamai.github.app-id:}") String appId,
                 @Value("${teamai.github.client-id:}") String clientId,
                 @Value("${teamai.github.client-secret:}") String clientSecret,
                 @Value("${teamai.github.redirect-uri:}") String redirect,
                 @Value("${teamai.github.private-key-file:}") String keyFile) {
        this(json,clock,URI.create("https://api.github.com"),URI.create("https://github.com"),
                appId,clientId,clientSecret,redirect,keyFile.isBlank()?null:loadKey(keyFile));
        if (key != null && !available()) throw new IllegalArgumentException("Incomplete GitHub App configuration");
        if (available()) {
            var uri = URI.create(redirect);
            if (!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null
                    || uri.getQuery()!=null || uri.getFragment()!=null || !appId.matches("[1-9][0-9]{0,18}"))
                throw new IllegalArgumentException("Invalid GitHub App configuration");
        }
    }

    GitHubClient(ObjectMapper json, Clock clock, URI api, URI oauth, String appId,
                 String clientId, String clientSecret, String redirect, PrivateKey key) {
        this.json=json;
        this.clock=clock;
        this.api=api;
        this.oauth=oauth;
        this.appId=appId;
        this.clientId=clientId;
        this.clientSecret=clientSecret;
        this.redirect=redirect;
        this.key=key;
        http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    boolean available() {
        return key!=null && !appId.isBlank() && !clientId.isBlank() && !clientSecret.isBlank() && !redirect.isBlank();
    }

    String authorizationUrl(String state, String challenge) {
        requireConfigured();
        return oauth + "/login/oauth/authorize?" + form(Map.of("client_id",clientId,"redirect_uri",redirect,
                "state",state,"code_challenge",challenge,"code_challenge_method","S256"));
    }

    Repository verify(String code, String verifier, long installation, long repository) {
        requireConfigured();
        long deadline=System.nanoTime()+Duration.ofSeconds(30).toNanos();
        var token = request(oauth,"/login/oauth/access_token",null,
                form(Map.of("client_id",clientId,"client_secret",clientSecret,"redirect_uri",redirect,
                        "code",code,"code_verifier",verifier)),
                "application/x-www-form-urlencoded",deadline);
        if (token.has("error")) throw new Failure(Reason.AUTHORIZATION);
        String userToken = token(token);
        positive(rest("/user",userToken,null,deadline),"id");
        var userInstallation = find("/user/installations","installations",userToken,deadline,
                n -> n.path("id").asLong()==installation);
        if (userInstallation.isEmpty()) throw new Failure(Reason.FORBIDDEN);
        var scoped = find("/user/installations/"+installation+"/repositories","repositories",userToken,deadline,
                n -> n.path("id").asLong()==repository);
        if (scoped.isEmpty() || !scoped.get().path("permissions").path("admin").asBoolean(false))
            throw new Failure(Reason.FORBIDDEN);
        var installationToken = installationToken(installation,repository,deadline);
        var result=verifyRepository(new Repository(repository,installation,null,null),installationToken,deadline);
        // A successful collection read verifies Issues access without creating any remote effect.
        if (!rest(result.path()+"/issues?state=all&per_page=1",installationToken,null,deadline).isArray())
            throw new Failure(Reason.INVALID_RESPONSE);
        return result;
    }

    String installationToken(long installation, long repository, long deadline) {
        requireConfigured();
        String jwt = appJwt();
        var found = rest("/app/installations/"+installation,jwt,null,deadline);
        if (positive(found,"id")!=installation || !Long.toString(positive(found,"app_id")).equals(appId)
                || !found.has("suspended_at") || !found.path("suspended_at").isNull()
                || !"write".equals(found.path("permissions").path("issues").asString())
                || !"read".equals(found.path("permissions").path("metadata").asString()))
            throw new Failure(Reason.FORBIDDEN);
        var reply = rest("/app/installations/"+installation+"/access_tokens",jwt,
                Map.of("repository_ids",List.of(repository),"permissions",Map.of("issues","write")),deadline);
        return token(reply);
    }

    Repository verifyRepository(Repository expected, String token, long deadline) {
        var listed=find("/installation/repositories","repositories",token,deadline,
                n->n.path("id").asLong()==expected.id()).orElseThrow(()->new Failure(Reason.FORBIDDEN));
        var verified=new Repository(expected.id(),expected.installation(),
                segment(listed.path("owner").path("login"),true),segment(listed.path("name"),false));
        var found=rest(verified.path(),token,null,deadline);
        if (positive(found,"id")!=expected.id() || !found.path("has_issues").asBoolean(false)
                || found.path("archived").asBoolean(false) || found.path("disabled").asBoolean(false))
            throw new Failure(Reason.FORBIDDEN);
        return verified;
    }

    Issue create(Repository repo, String token, String title, String body, long deadline) {
        return issue(repo,rest(repo.path()+"/issues",token,Map.of("title",title,"body",body),deadline));
    }

    Issue get(Repository repo, String token, int number, long deadline) {
        var result = issue(repo,rest(repo.path()+"/issues/"+number,token,null,deadline));
        if (result.number()!=number) throw new Failure(Reason.INVALID_RESPONSE);
        return result;
    }

    Match match(Repository repo, String token, String marker, long deadline) {
        Issue found=null;
        for (int page=1; page<=PAGE_LIMIT; page++) {
            var items=page(repo.path()+"/issues?state=all&sort=created&direction=asc",null,token,page,deadline);
            for (var n : items) {
                if (n.has("pull_request") || !n.path("body").asString("").endsWith("\n\n"+marker)) continue;
                if (found!=null || !appId.equals(n.path("performed_via_github_app").path("id").asString()))
                    return new Match(null,true);
                found=issue(repo,n);
            }
            if (items.size()<100) return new Match(found,false);
        }
        // A bounded scan cannot establish that its only match is globally unique.
        return new Match(null,true);
    }

    boolean hasRelationship(Repository repo,String token,String kind,Issue from,Issue to,long deadline) {
        String path=relationshipPath(repo,kind,from,to)+"?per_page=100";
        long target=kind.equals("sub_issue")?to.id():from.id();
        for (int i=1;i<=PAGE_LIMIT;i++) {
            var items=rest(path+"&page="+i,token,null,deadline);
            if (!items.isArray() || items.size()>100) throw new Failure(Reason.INVALID_RESPONSE);
            for (var n : items) if (positive(n,"id")==target) return true;
            if (items.size()<100) return false;
        }
        throw new Failure(Reason.INVALID_RESPONSE);
    }

    void link(Repository repo,String token,String kind,Issue from,Issue to,long deadline) {
        if (kind.equals("sub_issue"))
            rest(relationshipPath(repo,kind,from,to),token,Map.of("sub_issue_id",to.id()),deadline);
        else rest(relationshipPath(repo,kind,from,to),token,Map.of("issue_id",from.id()),deadline);
    }

    private static String relationshipPath(Repository repo,String kind,Issue from,Issue to) {
        return kind.equals("sub_issue") ? repo.path()+"/issues/"+from.number()+"/sub_issues"
                : repo.path()+"/issues/"+to.number()+"/dependencies/blocked_by";
    }

    private Optional<JsonNode> find(String path,String field,String token,long deadline,Predicate<JsonNode> predicate) {
        for (int i=1;i<=PAGE_LIMIT;i++) {
            var items=page(path,field,token,i,deadline);
            for (var n : items) if (predicate.test(n)) return Optional.of(n);
            if (items.size()<100) return Optional.empty();
        }
        return Optional.empty();
    }

    private JsonNode page(String path,String field,String token,int page,long deadline) {
        var n=rest(path+(path.contains("?")?"&":"?")+"per_page=100&page="+page,token,null,deadline);
        if (field!=null) n=n.path(field);
        if (!n.isArray() || n.size()>100) throw new Failure(Reason.INVALID_RESPONSE);
        return n;
    }

    private JsonNode rest(String path,String token,Object body,long deadline) {
        return request(api,path,token,body==null?null:json.writeValueAsString(body),"application/json",deadline);
    }

    private JsonNode request(URI origin,String path,String token,String content,String contentType,long deadline) {
        long nanos=Math.min(REQUEST_LIMIT.toNanos(),deadline-System.nanoTime());
        if (nanos<=0 || Thread.currentThread().isInterrupted()) throw new Failure(Reason.UNAVAILABLE);
        var request=HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofNanos(nanos))
                .header("Accept",origin.equals(api)?"application/vnd.github+json":"application/json")
                .header("User-Agent","Team-AI-Orchestrator");
        if (origin.equals(api)) request.header("X-GitHub-Api-Version",VERSION);
        if (token!=null) request.header("Authorization","Bearer "+token);
        if (content!=null) request.header("Content-Type",contentType).POST(HttpRequest.BodyPublishers.ofString(content));
        var future=http.sendAsync(request.build(), ignored -> boundedBody());
        try {
            var response=future.get(nanos,TimeUnit.NANOSECONDS);
            int status=response.statusCode();
            if (status<200 || status>=300) {
                if (status==429 || status==403 && (response.headers().firstValue("Retry-After").isPresent()
                        || response.headers().firstValue("X-RateLimit-Remaining").orElse("").equals("0")))
                    throw new Failure(Reason.RATE_LIMITED);
                throw new Failure(switch(status) {
                    case 400,422 -> Reason.REJECTED;
                    case 401 -> Reason.AUTHORIZATION;
                    case 403 -> Reason.FORBIDDEN;
                    case 404,410 -> Reason.NOT_FOUND;
                    default -> Reason.UNAVAILABLE;
                });
            }
            var value=json.readTree(response.body());
            if (value==null || value.isMissingNode()) throw new Failure(Reason.INVALID_RESPONSE);
            return value;
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new Failure(Reason.UNAVAILABLE);
        } catch (TimeoutException | ExecutionException e) {
            future.cancel(true);
            throw new Failure(Reason.UNAVAILABLE);
        } catch (tools.jackson.core.JacksonException e) {
            throw new Failure(Reason.INVALID_RESPONSE);
        }
    }

    private static HttpResponse.BodySubscriber<byte[]> boundedBody() {
        var out=new ByteArrayOutputStream();
        return HttpResponse.BodySubscribers.fromSubscriber(new Flow.Subscriber<List<ByteBuffer>>() {
            Flow.Subscription subscription;
            public void onSubscribe(Flow.Subscription value) { subscription=value; value.request(1); }
            public void onNext(List<ByteBuffer> buffers) {
                for (var buffer : buffers) {
                    if (buffer.remaining()>4*1024*1024-out.size()) {
                        subscription.cancel();
                        throw new IllegalStateException("GitHub response exceeds limit");
                    }
                    var bytes=new byte[buffer.remaining()];
                    buffer.get(bytes);
                    out.writeBytes(bytes);
                }
                subscription.request(1);
            }
            public void onError(Throwable error) {}
            public void onComplete() {}
        }, ignored -> out.toByteArray());
    }

    private Issue issue(Repository repo,JsonNode node) {
        long id=positive(node,"id"), number=positive(node,"number");
        String url=node.path("html_url").asString("");
        String expected="https://github.com/"+repo.owner()+"/"+repo.name()+"/issues/"+number;
        String state=node.path("state").asString("");
        if (number>Integer.MAX_VALUE || !expected.equalsIgnoreCase(url) || node.has("pull_request")
                || !List.of("open","closed").contains(state)) throw new Failure(Reason.INVALID_RESPONSE);
        try {
            return new Issue(id,(int)number,expected,state,java.time.Instant.parse(node.path("updated_at").asString("")));
        } catch (java.time.format.DateTimeParseException e) {
            throw new Failure(Reason.INVALID_RESPONSE);
        }
    }

    private static long positive(JsonNode node,String field) {
        var value=node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong()<=0)
            throw new Failure(Reason.INVALID_RESPONSE);
        return value.asLong();
    }

    private static String segment(JsonNode node,boolean owner) {
        String value=node.asString("");
        if (!value.matches(owner?"[A-Za-z0-9][A-Za-z0-9-]{0,99}":"[A-Za-z0-9_.-]{1,100}")
                || value.equals(".") || value.equals("..")) throw new Failure(Reason.INVALID_RESPONSE);
        return value;
    }

    private static String token(JsonNode node) {
        String token=node.path("access_token").asString(node.path("token").asString(""));
        if (!token.matches("[A-Za-z0-9_=-]{1,4096}")) throw new Failure(Reason.INVALID_RESPONSE);
        return token;
    }

    private static String form(Map<String,String> values) {
        return values.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(e -> URLEncoder.encode(e.getKey(),StandardCharsets.UTF_8)+"="+URLEncoder.encode(e.getValue(),StandardCharsets.UTF_8))
                .collect(java.util.stream.Collectors.joining("&"));
    }

    private void requireConfigured() {
        if (!available()) throw new Failure(Reason.UNAVAILABLE);
    }

    private String appJwt() {
        long now=clock.instant().getEpochSecond();
        String unsigned=encode("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8))+"."
                +encode(json.writeValueAsBytes(Map.of("iss",appId,"iat",now-60,"exp",now+480)));
        try {
            var signature=Signature.getInstance("SHA256withRSA");
            signature.initSign(key);
            signature.update(unsigned.getBytes(StandardCharsets.US_ASCII));
            return unsigned+"."+encode(signature.sign());
        } catch (java.security.GeneralSecurityException e) {
            throw new Failure(Reason.UNAVAILABLE);
        }
    }

    static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }

    private static PrivateKey loadKey(String path) {
        try {
            String pem=Files.readString(Path.of(path));
            byte[] der=Base64.getDecoder().decode(pem.replaceAll("-----[^-]+-----","").replaceAll("\\s",""));
            var factory=KeyFactory.getInstance("RSA");
            if (!pem.contains("BEGIN RSA PRIVATE KEY")) return factory.generatePrivate(new PKCS8EncodedKeySpec(der));
            var rsa=org.bouncycastle.asn1.pkcs.RSAPrivateKey.getInstance(der);
            return factory.generatePrivate(new RSAPrivateCrtKeySpec(rsa.getModulus(),rsa.getPublicExponent(),
                    rsa.getPrivateExponent(),rsa.getPrime1(),rsa.getPrime2(),rsa.getExponent1(),
                    rsa.getExponent2(),rsa.getCoefficient()));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid GitHub App signing key");
        }
    }
}
