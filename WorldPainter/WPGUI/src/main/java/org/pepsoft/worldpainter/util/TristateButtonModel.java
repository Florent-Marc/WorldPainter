package org.pepsoft.worldpainter.util;

import javax.swing.JToggleButton;

public class TristateButtonModel extends JToggleButton.ToggleButtonModel {
    public void setTristateMode(boolean enabled) {
        tristateMode = enabled;
        if (!enabled && mixed) {
            setSelected(false);
        }
    }

    public boolean isTristateMode() { return tristateMode; }
    public boolean isMixed() { return mixed; }

    public void setMixed(boolean value) {
        super.setSelected(false);
        mixed = value;
        fireStateChanged();
    }

    @Override public void setSelected(boolean selected) {
        // ToggleButtonModel changes selection on release while the button is armed.
        if (isArmed() && tristateMode && isSelected()) {
            setMixed(true);
        } else {
            boolean wasMixed = mixed;
            mixed = false;
            super.setSelected(selected && !(wasMixed && isArmed()));
            if (wasMixed) {
                fireStateChanged();
            }
        }
    }

    private boolean mixed;
    private boolean tristateMode = true;
}
