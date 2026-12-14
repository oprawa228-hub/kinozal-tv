import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Run java scripts/LauncherAssets.java at the repo root after replacing the two master PNGs. */
public class LauncherAssets {
    private static final Path RES = Path.of("app/src/main/res");

    public static void main(String[] args) throws IOException {
        var square = ImageIO.read(RES.resolve("drawable-nodpi/mark.png").toFile());
        var wide = ImageIO.read(RES.resolve("drawable-xxxhdpi/banner.png").toFile());
        if (square.getWidth() != 512 || square.getHeight() != 512 ||
                wide.getWidth() != 640 || wide.getHeight() != 360) {
            throw new IllegalArgumentException("Expected 512x512 and 640x360 masters");
        }
        String[] buckets = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        int[] dpi = {160, 240, 320, 480, 640};
        // The red gradient in the supplied square is linear across each row. Recover
        // white coverage from the green channel, including the antialiased play cutout.
        // All edges come from the original pixels. No second drawing of the logo.
        var mask = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 512; y++) {
            int left = green(square, 0, y), right = green(square, 511, y);
            for (int x = 0; x < 512; x++) {
                double bg = left + (right - left) * x / 511.0;
                int alpha = (int) Math.round(255 * (green(square, x, y) - bg) / (255 - bg));
                if (alpha <= 2) continue;
                mask.setRGB(x, y, (alpha << 24) | 0xffffff);
            }
        }
        // Android 8+ masks the 72dp visible tile. Keep 18dp extra on each side.
        for (int i = 0; i < dpi.length; i++) {
            String dir = "drawable-" + buckets[i] + "/";
            if (dpi[i] < 640) {
                write(dir + "banner.png", scaled(wide, dpi[i], dpi[i] * 9 / 16, 0));
            }
            int visible = 72 * dpi[i] / 160;
            var layer = scaled(mask, visible, visible, visible / 4);
            double center = (layer.getWidth() - 1) / 2.0;
            for (int y = 0; y < layer.getHeight(); y++) {
                for (int x = 0; x < layer.getWidth(); x++) {
                    if ((layer.getRGB(x, y) >>> 24) != 0 &&
                            Math.hypot(x - center, y - center) > 33 * dpi[i] / 160.0) {
                        throw new IllegalArgumentException("Mark extends beyond the 66dp safe circle");
                    }
                }
            }
            write(dir + "tube_foreground.png", layer);
        }
    }

    private static int green(BufferedImage source, int x, int y) {
        return (source.getRGB(x, y) >>> 8) & 255;
    }

    private static BufferedImage scaled(BufferedImage source, int w, int h, int margin) {
        var result = new BufferedImage(w + 2 * margin, h + 2 * margin,
                margin == 0 ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        g.drawImage(source.getScaledInstance(w, h, Image.SCALE_AREA_AVERAGING), margin, margin, null);
        g.dispose();
        return result;
    }

    private static void write(String name, BufferedImage image) throws IOException {
        Path file = RES.resolve(name);
        Files.createDirectories(file.getParent());
        ImageIO.write(image, "png", file.toFile());
    }
}
