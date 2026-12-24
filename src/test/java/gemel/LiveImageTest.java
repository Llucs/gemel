package gemel;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

public class LiveImageTest {
    public static void main(String[] args) throws Exception {
        BufferedImage image = new BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.GREEN);
            graphics.fillRect(0, 0, 48, 48);
        } finally {
            graphics.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", bytes)) throw new AssertionError("Could not make the synthetic PNG");
        var attachment = Attachment.Companion.image(bytes.toByteArray(), "synthetic-color.png");
        var client = new GeminiGuest(Duration.ofSeconds(30), "pt-BR", false, true);
        var result = client.ask("What color fills the attached image? Reply with one word in Portuguese.", "auto", List.of(attachment));
        if (!result.getText().toLowerCase(Locale.ROOT).contains("verde")) throw new AssertionError("The live answer did not identify the synthetic image colour");
        System.out.println("LIVE image: generated PNG uploaded to the guest service, which identified green");
    }
}
