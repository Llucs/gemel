import gemel.ChatSession;
import gemel.GeminiGuest;
import gemel.GuestOperation;
import gemel.GuestStage;
import gemel.GuestTiming;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import kotlin.Unit;

class KotlinPhases {
    public static void main(String[] args) {
        var guest = new GeminiGuest(Duration.ofSeconds(45), "pt-BR", false, false, false);
        var chat = new ChatSession[1];
        for (String phase : args.length == 0 ? new String[]{"cold", "warm"} : new String[]{"cold"}) {
            long start = System.nanoTime();
            var events = new ArrayList<GuestTiming>();
            var output = guest.measureCalls(mark -> { events.add(mark); return Unit.INSTANCE; }, () -> {
                if (chat[0] == null) {
                    guest.listModels();
                    chat[0] = guest.newChat("auto", false, null, Duration.ofMinutes(30), 100);
                }
                return chat[0].generate("Responda somente com o código 73418.", "auto", Collections.emptyList(), ignored -> Unit.INSTANCE);
            });
            if (!output.getText().contains("73418")) throw new IllegalStateException("real response did not include expected marker");
            long prior = 0L;
            for (var event : events) {
                if (event.getAtNanos() < prior) throw new IllegalStateException("timings were not monotonic");
                prior = event.getAtNanos();
                System.out.printf(Locale.ROOT, "%s %s %s %.3f ms%n", phase, event.getOperation(), event.getStage(), (event.getAtNanos() - start) / 1e6);
            }
            var generated = events.stream().filter(it -> it.getOperation() == GuestOperation.GENERATE).map(GuestTiming::getStage).collect(java.util.stream.Collectors.toList());
            var expected = java.util.List.of(GuestStage.REQUEST_START, GuestStage.RESPONSE_HEADERS, GuestStage.FIRST_BODY_BYTES, GuestStage.FIRST_TEXT_FRAME_READY, GuestStage.FIRST_USEFUL_DELTA, GuestStage.RESPONSE_CLOSED, GuestStage.GENERATION_COMPLETE);
            if (!generated.equals(expected)) throw new IllegalStateException("missing or misordered generation stages: " + generated);
            System.out.printf("%s actual backend: %s%n", phase, output.getBackendModel());
        }
    }
}
