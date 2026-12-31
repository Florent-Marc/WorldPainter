package org.pepsoft.worldpainter.util;

import io.github.andrewauclair.moderndocking.app.Docking;
import io.github.andrewauclair.moderndocking.app.DockingState;
import io.github.andrewauclair.moderndocking.app.RootDockingPanel;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import javax.xml.stream.XMLStreamException;
import java.awt.*;
import java.io.*;
import java.util.ArrayList;
import java.util.List;

import static io.github.andrewauclair.moderndocking.DockingRegion.*;

public final class DockingManager {
    public DockingManager(JFrame owner, Component view) {
        this.owner = owner;
        Docking.initialize(owner);
        RootDockingPanel root = new RootDockingPanel(owner);
        root.setAutoHideSupported(true);
        owner.add(root, BorderLayout.CENTER);
        workspace.add(view);
        Docking.registerDockable(workspace);
    }

    public void addFrame(DockableFrame frame) {
        Docking.registerDockable(frame);
        frames.add(frame);
        if (ready) {
            place(frame);
        }
    }

    public void removeFrame(String id) {
        DockableFrame frame = getFrame(id);
        if (frames.remove(frame)) {
            Docking.deregisterDockable(frame);
        }
    }

    public DockableFrame getFrame(String id) {
        return frames.stream().filter(f -> f.getKey().equals(id)).findFirst().orElse(null);
    }

    public void showFrame(String id) {
        Docking.display(id);
    }

    public void activateFrame(String id) {
        showFrame(id);
    }

    // Panels in the same row share a tab group. Split successive rows below it.
    private void place(DockableFrame frame) {
        DockableFrame above = null;
        for (DockableFrame other : frames) {
            if (other == frame || other.side != frame.side || !Docking.isDocked(other) || Docking.isHidden(other)) {
                continue;
            }
            if (other.row == frame.row) {
                Docking.dock(frame, other, CENTER);
                return;
            }
            if (other.row == frame.row - 1) {
                above = other;
            }
        }
        if (above == null) {
            Docking.dock(frame, owner, frame.side, frame.side == WEST ? 0.30 : 0.20);
        } else {
            Docking.dock(frame, above, SOUTH, frame.row == 3 ? 0.68 : (frame.side == WEST ? 0.76 : 0.62));
        }
    }

    public void resetToDefault() {
        for (DockableFrame frame : frames) {
            if (Docking.isHidden(frame)) {
                Docking.autoShowDockable(frame);
            }
            Docking.undock(frame);
        }
        Docking.dock(workspace, owner);
        frames.forEach(this::place);
        ready = true;
        showFrame("layers");
        showFrame("brushes");
        showFrame("brushSettings");
    }

    public byte[] getLayoutRawData() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            Docking.getSingleInstance().getLayoutPersistence()
                    .saveLayoutToOutputStream(out, DockingState.getApplicationLayout());
            return out.toByteArray();
        } catch (XMLStreamException e) {
            throw new IllegalStateException("Could not save panel layout", e);
        }
    }

    public void loadLayoutFrom(InputStream in) {
        try {
            DockingState.restoreApplicationLayout(Docking.getSingleInstance().getLayoutPersistence()
                    .loadApplicationLayoutFromInputStream(in));
            if (!Docking.isDocked(workspace)) {
                resetToDefault();
                return;
            }
            ready = true;
            for (DockableFrame frame : frames) {
                if (!Docking.isDocked(frame) && !Docking.isHidden(frame)) {
                    place(frame);
                }
            }
        } catch (XMLStreamException | RuntimeException e) {
            LoggerFactory.getLogger(DockingManager.class).warn("Restoring default panel layout", e);
            resetToDefault();
        }
    }

    private final JFrame owner;
    private final DockableFrame workspace = new DockableFrame("workspace", "WorldPainter", CENTER, 0);
    private final List<DockableFrame> frames = new ArrayList<>();
    private boolean ready;
}
