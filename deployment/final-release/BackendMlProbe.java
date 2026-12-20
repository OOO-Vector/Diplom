import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public class BackendMlProbe {
    public static void main(String[] args) throws Exception {
        if (!"false".equals(System.getenv("TEAMAI_EMBEDDING_ENABLED"))
                || !"false".equals(System.getenv("TEAMAI_LLM_ENABLED"))
                || !System.getenv("OPENAI_API_KEY").isEmpty()) {
            throw new IllegalStateException("Expected provider-free qualification");
        }
        var root = URI.create(System.getenv("TEAMAI_ML_URL"));
        if (!root.equals(URI.create("http://ml-inference:8000"))) {
            throw new IllegalStateException("Unexpected ML service origin");
        }
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        request(client, HttpRequest.newBuilder(root.resolve("/ready")).GET());
        request(client, HttpRequest.newBuilder(root.resolve("/predict"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(System.in.readAllBytes())));
    }

    private static void request(HttpClient client, HttpRequest.Builder request) throws Exception {
        var response = client.send(request.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("ML HTTP status " + response.statusCode());
        }
        System.out.println(response.body());
    }
}
