import gemel.AdapterResponse;
import gemel.OpenAiAdapter;
import java.util.Map;

/** Tests the shared adapter in either the published JVM JAR or the Android AAR's classes.jar. */
public final class RouteContractProbe {
    private static final byte[] EMPTY = new byte[0];
    public static void main(String[] args) {
        OpenAiAdapter api = new OpenAiAdapter();
        int passed = 0;
        int failed = 0;
        String query = "?x=a%2Fb&x=a+b&trace=%E2%9C%93&literal=%23&empty=";
        String[][] cases = {
            {"GET", "/healthz/" + query, "307", "/healthz" + query},
            {"GET", "/models/" + query, "307", "/models" + query},
            {"POST", "/v1/chat/completions/" + query, "307", "/v1/chat/completions" + query},
            {"POST", "/conversations/fixture/messages/" + query, "307", "/conversations/fixture/messages" + query},
            {"GET", "/healthz?x=1", "200", null},
            {"GET", "/unknown/?x=1", "404", null},
            {"GET", "/healthz/?external=https%3A%2F%2Fexample.invalid%2F", "307", "/healthz?external=https%3A%2F%2Fexample.invalid%2F"},
            {"GET", "/healthz/?raw=one\r\ntwo", "307", "/healthz"},
            {"GET", "/healthz/?", "307", "/healthz"},
        };
        for (String[] scenario : cases) {
            AdapterResponse r = api.request(scenario[0], scenario[1], EMPTY, Map.of("Host", "elsewhere.invalid"));
            String location = r.getHeaders().get("Location");
            boolean ok = r.getStatus() == Integer.parseInt(scenario[2]) && java.util.Objects.equals(location, scenario[3])
                && (r.getStatus() != 307 || r.getBody().length == 0);
            System.out.printf("%s %s %s: status=%d, query=%s%n", ok ? "PASS" : "FAIL", scenario[0], scenario[1].split("[?]", 2)[0], r.getStatus(), location != null && location.contains("?"));
            if (ok) passed++; else failed++;
        }
        System.out.println("Route contract: " + passed + " passed, " + failed + " failed");
        if (failed != 0) throw new AssertionError("route contract differs");
    }
}
