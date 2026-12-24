import gemel.ChatSession;
import gemel.GeminiGuest;
import gemel.ModelOutput;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicLong;
import kotlin.Unit;

class KotlinLatency {
    private static double ms(long ns) { return ns / 1_000_000.0; }
    public static void main(String[] args) {
        var guest = new GeminiGuest(Duration.ofSeconds(45), "pt-BR", false, false, false);
        ChatSession session = null;
        for (String phase : new String[]{"cold", "warm"}) {
            long start = System.nanoTime();
            if (session == null) {
                guest.listModels();
                session = guest.newChat("auto", false, null, Duration.ofMinutes(30), 100);
            }
            long ready = System.nanoTime();
            var first = new AtomicLong();
            ModelOutput out = session.generate("Responda somente com o código 73418.", "auto", Collections.emptyList(), delta -> {
                if (!delta.isBlank()) first.compareAndSet(0, System.nanoTime());
                return Unit.INSTANCE;
            });
            long end = System.nanoTime();
            if (!out.getText().contains("73418") || first.get() == 0) throw new IllegalStateException("expected live response and a text callback");
            System.out.printf(java.util.Locale.ROOT, "Kotlin %s catalog_ms=%.1f first_text_ms=%.1f complete_ms=%.1f backend=%s%n", phase, ms(ready-start), ms(first.get()-start), ms(end-start), out.getBackendModel());
        }
    }
}
