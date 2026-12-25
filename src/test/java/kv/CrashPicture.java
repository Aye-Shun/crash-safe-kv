package kv;

import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import kv.FakeDisk.Sync;

/** Draws the README's picture: one dot for each crash that {@link CrashTest} makes. */
final class CrashPicture {
    private static final int DOT = 2;
    private static final int LEFT = 8;
    private static final int COLUMN = 484;
    private static final int TITLE = 74;
    private static final int ROW = TITLE + CrashTest.RUNS * DOT + 44;

    private record Panel(String title, EnumSet<Sync> skipped) {}

    private record Theme(String name, Color back, Color ink, Color quiet, Color safe, Color lost) {}

    public static void main(String[] args) throws IOException {
        System.setProperty("java.awt.headless", "true");
        var panels = List.of(
                new Panel("Nothing skipped", EnumSet.noneOf(Sync.class)),
                new Panel("No log sync", EnumSet.of(Sync.LOG)),
                new Panel("No table sync", EnumSet.of(Sync.TABLE)),
                new Panel("No manifest sync", EnumSet.of(Sync.MANIFEST)),
                new Panel("No folder sync before rename", EnumSet.of(Sync.FOLDER_BEFORE_RENAME)),
                new Panel("No folder sync after rename", EnumSet.of(Sync.FOLDER_AFTER_RENAME)));
        // Longest run first, so the ragged edge is only on one side.
        int[] seeds = IntStream.range(0, CrashTest.RUNS).boxed()
                .sorted(Comparator.comparing(CrashTest::stepsWithoutACrash).reversed()).mapToInt(Integer::intValue).toArray();
        boolean[][][] lost = panels.stream().map(panel -> Arrays.stream(seeds).parallel().mapToObj(seed -> {
            var row = new boolean[CrashTest.stepsWithoutACrash(seed)];
            for (int step = 1; step <= row.length; step++) {
                row[step - 1] = !CrashTest.crashAt(seed, step, panel.skipped()).isEmpty();
            }
            return row;
        }).toArray(boolean[][]::new)).toArray(boolean[][][]::new);

        for (Theme theme : List.of(
                new Theme("light", Color.WHITE, new Color(0x1f2328), new Color(0x59636e), new Color(0xa9cdf5), new Color(0xe0561b)),
                new Theme("dark", new Color(0x0d1117), new Color(0xf0f6fc), new Color(0x9198a1), new Color(0x1d4b80), new Color(0xf47b3a)))) {
            var image = new BufferedImage(3 * COLUMN, 2 * ROW - 30, BufferedImage.TYPE_INT_RGB);
            var g = image.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(theme.back());
            g.fillRect(0, 0, image.getWidth(), image.getHeight());
            for (int i = 0; i < panels.size(); i++) {
                int x = LEFT + i % 3 * COLUMN;
                int y = i / 3 * ROW;
                int count = 0;
                int crashes = 0;
                for (int run = 0; run < lost[i].length; run++) {
                    for (int step = 0; step < lost[i][run].length; step++) {
                        g.setColor(lost[i][run][step] ? theme.lost() : theme.safe());
                        g.fillRect(x + step * DOT, y + TITLE + run * DOT, DOT, DOT);
                        count += lost[i][run][step] ? 1 : 0;
                        crashes++;
                    }
                }
                g.setColor(theme.ink());
                g.setFont(new Font("Helvetica Neue", Font.BOLD, 28));
                g.drawString(panels.get(i).title(), x, y + 28);
                g.setColor(theme.quiet());
                g.setFont(new Font("Helvetica Neue", Font.PLAIN, 25));
                g.drawString("%,d of %,d lost data".formatted(count, crashes), x, y + 60);
            }
            g.dispose();
            ImageIO.write(image, "png", new File("docs/crashes-" + theme.name() + ".png"));
        }
        System.out.println("longest run: " + lost[0][0].length + " steps");
    }
}
