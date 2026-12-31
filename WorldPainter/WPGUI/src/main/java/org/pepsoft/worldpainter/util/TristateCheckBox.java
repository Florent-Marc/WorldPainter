package org.pepsoft.worldpainter.util;

import java.awt.Graphics;
import javax.swing.Icon;

public final class TristateCheckBox extends javax.swing.JCheckBox {
    public TristateCheckBox() {
        this(null);
    }
    
    public TristateCheckBox(String text) {
        this(text, null);
    }

    public TristateCheckBox(String text, Icon icon) {
        super(text, icon);
        setModel(new TristateButtonModel());
    }

    public void setTristateMode(boolean tristateMode) {
        ((TristateButtonModel) getModel()).setTristateMode(tristateMode);
    }
    
    public boolean isTristateMode() {
        return ((TristateButtonModel) getModel()).isTristateMode();
    }

    public boolean isMixed() { return ((TristateButtonModel) getModel()).isMixed(); }
    public void setMixed(boolean mixed) { ((TristateButtonModel) getModel()).setMixed(mixed); }

    @Override protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        if (isMixed()) {
            g.setColor(getForeground());
            g.fillRect(getInsets().left + 3, getHeight() / 2 - 1, 8, 3);
        }
    }
}
