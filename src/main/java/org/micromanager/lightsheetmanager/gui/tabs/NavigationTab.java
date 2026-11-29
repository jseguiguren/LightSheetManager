package org.micromanager.lightsheetmanager.gui.tabs;

import org.micromanager.lightsheetmanager.gui.components.ListeningPanel;
import org.micromanager.lightsheetmanager.gui.components.Panel;
import org.micromanager.lightsheetmanager.gui.tabs.experiment.PositionsPanel;
import org.micromanager.lightsheetmanager.gui.tabs.navigation.DeskewedLivePanel;
import org.micromanager.lightsheetmanager.gui.tabs.navigation.NavigationPanel;
import org.micromanager.lightsheetmanager.LightSheetManager;

import java.util.Objects;

public class NavigationTab extends Panel implements ListeningPanel {

    private final NavigationPanel navigationPanel_;

    private final PositionsPanel positionsPanel_;

    private final LightSheetManager model_;

    public NavigationTab(final LightSheetManager model) {
        model_ = Objects.requireNonNull(model);
        navigationPanel_ = new NavigationPanel(model_);
        add(navigationPanel_, "wrap");
        // below the device panels, where the tab has room; to their right it is off small screens.
        // The Experiment Setup tab's Positions beside it: find a position live, then add it
        positionsPanel_ = new PositionsPanel(model_);
        add(new DeskewedLivePanel(model_), "split 2, top");
        add(positionsPanel_, "top, gapleft 10");
    }

    public NavigationPanel getNavigationPanel() {
        return navigationPanel_;
    }

    @Override
    public void selected() {
        // the beam may have been turned on or off on another tab or by an acquisition
        navigationPanel_.updateBeamState();
        // the list can change in Micro-Manager's window or on the Experiment Setup tab
        positionsPanel_.refresh();
    }

    @Override
    public void unselected() {

    }
}
