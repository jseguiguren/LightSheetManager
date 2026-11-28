package org.micromanager.lightsheetmanager.gui.tabs;

import org.micromanager.lightsheetmanager.gui.components.ListeningPanel;
import org.micromanager.lightsheetmanager.gui.components.Panel;
import org.micromanager.lightsheetmanager.gui.tabs.navigation.DeskewedLivePanel;
import org.micromanager.lightsheetmanager.gui.tabs.navigation.NavigationPanel;
import org.micromanager.lightsheetmanager.LightSheetManager;

import java.util.Objects;

public class NavigationTab extends Panel implements ListeningPanel {

    private final NavigationPanel navigationPanel_;

    private final LightSheetManager model_;

    public NavigationTab(final LightSheetManager model) {
        model_ = Objects.requireNonNull(model);
        navigationPanel_ = new NavigationPanel(model_);
        add(navigationPanel_, "wrap");
        // below the device panels, where the tab has room; to their right it is off small screens
        add(new DeskewedLivePanel(model_), "");
    }

    public NavigationPanel getNavigationPanel() {
        return navigationPanel_;
    }

    @Override
    public void selected() {
        // the beam may have been turned on or off on another tab or by an acquisition
        navigationPanel_.updateBeamState();
    }

    @Override
    public void unselected() {

    }
}
