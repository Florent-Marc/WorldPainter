package org.pepsoft.worldpainter.util;

import javax.swing.*;
import java.awt.*;

public final class VerticalLabel extends JLabel {
    public VerticalLabel() {}
    public VerticalLabel(String text) { super(text); }

    @Override public Dimension getPreferredSize() {
        Dimension size = super.getPreferredSize();
        return new Dimension(size.height, size.width);
    }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D rotated = (Graphics2D) g.create();
        try {
            rotated.translate(0, getHeight());
            rotated.rotate(-Math.PI / 2);
            painting = true;
            super.paintComponent(rotated);
        } finally {
            painting = false;
            rotated.dispose();
        }
    }

    @Override public int getWidth() { return painting ? super.getHeight() : super.getWidth(); }
    @Override public int getHeight() { return painting ? super.getWidth() : super.getHeight(); }

    private boolean painting;
}
