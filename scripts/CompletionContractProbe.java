import com.google.gson.*;
import gemel.*;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Compare the compiled JVM or AAR shared adapter with local completion fixtures. */
public final class CompletionContractProbe {
    private static final class Backend implements GeminiBackend {
        private final JsonObject texts;
        int calls;
        Backend(JsonObject texts) { this.texts = texts; }
        public List<Model> listModels() { return List.of(new Model("auto", 0, "", "Auto", "auto", "fixture", true, "local")); }
        public Model resolveModel(String ignored) { return listModels().get(0); }
        public ChatSession newChat(String model, Boolean temporary, List<String> metadata, Duration ttl, Integer maxTurns) { throw new UnsupportedOperationException(); }
        public ModelOutput generate(String prompt, GenerationOptions options, Function1<? super String, Unit> onDelta) {
            calls++;
            String key = prompt.split("\\n", 2)[0];
            if (key.equals("after") && onDelta != null) onDelta.invoke("texto parcial");
            if (key.equals("before") || key.equals("after")) raise(new IOException("synthetic upstream read failure"));
            String text = texts.get(key).getAsString();
            Candidate answer = new Candidate("rc_fixture", 0, text, "", true, List.of(), List.of(), List.of());
            return new ModelOutput("c_fixture", "r_fixture", "rc_fixture", "Fixture", List.of(answer), 0, "auto", "Fixture");
        }
    }
    // GeminiBackend's Kotlin signature does not declare checked exceptions. Inject I/O failure as a backend would throw it.
    @SuppressWarnings("unchecked") private static <T extends Throwable> void raise(Throwable error) throws T { throw (T) error; }
    private static JsonElement normalize(JsonElement node) {
        if (node.isJsonObject()) {
            JsonObject out = new JsonObject();
            node.getAsJsonObject().entrySet().forEach(e -> { if (!List.of("id", "created").contains(e.getKey())) out.add(e.getKey(), normalize(e.getValue())); });
            return out;
        }
        if (node.isJsonArray()) {
            JsonArray out = new JsonArray();
            node.getAsJsonArray().forEach(e -> out.add(normalize(e)));
            return out;
        }
        return node;
    }
    private static AdapterResponse request(OpenAiAdapter api, String req) {
        return api.request("POST", "/v1/chat/completions", req.getBytes(StandardCharsets.UTF_8), Map.of());
    }
    public static void main(String[] args) throws Exception {
        JsonObject contract = JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject().getAsJsonObject("completion_contract");
        Backend backend = new Backend(contract.getAsJsonObject("response_texts"));
        OpenAiAdapter api = new OpenAiAdapter(backend);
        int failures = 0;
        for (var test : contract.getAsJsonArray("cases")) {
            JsonObject c = test.getAsJsonObject(); JsonObject req = c.getAsJsonObject("request").deepCopy();
            String raw = c.has("request_raw") && !c.get("request_raw").isJsonNull() ? c.get("request_raw").getAsString() : null;
            int before = backend.calls;
            AdapterResponse sync = request(api, raw == null ? req.toString() : raw);
            req.addProperty("stream", true);
            AdapterResponse stream = request(api, raw == null ? req.toString() : "{\"stream\":true," + raw.substring(1));
            if (c.has("schema_guard") && !c.get("schema_guard").isJsonNull()) {
                boolean pass = backend.calls == before;
                for (var result : List.of(sync, stream)) {
                    String contentType = result.getHeaders().getOrDefault("Content-Type", "");
                    if (result.getStatus() != 400 || !contentType.startsWith("application/json")) pass = false;
                    else {
                        var body = JsonParser.parseString(result.text()).getAsJsonObject().getAsJsonObject("error");
                        pass &= body.get("message").equals(c.get("schema_guard")) && "invalid_request_error".equals(body.get("type").getAsString());
                    }
                }
                if (!pass) failures++;
                System.out.printf("%s %s: early schema rejection, HTTP %d/%d, backend calls=%d%n", pass ? "PASS" : "FAIL", c.get("name").getAsString(), sync.getStatus(), stream.getStatus(), backend.calls - before);
                continue;
            }
            boolean syncPass = c.get("status").getAsInt() == sync.getStatus() && c.get("body").equals(normalize(JsonParser.parseString(sync.text())));
            List<String> frames = stream.text().lines().filter(l -> l.startsWith("data: ")).map(l -> l.substring(6)).collect(Collectors.toList());
            boolean done = !frames.isEmpty() && frames.get(frames.size() - 1).equals("[DONE]") && frames.stream().filter("[DONE]"::equals).count() == 1;
            JsonArray payloads = new JsonArray();
            frames.stream().filter(f -> !f.equals("[DONE]")).map(JsonParser::parseString).map(CompletionContractProbe::normalize).forEach(payloads::add);
            boolean streamPass = stream.getStatus() == 200 && done == c.get("done").getAsBoolean() && c.get("events").equals(payloads);
            if (!syncPass || !streamPass) failures++;
            System.out.printf("%s %s: sync=%s (HTTP %d), SSE=%s (HTTP %d, frames=%d, DONE=%s)%n",
                syncPass && streamPass ? "PASS" : "FAIL", c.get("name").getAsString(), syncPass, sync.getStatus(), streamPass, stream.getStatus(), frames.size(), done);
        }
        if (failures != 0) throw new AssertionError(failures + " completion contract mismatches");
    }
}
