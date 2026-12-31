/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */

package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;

import javax.swing.*;

/**
 *
 * @author pepijn
 */
public class Smooth extends AbstractBrushOperation {
    public Smooth(WorldPainter view) {
        super("Smooth", "Smooth the terrain out", view, 100, "operation.smooth");
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            // Probably some kind of race condition
            return;
        }

        int radius = getEffectiveRadius(), diameter = radius * 2 + 1;
        SmoothingWindow window = new SmoothingWindow(diameter + 10);
        boolean applyTheme = options.isApplyTheme();
        dimension.setEventsInhibited(true);
        try {
            for (int x = 0; x < diameter + 10; x++) {
                for (int y = 0; y < diameter + 10; y++) {
                    window.push(y, dimension.getHeightAt(centreX - radius + x - 5, centreY - radius + y - 5));
                }
                window.advance();
                if (x >= 10) {
                    for (int y = 5; y < diameter + 5; y++) {
                        float strength = dynamicLevel * getStrength(centreX, centreY, centreX + x - radius - 10, centreY + y - radius - 5);
                        if (strength > 0.0f) {
                            float newHeight = strength * window.average(y) + (1 - strength) * window.centre(y);
                            dimension.setHeightAt(x + centreX - radius - 10, y + centreY - radius - 5, newHeight);
                            if (applyTheme) {
                                dimension.applyTheme(x + centreX - radius - 10, y + centreY - radius - 5);
                            }
                        }
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
    }
    
    private final TerrainShapingOptions<Smooth> options = new TerrainShapingOptions<>();
    private final TerrainShapingOptionsPanel optionsPanel = new TerrainShapingOptionsPanel("Smooth", "<p>Click to smooth the terrain out", options);
}
