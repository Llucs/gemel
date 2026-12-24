import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import gemel.AdapterResponse;
import gemel.GeminiBackend;
import gemel.OpenAiAdapter;
import gemel.ToolValidation;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Runs the behavioral prompt-limit and schema cases against a packaged JVM/AAR classpath. */
public final class PromptLimitProbe {
    public static void main(String[] args) throws Exception {
        JsonObject test = JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject();
        GeminiBackend backend = (GeminiBackend) Proxy.newProxyInstance(GeminiBackend.class.getClassLoader(),
            new Class<?>[]{GeminiBackend.class}, (proxy, method, values) -> { throw new AssertionError("Unexpected backend call: " + method.getName()); });
        OpenAiAdapter api = new OpenAiAdapter(backend);
        int failures = 0;
        for (var value : test.getAsJsonObject("http").getAsJsonArray("prompt_limits")) {
            JsonObject c = value.getAsJsonObject();
            JsonObject request = test.getAsJsonObject("http").getAsJsonObject("request").deepCopy();
            String prompt = c.get("char").getAsString().repeat(c.get("size").getAsInt());
            request.getAsJsonArray("messages").get(0).getAsJsonObject().addProperty("content", prompt);
            c.getAsJsonObject("flags").entrySet().forEach(e -> request.add(e.getKey(), e.getValue()));
            AdapterResponse response = api.request("POST", "/v1/chat/completions", request.toString().getBytes(StandardCharsets.UTF_8), Map.of());
            var error = JsonParser.parseString(response.text()).getAsJsonObject().get("error");
            boolean pass = response.getStatus() == 400 && c.get("error").equals(error);
            if (!pass) failures++;
            System.out.println((pass ? "PASS " : "FAIL ") + c.get("name").getAsString() + " HTTP " + response.getStatus() + " " + error);
        }
        for (var value : test.getAsJsonArray("schema_rejections")) {
            JsonObject c = value.getAsJsonObject();
            String error = null;
            try { ToolValidation.INSTANCE.validateSchema(c.get("schema"), "schema", 0); }
            catch (IllegalArgumentException bad) { error = bad.getMessage(); }
            boolean pass = c.get("error").getAsString().equals(error);
            if (!pass) failures++;
            System.out.println((pass ? "PASS " : "FAIL ") + c.get("schema") + " " + error);
        }
        if (failures > 0) throw new AssertionError(failures + " contract mismatches");
    }
}
