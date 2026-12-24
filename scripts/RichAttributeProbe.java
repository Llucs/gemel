import com.google.gson.*;
import gemel.RichContentKt;
import java.nio.file.Files;
import java.nio.file.Path;

/** Check declarative rich content using the exact published classes and committed fixtures. */
public final class RichAttributeProbe {
    public static void main(String[] args) throws Exception {
        var cases = JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject().getAsJsonArray("rich");
        var codec = new GsonBuilder().serializeNulls().create();
        int i = 0, failures = 0;
        for (var raw : cases) {
            var test = raw.getAsJsonObject();
            var result = codec.toJsonTree(RichContentKt.parseRichContent(test.get("input").getAsString()));
            boolean pass = result.equals(test.get("result"));
            if (!pass) failures++;
            System.out.printf("%s rich case %d%n", pass ? "PASS" : "FAIL", i++);
        }
        if (failures != 0) throw new AssertionError(failures + " rich artifact mismatches");
    }
}
