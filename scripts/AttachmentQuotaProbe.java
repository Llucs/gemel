import com.google.gson.*;
import gemel.*;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Check request attachment quotas against the committed fixtures using the packaged JAR or AAR classes. */
public final class AttachmentQuotaProbe {
    private static final class Backend implements GeminiBackend {
        int calls;
        int files;
        public List<Model> listModels() { return List.of(new Model("auto", 0, "", "Auto", "auto", "fixture", true, "local")); }
        public Model resolveModel(String name) { return listModels().get(0); }
        public ChatSession newChat(String model, Boolean temporary, List<String> metadata, Duration ttl, Integer maxTurns) { throw new UnsupportedOperationException(); }
        public ModelOutput generate(String prompt, GenerationOptions options, Function1<? super String, Unit> delta) {
            calls++;
            files = options.getAttachments().size();
            String text = "Synthetic response";
            if (delta != null) delta.invoke(text);
            return new ModelOutput("c_1", "r_1", "rc_1", "Auto", List.of(new Candidate("rc_1", 0, text, "", true, List.of(), List.of(), List.of())), 0, options.getModel(), "Auto");
        }
    }
    public static void main(String[] args) throws Exception {
        JsonArray cases = JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject()
            .getAsJsonObject("mixed_attachments").getAsJsonArray("count_cases");
        var backend = new Backend();
        var adapter = new OpenAiAdapter(backend);
        int failures = 0;
        for (JsonElement raw : cases) {
            JsonObject test = raw.getAsJsonObject();
            for (JsonElement item : test.getAsJsonArray("http")) {
                JsonObject expected = item.getAsJsonObject();
                boolean stream = expected.get("stream").getAsBoolean();
                JsonObject request = new JsonObject();
                request.addProperty("model", "auto");
                request.addProperty("stream", stream);
                request.add("messages", test.get("messages"));
                int before = backend.calls;
                AdapterResponse result = adapter.request("POST", "/v1/chat/completions", request.toString().getBytes(StandardCharsets.UTF_8), Map.of());
                boolean hasSse = result.getHeaders().getOrDefault("Content-Type", "").startsWith("text/event-stream");
                boolean pass = result.getStatus() == expected.get("status").getAsInt() && hasSse == expected.get("sse").getAsBoolean();
                if (expected.has("error")) {
                    pass &= backend.calls == before && !hasSse && expected.get("error").equals(JsonParser.parseString(result.text()).getAsJsonObject().get("error"));
                } else {
                    pass &= backend.calls == before + 1 && backend.files == test.get("count").getAsInt();
                    if (stream) pass &= result.text().stripTrailing().endsWith("data: [DONE]");
                }
                if (!pass) failures++;
                System.out.printf("%s %s: stream=%s HTTP=%d, backend calls=%d%n", pass ? "PASS" : "FAIL", test.get("name").getAsString(), stream, result.getStatus(), backend.calls - before);
            }
        }
        if (failures != 0) throw new AssertionError(failures + " attachment quota mismatches");
    }
}
