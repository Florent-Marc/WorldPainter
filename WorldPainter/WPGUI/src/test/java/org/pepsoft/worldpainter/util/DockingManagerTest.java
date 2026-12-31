package org.pepsoft.worldpainter.util;

import io.github.andrewauclair.moderndocking.app.Docking;
import org.junit.Test;

import javax.swing.*;
import java.awt.*;
import java.io.ByteArrayInputStream;

import static io.github.andrewauclair.moderndocking.DockingRegion.*;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;

public class DockingManagerTest {
    @Test
    public void restoreDynamicPalette() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        String id = "customLayerPalette.Sol & eau";
        try {
            SwingUtilities.invokeAndWait(() -> {
                owner = new JFrame();
                manager = new DockingManager(owner, new JPanel());
                manager.addFrame(new DockableFrame("tools", "Tools", WEST, 1));
                manager.addFrame(new DockableFrame("layers", "Layers", WEST, 2));
                manager.addFrame(new DockableFrame("brushes", "Brushes", EAST, 1));
                manager.addFrame(new DockableFrame("brushSettings", "Brush Settings", EAST, 2));
                manager.resetToDefault();
                owner.setSize(1000, 800);
                owner.setVisible(true);

                manager.addFrame(new DockableFrame(id, "Sol & eau", WEST, 2));
                Docking.newWindow(id, new Point(50, 50), new Dimension(320, 400));
            });
            // Let Modern Docking finish positioning the floating window on the EDT.
            SwingUtilities.invokeAndWait(() -> {
                Docking.autoHideDockable("tools");
                byte[] layout = manager.getLayoutRawData();
                manager.removeFrame(id);
                assertFalse(Docking.isDockableRegistered(id));

                manager.resetToDefault();
                assertFalse(Docking.isHidden("tools"));
                DockableFrame palette = new DockableFrame(id, "Sol & eau", WEST, 2);
                manager.addFrame(palette);
                assertSame(owner, SwingUtilities.getWindowAncestor(palette));
                manager.loadLayoutFrom(new ByteArrayInputStream(layout));
                assertTrue(Docking.isHidden("tools"));
                assertNotNull(SwingUtilities.getWindowAncestor(palette));
                assertNotSame(owner, SwingUtilities.getWindowAncestor(palette));
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                Docking.uninitialize();
                owner.dispose();
            });
        }
    }

    private JFrame owner;
    private DockingManager manager;
}
