package org.pepsoft.worldpainter.brushes;

import org.junit.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.RescaleOp;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.Assert.assertEquals;

public class BrushStrengthTest {
    @Test
    public void bitmapMatchesByteRescaling() throws IOException {
        BufferedImage image = new BufferedImage(17, 17, BufferedImage.TYPE_BYTE_GRAY);
        for (int i = 0; i < 256; i++) {
            image.getRaster().setSample(i % 17, i / 17, 0, i);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        BitmapBrush brush = new BitmapBrush(new ByteArrayInputStream(out.toByteArray()), "gradient");
        brush.setRadius(8);
        for (int percent = 0; percent <= 100; percent++) {
            float level = percent / 100f;
            brush.setLevel(level);
            BufferedImage expected = new RescaleOp(level, 0, null).filter(image, null);
            for (int i = 0; i < 256; i++) {
                int x = i % 17, y = i / 17;
                assertEquals(i / 255f, brush.getFullStrength(x - 8, y - 8), 0f);
                assertEquals(expected.getRaster().getSample(x, y, 0) / 255f, brush.getStrength(x - 8, y - 8), 0f);
            }
        }
        Brush copy = brush.clone();
        copy.setLevel(0f);
        assertEquals(1f, brush.getStrength(-8, 7), 0f);
        assertEquals(0f, copy.getStrength(-8, 7), 0f);
    }

    @Test
    public void symmetricBrushKeepsIndependentStrengths() {
        SymmetricBrush brush = SymmetricBrush.DOME_CIRCLE.clone();
        brush.setRadius(10);
        SymmetricBrush copy = brush.clone();
        copy.setRadius(5);
        for (float level : new float[] { 0f, 0.37f, 1f }) {
            brush.setLevel(level);
            assertEquals(0.8f * level, brush.getStrength(-6, 0), 0.000001f);
            assertEquals(0.8f, brush.getFullStrength(6, 0), 0.000001f);
            assertEquals(0.8f, copy.getStrength(3, 0), 0.000001f);
        }
    }
}
