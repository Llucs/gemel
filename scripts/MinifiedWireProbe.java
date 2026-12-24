import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import gemel.AdapterResponse;
import gemel.Attachment;
import gemel.Candidate;
import gemel.ChatSession;
import gemel.Citation;
import gemel.GeminiBackend;
import gemel.GenerationOptions;
import gemel.Model;
import gemel.ModelOutput;
import gemel.OpenAiAdapter;
import gemel.Turn;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/** Real serializer regression over optimized AAR classfiles; no network calls. */
public final class MinifiedWireProbe {
    private static final String BODY = "{\"model\":\"auto\",\"messages\":[{\"role\":\"user\",\"content\":\"Synthetic test\"}],\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"somar\",\"parameters\":{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"integer\"}},\"required\":[\"n\"]}}}],\"tool_choice\":\"required\"}";
    private static final String REPLY = "<|tool_call|>{\"name\":\"somar\",\"arguments\":{\"n\":7}}<|end_tool_call|>";
    private static final class Backend implements GeminiBackend {
        private final Model model = new Model("auto", 0, "", "Auto", "auto", "synthetic", true, "fixture");
        public List<Model> listModels() { return List.of(model); }
        public Model resolveModel(String ignored) { return model; }
        public ChatSession newChat(String model, Boolean temporary, List<String> metadata, Duration ttl, Integer maxTurns) { throw new UnsupportedOperationException(); }
        public ModelOutput generate(String prompt, GenerationOptions options, Function1<? super String, Unit> onDelta) {
            if (!prompt.contains("\"name\":\"somar\"")) throw new AssertionError("tool specification was not sent");
            Candidate candidate = new Candidate("rc_fixture", 0, REPLY, "", true,
                List.of(new Citation("https://example.org/", "Referência")), List.of(), List.of());
            return new ModelOutput("c_fixture", "r_fixture", "rc_fixture", "Auto", List.of(candidate), 0, "auto", "Auto");
        }
    }
    private static String text(JsonObject parent, String key) {
        JsonElement item = parent.get(key);
        return item == null || item.isJsonNull() ? null : item.getAsString();
    }
    private static boolean tool(JsonObject call) {
        if (!"function".equals(text(call,"type")) || text(call,"id") == null || !call.has("function")) return false;
        JsonObject fun = call.getAsJsonObject("function");
        return "somar".equals(text(fun,"name")) && "{\"n\":7}".equals(text(fun,"arguments"));
    }
    private static boolean citations(JsonObject holder) {
        if (!holder.has("citations") || holder.getAsJsonArray("citations").size() != 1) return false;
        JsonObject cite = holder.getAsJsonArray("citations").get(0).getAsJsonObject();
        return "https://example.org/".equals(text(cite,"url")) && "Referência".equals(text(cite,"title"));
    }
    public static void main(String[] args) {
        OpenAiAdapter api = new OpenAiAdapter(new Backend());
        AdapterResponse response = api.request("POST", "/v1/chat/completions", BODY.getBytes(StandardCharsets.UTF_8), Map.of());
        if (response.getStatus() != 200) throw new AssertionError("normal request did not return 200");
        JsonObject normal = JsonParser.parseString(new String(response.getBody(), StandardCharsets.UTF_8)).getAsJsonObject()
            .getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
        boolean normalTool = tool(normal.getAsJsonArray("tool_calls").get(0).getAsJsonObject());
        boolean normalCite = citations(normal);
        String streamingBody = "{\"stream\":true," + BODY.substring(1);
        AdapterResponse streaming = api.request("POST", "/v1/chat/completions", streamingBody.getBytes(StandardCharsets.UTF_8), Map.of());
        if (streaming.getStatus() != 200) throw new AssertionError("stream request did not return 200");
        String sse = new String(streaming.getBody(), StandardCharsets.UTF_8);
        List<JsonObject> frames = sse.lines().filter(line -> line.startsWith("data: {")).map(line -> JsonParser.parseString(line.substring(6)).getAsJsonObject()).collect(java.util.stream.Collectors.toList());
        JsonObject first = frames.get(0).getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("delta")
            .getAsJsonArray("tool_calls").get(0).getAsJsonObject();
        boolean sseTool = tool(first) && first.get("index").getAsInt() == 0;
        boolean sseCite = citations(frames.get(frames.size()-1));
        if (!(normalTool && normalCite && sseTool && sseCite && sse.contains("data: [DONE]"))) {
            throw new AssertionError("wire keys: JSON tool="+normalTool+", JSON citation="+normalCite+", SSE tool="+sseTool+", SSE citation="+sseCite);
        }
        System.out.println("PASS JSON and SSE tool/citation fields from optimized AAR bytecode");
    }
}
