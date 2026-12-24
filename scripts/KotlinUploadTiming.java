import com.google.gson.JsonParser;
import gemel.Attachment;
import gemel.GeminiGuest;
import gemel.GuestOperation;
import gemel.GuestStage;
import gemel.GuestTiming;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import kotlin.Unit;

class KotlinUploadTiming {
    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        var userFile = Attachment.Companion.of(file.getFileName().toString(), Files.readAllBytes(file), null);
        var guest = new GeminiGuest(Duration.ofSeconds(45), "pt-BR", false, false, false);
        var chat = guest.newChat("auto", false, null, Duration.ofMinutes(30), 100);
        var restored = JsonParser.parseString("[{\"role\":\"user\",\"content\":\"This is a reading test.\"},{\"role\":\"assistant\",\"content\":\"Okay.\"},{\"role\":\"user\",\"content\":\"Read the attached file. Reply only with the number in the file.\"}]").getAsJsonArray();
        var events = new ArrayList<GuestTiming>();
        long start = System.nanoTime();
        var output = guest.measureCalls(mark -> { events.add(mark); return Unit.INSTANCE; }, () ->
                chat.generate(restored, List.of(userFile), "auto", ignored -> Unit.INSTANCE));
        if (!output.getText().matches("(?s).*\\b74681\\b.*")) throw new IllegalStateException("upload response lacks the synthetic marker");
        long uploadEnd = 0;
        long generationStart = 0;
        for (var event : events) {
            if (event.getOperation() == GuestOperation.UPLOAD && event.getStage() == GuestStage.RESPONSE_CLOSED) uploadEnd = event.getAtNanos();
            if (event.getOperation() == GuestOperation.GENERATE && event.getStage() == GuestStage.REQUEST_START) generationStart = event.getAtNanos();
        }
        if (uploadEnd == 0 || generationStart < uploadEnd) throw new IllegalStateException("missing the completed upload before generation");
        System.out.printf(java.util.Locale.ROOT,"PASS live Kotlin upload with restored messages: marker 74681; upload complete %.3f s; generation begins %.3f s; actual backend %s%n", (uploadEnd-start)/1e9, (generationStart-start)/1e9, output.getBackendModel());
    }
}
