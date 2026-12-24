import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import gemel.GeminiKt;
import gemel.ModelOutput;
import gemel.Turn;
import java.util.Arrays;
import java.util.Locale;

/** Synthetic parser replay. Compare fresh JVMs with the same settings, not network latency. */
public final class CandidateReplayBenchmark {
    private static volatile int check;

    private static String response(int count) {
        JsonArray frame = new JsonArray();
        for (int i = 0; i < 43; i++) frame.add(JsonNull.INSTANCE);
        JsonArray ids = new JsonArray();
        ids.add("c_candidate_replay");
        ids.add("r_candidate_replay");
        frame.set(1, ids);
        JsonArray parts = new JsonArray();
        for (int i = 0; i < count; i++) {
            JsonArray item = new JsonArray();
            item.add("rc_" + i);
            JsonArray text = new JsonArray();
            text.add("Synthetic candidate " + i);
            item.add(text);
            parts.add(item);
        }
        frame.set(4, parts);
        JsonArray envelope = new JsonArray();
        envelope.add("wrb.fr");
        envelope.add(JsonNull.INSTANCE);
        envelope.add(frame.toString());
        JsonArray outer = new JsonArray();
        outer.add(envelope);
        return outer.toString();
    }

    private static void replay(String wire, Turn turn, int count, int iterations) {
        for (int i = 0; i < iterations; i++) {
            ModelOutput value = GeminiKt.parseGuestResponse(wire, "auto", turn, null);
            if (value.getCandidates().size() != count || value.getChosen() != count - 1
                    || value.getSelected().getIndex() != count - 1) {
                throw new AssertionError("Candidate count, order, or selection changed");
            }
            check = value.getSelected().getText().length();
        }
    }

    public static void main(String[] args) {
        int count = Integer.parseInt(args[0]);
        int iterations = Math.max(100, 8000 / count);
        String wire = response(count);
        Turn initial = new Turn("", "", "", 0);
        for (int i = 0; i < 8; i++) replay(wire, initial, count, iterations);
        long[] samples = new long[11];
        for (int i = 0; i < samples.length; i++) {
            long start = System.nanoTime();
            replay(wire, initial, count, iterations);
            samples[i] = (System.nanoTime() - start) / iterations;
        }
        Arrays.sort(samples);
        System.out.printf(Locale.ROOT, "%d %d %d %d%n", count, samples[0], samples[5], samples[10]);
    }
}
