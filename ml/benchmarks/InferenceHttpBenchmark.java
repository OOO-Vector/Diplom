import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Isolated Java-to-Python measurement with controlled inputs and the real frozen service. */
class InferenceHttpBenchmark {
    public static void main(String[] args) throws Exception {
        URI root=URI.create(args.length==0?"http://ml-inference:8000":args[0]);
        var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var ready=client.send(HttpRequest.newBuilder(root.resolve("/ready")).timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (ready.statusCode()!=200 || !ready.body().contains("2cf3734af56d1ce76156")
                || !ready.body().contains("94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a"))
            throw new IllegalStateException("Expected frozen service is not ready");
        var payload="{\"model\":"+ready.body()+",\"decisionA\":\"Use transactions to persist task changes.\","
                +"\"decisionB\":\"Store task changes in PostgreSQL.\",\"projectContext\":\"Task management and persistence.\","
                +"\"vectorA\":"+vector(0)+",\"vectorB\":"+vector(1)+"}";
        var request=HttpRequest.newBuilder(root.resolve("/predict")).timeout(Duration.ofSeconds(30))
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        var timings=new double[20];
        for (int i=-3;i<timings.length;i++) {
            long start=System.nanoTime();
            var response=client.send(request,HttpResponse.BodyHandlers.ofString());
            if (response.statusCode()!=200 || !response.body().contains("0.36858537793159485"))
                throw new IllegalStateException("Inference response was incompatible");
            if (i>=0) timings[i]=(System.nanoTime()-start)/1_000_000.0;
        }
        Arrays.sort(timings);
        System.out.printf(Locale.ROOT,"warmup=3 samples=20 p50_ms=%.3f p95_ms=%.3f mean_ms=%.3f%n",
                (timings[9]+timings[10])/2,timings[18],Arrays.stream(timings).average().orElseThrow());
    }

    private static String vector(int nonzero) {
        return IntStream.range(0,1536).mapToObj(index->index==nonzero?"1.0":"0.0").collect(Collectors.joining(",","[","]"));
    }
}
