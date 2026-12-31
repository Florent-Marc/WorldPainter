package org.pepsoft.worldpainter.util;

import io.github.andrewauclair.moderndocking.Dockable;
import io.github.andrewauclair.moderndocking.DockingRegion;
import io.github.andrewauclair.moderndocking.app.Docking;

import javax.swing.*;
import java.awt.*;

public final class DockableFrame extends JPanel implements Dockable {
    DockableFrame(String id, String title, DockingRegion side, int row) {
        super(new BorderLayout());
        this.id = id;
        this.title = title;
        this.side = side;
        this.row = row;
    }

    public String getKey() { return id; }
    @Override public String getPersistentID() { return id; }
    @Override public String getTabText() { return title; }
    @Override public Icon getIcon() { return icon; }
    @Override public boolean isWrappableInScrollpane() { return side != DockingRegion.CENTER; }
    @Override public boolean isClosable() { return false; }
    @Override public boolean isMinMaxAllowed() { return false; }
    @Override public boolean isAutoHideAllowed() { return side != DockingRegion.CENTER; }
    @Override public boolean isFloatingAllowed() { return side != DockingRegion.CENTER; }

    public void setFrameIcon(Icon icon) {
        this.icon = icon;
        if (Docking.isDockableRegistered(id)) {
            Docking.updateTabInfo(this);
        }
    }

    public void rename(String newId, String name) {
        boolean registered = Docking.isDockableRegistered(id);
        if (registered) {
            Docking.deregisterDockable(this);
        }
        id = newId;
        title = name;
        setToolTipText(name);
        if (registered) {
            Docking.registerDockable(this);
            Docking.dock(this, "layers", DockingRegion.CENTER);
        }
    }

    final DockingRegion side;
    final int row;
    private String id, title;
    private Icon icon;
}
