package com.teamai.orchestrator.github;

import org.slf4j.LoggerFactory;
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
import java.net.http.HttpTimeoutException;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;

@Component
class GitHubClient {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(GitHubClient.class);
    static final int PAGE_LIMIT = 10;
    static final Duration REQUEST_LIMIT = Duration.ofSeconds(5);
    static final String VERSION = "2026-03-10";

    enum Reason { AUTHORIZATION, FORBIDDEN, NOT_FOUND, RATE_LIMITED, REJECTED, UNAVAILABLE, INVALID_RESPONSE }
    private enum Detail {
        NOT_CONFIGURED, OAUTH_REJECTED, INSTALLATION_NOT_LISTED, REPOSITORY_NOT_LISTED,
        REPOSITORY_ADMIN_REQUIRED, INSTALLATION_IDENTITY_MISMATCH, INSTALLATION_SUSPENDED,
        INSTALLATION_PERMISSIONS_INSUFFICIENT, REPOSITORY_NOT_USABLE,
        INVALID_TOKEN, JWT_SIGNING_FAILED, DEADLINE_EXCEEDED, INTERRUPTED, TRANSPORT_ERROR
    }

    private enum Stage {
        CONFIGURATION, OAUTH_EXCHANGE, USER_IDENTITY, USER_INSTALLATIONS, USER_REPOSITORY_AUTHORITY,
        APP_JWT, APP_INSTALLATION, INSTALLATION_TOKEN, INSTALLATION_REPOSITORIES, REPOSITORY_METADATA, ISSUES_ACCESS
    }

    static final class Failure extends RuntimeException {
        final Reason reason;
        private final Detail detail;
        Failure(Reason reason) { this(reason, null); }
        private Failure(Reason reason, Detail detail) {
            super("GitHub request failed");
            this.reason = reason;
            this.detail = detail;
        }
        boolean definitiveRejection() {
            return switch (reason) {
                case AUTHORIZATION, FORBIDDEN, NOT_FOUND, RATE_LIMITED, REJECTED -> true;
                default -> false;
            };
        }
    }

    private static final class Verification {
        private Integer upstreamStatus;

        <T> T check(Stage stage, Supplier<T> action) {
            upstreamStatus = null;
            long start = System.nanoTime();
            try {
                T value = action.get();
                log(stage, start, null);
                return value;
            } catch (Failure failure) {
                log(stage, start, failure);
                throw failure;
            }
        }

        private void log(Stage stage, long start, Failure failure) {
            // RequestTelemetry supplies the request correlation ID via MDC.
            var event = failure == null ? LOG.atDebug() : LOG.atWarn();
            event.addKeyValue("verificationStage", stage)
                    .addKeyValue("durationMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
                    .addKeyValue("verificationOutcome", failure == null ? "verified" : "failed");
            if (upstreamStatus != null) event.addKeyValue("upstreamStatus", upstreamStatus);
            if (failure != null) {
                event.addKeyValue("failureReason", failure.reason);
                if (failure.detail != null) event.addKeyValue("failureDetail", failure.detail);
            }
            event.log("github.repository_verification");
        }
    }

    private static <T> T check(Verification verification, Stage stage, Supplier<T> action) {
        return verification == null ? action.get() : verification.check(stage, action);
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
        var verification = new Verification();
        verification.check(Stage.CONFIGURATION, () -> {
            requireConfigured();
            return null;
        });
        long deadline=System.nanoTime()+Duration.ofSeconds(30).toNanos();
        String userToken = verification.check(Stage.OAUTH_EXCHANGE, () -> {
            var reply = request(oauth,"/login/oauth/access_token",null,
                    form(Map.of("client_id",clientId,"client_secret",clientSecret,"redirect_uri",redirect,
                            "code",code,"code_verifier",verifier)),
                    "application/x-www-form-urlencoded",deadline,verification);
            if (reply.has("error")) throw new Failure(Reason.AUTHORIZATION, Detail.OAUTH_REJECTED);
            return token(reply, "access_token");
        });
        verification.check(Stage.USER_IDENTITY, () -> positive(rest("/user",userToken,null,deadline,verification),"id"));
        verification.check(Stage.USER_INSTALLATIONS, () ->
                find("/user/installations","installations",userToken,deadline,n -> positive(n,"id")==installation,verification)
                        .orElseThrow(() -> new Failure(Reason.FORBIDDEN, Detail.INSTALLATION_NOT_LISTED)));
        verification.check(Stage.USER_REPOSITORY_AUTHORITY, () -> {
            var scoped = find("/user/installations/"+installation+"/repositories","repositories",userToken,deadline,
                    n -> positive(n,"id")==repository,verification)
                    .orElseThrow(() -> new Failure(Reason.FORBIDDEN, Detail.REPOSITORY_NOT_LISTED));
            var admin = scoped.path("permissions").path("admin");
            if (!admin.isBoolean() || !admin.asBoolean(false))
                throw new Failure(Reason.FORBIDDEN, Detail.REPOSITORY_ADMIN_REQUIRED);
            return scoped;
        });
        var installationToken = installationToken(installation,repository,deadline,verification);
        var result=verifyRepository(new Repository(repository,installation,null,null),installationToken,deadline,verification);
        verification.check(Stage.ISSUES_ACCESS, () -> {
            // A successful collection read verifies Issues access without creating any remote effect.
            var issues = rest(result.path()+"/issues?state=all&per_page=1",installationToken,null,deadline,verification);
            if (!issues.isArray()) throw new Failure(Reason.INVALID_RESPONSE);
            return issues;
        });
        return result;
    }

    String installationToken(long installation, long repository, long deadline) {
        requireConfigured();
        return installationToken(installation, repository, deadline, null);
    }

    private String installationToken(long installation, long repository, long deadline, Verification verification) {
        String jwt = check(verification, Stage.APP_JWT, this::appJwt);
        check(verification, Stage.APP_INSTALLATION, () -> {
            var found = rest("/app/installations/"+installation,jwt,null,deadline,verification);
            if (positive(found,"id")!=installation || !Long.toString(positive(found,"app_id")).equals(appId))
                throw new Failure(Reason.FORBIDDEN, Detail.INSTALLATION_IDENTITY_MISMATCH);
            if (!found.has("suspended_at") || !found.path("suspended_at").isNull())
                throw new Failure(Reason.FORBIDDEN, Detail.INSTALLATION_SUSPENDED);
            if (!"write".equals(found.path("permissions").path("issues").asString())
                    || !"read".equals(found.path("permissions").path("metadata").asString()))
                throw new Failure(Reason.FORBIDDEN, Detail.INSTALLATION_PERMISSIONS_INSUFFICIENT);
            return found;
        });
        return check(verification, Stage.INSTALLATION_TOKEN, () -> token(
                rest("/app/installations/"+installation+"/access_tokens",jwt,
                        Map.of("repository_ids",List.of(repository),"permissions",Map.of("issues","write")),deadline,verification),
                "token"));
    }

    Repository verifyRepository(Repository expected, String token, long deadline) {
        return verifyRepository(expected, token, deadline, null);
    }

    private Repository verifyRepository(Repository expected, String token, long deadline, Verification verification) {
        var verified = check(verification, Stage.INSTALLATION_REPOSITORIES, () -> {
            var listed = find("/installation/repositories","repositories",token,deadline,
                    n -> positive(n,"id")==expected.id(),verification)
                    .orElseThrow(() -> new Failure(Reason.FORBIDDEN, Detail.REPOSITORY_NOT_LISTED));
            return new Repository(expected.id(),expected.installation(),
                    segment(listed.path("owner").path("login"),true),segment(listed.path("name"),false));
        });
        return check(verification, Stage.REPOSITORY_METADATA, () -> {
            var found=rest(verified.path(),token,null,deadline,verification);
            if (positive(found,"id")!=expected.id() || !found.path("has_issues").asBoolean(false)
                    || found.path("archived").asBoolean(false) || found.path("disabled").asBoolean(false))
                throw new Failure(Reason.FORBIDDEN, Detail.REPOSITORY_NOT_USABLE);
            return verified;
        });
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

    private Optional<JsonNode> find(String path,String field,String token,long deadline,Predicate<JsonNode> predicate,
                                    Verification verification) {
        for (int i=1;i<=PAGE_LIMIT;i++) {
            var items=page(path,field,token,i,deadline,verification);
            for (var n : items) if (predicate.test(n)) return Optional.of(n);
            if (items.size()<100) return Optional.empty();
        }
        return Optional.empty();
    }

    private JsonNode page(String path,String field,String token,int page,long deadline) {
        return page(path,field,token,page,deadline,null);
    }

    private JsonNode page(String path,String field,String token,int page,long deadline,Verification verification) {
        var n=rest(path+(path.contains("?")?"&":"?")+"per_page=100&page="+page,token,null,deadline,verification);
        if (field!=null) n=n.path(field);
        if (!n.isArray() || n.size()>100) throw new Failure(Reason.INVALID_RESPONSE);
        return n;
    }

    private JsonNode rest(String path,String token,Object body,long deadline) {
        return rest(path,token,body,deadline,null);
    }

    private JsonNode rest(String path,String token,Object body,long deadline,Verification verification) {
        return request(api,path,token,body==null?null:json.writeValueAsString(body),"application/json",deadline,verification);
    }

    private JsonNode request(URI origin,String path,String token,String content,String contentType,long deadline,
                             Verification verification) {
        if (verification!=null) verification.upstreamStatus=null;
        long nanos=Math.min(REQUEST_LIMIT.toNanos(),deadline-System.nanoTime());
        if (Thread.currentThread().isInterrupted()) throw new Failure(Reason.UNAVAILABLE, Detail.INTERRUPTED);
        if (nanos<=0) throw new Failure(Reason.UNAVAILABLE, Detail.DEADLINE_EXCEEDED);
        var request=HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofNanos(nanos))
                .header("Accept",origin.equals(api)?"application/vnd.github+json":"application/json")
                .header("User-Agent","Team-AI-Orchestrator");
        if (origin.equals(api)) request.header("X-GitHub-Api-Version",VERSION);
        if (token!=null) request.header("Authorization","Bearer "+token);
        if (content!=null) request.header("Content-Type",contentType).POST(HttpRequest.BodyPublishers.ofString(content));
        var upstreamStatus = verification == null ? null : new AtomicInteger();
        var future=http.sendAsync(request.build(), info -> {
            if (upstreamStatus != null) upstreamStatus.set(info.statusCode());
            return boundedBody();
        });
        try {
            var response=future.get(nanos,TimeUnit.NANOSECONDS);
            int status=response.statusCode();
            if (upstreamStatus!=null) upstreamStatus.set(status);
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
            throw new Failure(Reason.UNAVAILABLE, Detail.INTERRUPTED);
        } catch (TimeoutException | ExecutionException e) {
            future.cancel(true);
            var detail = e instanceof TimeoutException || e.getCause() instanceof HttpTimeoutException
                    ? Detail.DEADLINE_EXCEEDED : Detail.TRANSPORT_ERROR;
            throw new Failure(Reason.UNAVAILABLE, detail);
        } catch (tools.jackson.core.JacksonException e) {
            throw new Failure(Reason.INVALID_RESPONSE);
        } finally {
            if (upstreamStatus != null && upstreamStatus.get() != 0) verification.upstreamStatus=upstreamStatus.get();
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

    private static String token(JsonNode node, String field) {
        var value = node.path(field);
        String token = value.asString("");
        // GitHub tokens are opaque. New installation tokens contain a compact JWT with dot separators.
        if (!value.isString() || !token.matches("[A-Za-z0-9._=-]{1,4096}"))
            throw new Failure(Reason.INVALID_RESPONSE, Detail.INVALID_TOKEN);
        return token;
    }

    private static String form(Map<String,String> values) {
        return values.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(e -> URLEncoder.encode(e.getKey(),StandardCharsets.UTF_8)+"="+URLEncoder.encode(e.getValue(),StandardCharsets.UTF_8))
                .collect(java.util.stream.Collectors.joining("&"));
    }

    private void requireConfigured() {
        if (!available()) throw new Failure(Reason.UNAVAILABLE, Detail.NOT_CONFIGURED);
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
            throw new Failure(Reason.UNAVAILABLE, Detail.JWT_SIGNING_FAILED);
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
