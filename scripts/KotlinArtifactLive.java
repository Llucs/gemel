import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import gemel.GeminiGuest;
import gemel.OpenAiServer;
import gemel.OpenAiPolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

class KotlinArtifactLive {
    public static void main(String[] args) throws Exception {
        var guest = new GeminiGuest(Duration.ofSeconds(45), "pt-BR", false, false, false);
        var key = UUID.randomUUID().toString();
        boolean images = args.length > 1 && "image-paths".equals(args[1]);
        String markup = images
            ? "<Image src=https://example.org/collections/></Image><Image src=\"HTTPS://bücher.example/ação\" alt=\"Capa\"/>"
            : "<TemplateWidget templateName=\"checklist\" header_title=\"Teste 58312\">{\"items\":[{\"id\":\"58312\",\"label\":\"Item sintético\",\"checked\":false}]}</TemplateWidget>";
        var prompt = images
            ? "Put the text below in a literal Markdown code block, not rendered as HTML. Do not open the links. Preserve every character, including quotes and slashes.\n```text\n" + markup + "\n```"
            : "Literal copy test. Copy the line below exactly as text without changing any characters.\n" + markup;
        var gson = new com.google.gson.Gson();
        var body = gson.toJson(java.util.Map.of("model", "auto", "messages", List.of(java.util.Map.of("role", "user", "content", prompt))));
        try (var listener = new OpenAiServer(guest, "127.0.0.1", 0, new OpenAiPolicy(List.of(key), null, 4096, Set.of()), true, 2).start()) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + listener.getAddress().getPort() + "/v1/chat/completions"))
                .timeout(Duration.ofSeconds(56)).header("Authorization", "Bearer " + key).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var result = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build().send(request, HttpResponse.BodyHandlers.ofString());
            if (result.statusCode() != 200) throw new IllegalStateException("Expected 200; got " + result.statusCode());
            JsonObject message = JsonParser.parseString(result.body()).getAsJsonObject().getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
            Files.writeString(Path.of(args[0]), message.toString());
            var artifacts = message.getAsJsonArray("artifacts");
            if (artifacts == null || artifacts.size() != (images ? 2 : 1)) throw new IllegalStateException("unexpected number of artifacts");
            JsonObject found = artifacts.get(0).getAsJsonObject();
            if (images) {
                if (!message.get("content").getAsString().contains(markup)) throw new IllegalStateException("model rewrote the supplied markup");
                var second = artifacts.get(1).getAsJsonObject();
                if (!"https://example.org/collections/".equals(found.get("source_id").getAsString())
                    || !"HTTPS://bücher.example/ação".equals(second.get("source_id").getAsString())
                    || !"url".equals(second.get("source_kind").getAsString())) throw new IllegalStateException("wrong image reference fields");
            } else if (!"template_widget".equals(found.get("type").getAsString()) || !"checklist".equals(found.get("template").getAsString()) || !"58312".equals(found.getAsJsonObject("data").getAsJsonArray("items").get(0).getAsJsonObject().get("id").getAsString())) throw new IllegalStateException("wrong checklist fields");
            System.out.println(images ? "PASS LIVE HTTP: actual Gemini model text preserved a slash and a Unicode asset host without fetching either URL" : "PASS LIVE artifact HTTP: actual Gemini text transformed into checklist artifact with the correct marker");
        }
    }
}
