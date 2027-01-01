package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.Road.Node;
import org.pepsoft.worldpainter.operations.AbstractOperation;
import org.pepsoft.worldpainter.themes.TerrainListCellRenderer;

import javax.swing.*;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.pepsoft.worldpainter.Road.ROADS;

/** The preview stays local to the editor until the mouse is released. */
final class RoadTool extends AbstractOperation {
    RoadTool(WorldPainter view) {
        super("Roads", "Click to add points, drag to move, right-click to remove", "roads");
        this.view = view;
        setView(view);
        networkEditor = new RoadNetworkEditor(view, this::networkConfiguration, this::addNetwork);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        profileGradeLimit.addChangeListener(e -> refreshProfile());
        JComboBox<String> presets = new JComboBox<>(new String[] {
                "Apply preset…", "Village street", "Two-lane road", "Country road"
        });
        presets.addActionListener(e -> {
            int preset = presets.getSelectedIndex();
            if (preset > 0) {
                applyPreset(preset);
                presets.setSelectedIndex(0);
            }
        });
        panel.add(presets);
        JPanel actions = new JPanel(new GridLayout(1, 2, 2, 0));
        JButton start = new JButton("New");
        start.setToolTipText("Finish this road and start another");
        start.addActionListener(e -> {
            mode.setSelectedItem(EDIT_ROAD);
            draftMotorway = null;
            select(-1);
        });
        actions.add(start);
        remove.addActionListener(e -> {
            if (selected >= 0) {
                replace(null);
            }
        });
        actions.add(remove);
        panel.add(actions);
        JButton automatic = new JButton("Auto route…");
        automatic.addActionListener(e -> configureAutomaticRoute(false));
        automatic.setToolTipText("Find a route between two points using the terrain");
        panel.add(automatic);
        JButton switchbacks = new JButton("Switchbacks…");
        switchbacks.addActionListener(e -> configureSwitchbacks());
        panel.add(switchbacks);
        routeStatus.setVisible(false);
        panel.add(routeStatus);
        JButton network = new JButton("Auto network…");
        network.addActionListener(e -> configureAutomaticRoute(true));
        network.setToolTipText("Find and preview a network connecting several points");
        panel.add(network);
        panel.add(networkEditor.panel());
        motorwayButton.addActionListener(e -> configureMotorway());
        motorwayButton.setToolTipText("Build two carriageways along a single line");
        panel.add(motorwayButton);
        radiusButton.setEnabled(false);
        radiusButton.addActionListener(e -> resizeRoundabout());
        radiusButton.setToolTipText("Change radius while keeping connected approaches");
        panel.add(radiusButton);
        tunnelButton.setEnabled(false);
        tunnelButton.addActionListener(e -> configureTunnel());
        tunnelButton.setToolTipText("Build an underground road between the first and last points");
        panel.add(tunnelButton);
        bridgeButton.addActionListener(e -> configureBridge());
        panel.add(bridgeButton);
        approachesButton.addActionListener(e -> configureApproaches());
        panel.add(approachesButton);
        inspectionButton.addActionListener(e -> inspectRoad());
        panel.add(inspectionButton);
        rampButton.addActionListener(e -> configureRamp());
        panel.add(rampButton);
        panel.add(halfSteps);
        halfSteps.setToolTipText("Use bottom slabs at half-block elevations for compatible surfaces");
        halfSteps.addActionListener(e -> {
            if (!updating && selected >= 0) {
                Road road = roads().get(selected);
                replace(road.withStructures(new RoadStructures.Options(halfSteps.isSelected(),
                        road.structures().bridge(), road.structures().ramp())));
            }
        });
        panel.add(setting("Place", mode));
        panel.add(setting("Size", detailSize));
        detailSize.setToolTipText("Marking width, number of parking spaces, entrance width or roundabout radius");
        mode.addActionListener(e -> {
            clearAutomaticRoute();
            resetPlacementSize();
            routeStatus.setVisible(mode.getSelectedItem() == AUTO_ROUTE || mode.getSelectedItem() == SWITCHBACKS);
            networkEditor.reset();
            networkEditor.panel().setVisible(mode.getSelectedItem() == AUTO_NETWORK);
        });
        resetPlacementSize();
        panel.add(segmentOnly);
        segmentOnly.setToolTipText("Edit the segment leaving the selected point");
        segmentOnly.addActionListener(e -> select(selected, point));
        JButton reset = new JButton("Reset segment style");
        reset.addActionListener(e -> {
            if (hasSegment()) {
                Road road = roads().get(selected);
                Node node = road.nodes().get(point);
                replacePoint(new Node(node.x(), node.y(), node.elevation(), node.junction(), null, node.details()));
            }
        });
        panel.add(reset);
        panel.add(setting("Width", width));
        panel.add(setting("Lanes", lanes));
        panel.add(setting("Surface", surface));
        panel.add(setting("Marking", markingTerrain));
        configurePicker(surface, Terrain.COBBLESTONE);
        configurePicker(markingTerrain, Road.MARKING_TERRAIN);
        panel.add(setting("Edge", edge));
        panel.add(setting("Edge width", edgeWidth));
        panel.add(curved);
        panel.add(markings);
        panel.add(smooth);
        panel.add(slopes);
        slopes.setToolTipText("Blend the roadbed into the adjacent terrain during export");
        slopes.addActionListener(e -> updateStyle());
        JPanel gradeActions = new JPanel(new GridLayout(1, 2, 2, 0));
        gradeActions.add(elevation);
        elevation.addActionListener(e -> editElevation());
        gradeActions.add(profile);
        profile.addActionListener(e -> showProfile());
        panel.add(gradeActions);
        JPanel designActions = new JPanel(new GridLayout(1, 3, 2, 0));
        designActions.add(roadsidesButton);
        roadsidesButton.addActionListener(e -> configureRoadsides());
        designActions.add(entranceButton);
        entranceButton.addActionListener(e -> configureEntrance());
        designActions.add(bendsButton);
        bendsButton.addActionListener(e -> configureBends());
        panel.add(designActions);
        markings.setToolTipText("Draw dashed separators between lanes");
        lanes.setToolTipText("One to eight lanes, with at least two blocks per lane on wider roads");
        markingTerrain.setToolTipText("Material for lane dividers, crossings, arrows and parking markings");
        smooth.setToolTipText("Smooth the roadbed along the route when exporting");
        panel.add(new JLabel("<html>Click to add points.<br>Drag to move.<br>Right-click to remove.<br>Shift-click to add nearby.<br>Ctrl-click another road to connect.<br>Ctrl+Shift-click to insert a point.<br>Shift-drag a roundabout to move it.</html>"));
        curved.setToolTipText("Smooth bends through three or more points");
        width.addChangeListener(e -> updateStyle());
        surface.addActionListener(e -> updateStyle());
        markingTerrain.addActionListener(e -> updateStyle());
        lanes.addChangeListener(e -> updateStyle());
        edge.addActionListener(e -> updateStyle());
        edgeWidth.addChangeListener(e -> updateStyle());
        curved.addActionListener(e -> updateStyle());
        markings.addActionListener(e -> updateStyle());
        smooth.addActionListener(e -> updateStyle());
        view.addPropertyChangeListener("dimension", e -> {
            draftMotorway = null;
            select(-1);
        });
    }

    private void configurePicker(JComboBox<Terrain> picker, Terrain initial) {
        picker.setPrototypeDisplayValue(Terrain.COBBLESTONE);
        refreshPicker(picker, initial);
        picker.addPopupMenuListener(new PopupMenuListener() {
            @Override public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                refreshPicker(picker, (Terrain) picker.getSelectedItem());
            }

            @Override public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {}

            @Override public void popupMenuCanceled(PopupMenuEvent e) {}
        });
    }

    private void refreshPicker(JComboBox<Terrain> picker, Terrain selection) {
        Terrain[] available = Terrain.getConfiguredValues();
        if (selection != null && !Arrays.asList(available).contains(selection)) {
            available = Arrays.copyOf(available, available.length + 1);
            available[available.length - 1] = selection;
        }
        boolean wasUpdating = updating;
        updating = true;
        try {
            picker.setModel(new DefaultComboBoxModel<>(available));
            picker.setSelectedItem(selection);
        } finally {
            updating = wasUpdating;
        }
    }

    private static JPanel setting(String label, JComponent control) {
        JPanel row = new JPanel(new BorderLayout(4, 0));
        JLabel name = new JLabel(label);
        name.setLabelFor(control);
        row.add(name, BorderLayout.WEST);
        row.add(control, BorderLayout.CENTER);
        return row;
    }

    private void applyPreset(int preset) {
        updating = true;
        try {
            switch (preset) {
                case 1 -> {
                    width.setValue(9);
                    surface.setSelectedItem(Terrain.SANDSTONE);
                    edge.setSelectedItem(Terrain.ANDESITE);
                    markings.setSelected(false);
                }
                case 2 -> {
                    width.setValue(11);
                    surface.setSelectedItem(Terrain.GREY_STAINED_CLAY);
                    edge.setSelectedItem(Terrain.DIORITE);
                    markings.setSelected(true);
                }
                case 3 -> {
                    width.setValue(7);
                    surface.setSelectedItem(Terrain.GREY_STAINED_CLAY);
                    edge.setSelectedItem(Terrain.GRAVEL);
                    markings.setSelected(false);
                }
                default -> throw new IllegalArgumentException("Unknown road preset");
            }
            lanes.setValue(preset == 2 ? 2 : 1);
            markingTerrain.setSelectedItem(Road.MARKING_TERRAIN);
            edgeWidth.setValue(1);
            smooth.setSelected(true);
        } finally {
            updating = false;
        }
        updateStyle();
    }

    @Override public JPanel getOptionsPanel() { return panel; }

    @Override protected void activate() {
        TerrainListCellRenderer renderer = new TerrainListCellRenderer(view.getColourScheme());
        surface.setRenderer(renderer);
        markingTerrain.setRenderer(renderer);
        getView().addMouseListener(mouse);
        getView().addMouseMotionListener(mouse);
        select(-1);
    }

    @Override protected void deactivate() {
        getView().removeMouseListener(mouse);
        getView().removeMouseMotionListener(mouse);
        if (profileDialog != null) {
            profileDialog.dispose();
        }
        select(-1);
    }

    @Override public void interrupt() {
        if (approachWorker != null) {
            approachWorker.cancel(true);
            approachWorker = null;
            approachesButton.setText("Auto approaches…");
        }
        approachPreview = List.of();
        clearAutomaticRoute();
        networkEditor.reset();
        dragging = -1;
        ringDragStart = null;
        preview = null;
        scheduleProfileUpdate();
        getView().repaint();
    }

    void historyChanged() {
        select(selected, point);
    }

    private List<Road> roads() {
        return getDimension() == null ? List.of() : getDimension().getAttribute(ROADS);
    }

    private void select(int index) {
        select(index, -1);
    }

    private boolean hasSegment() {
        return selected >= 0 && point >= 0 && point < roads().get(selected).segmentCount();
    }

    private void select(int index, int nodeIndex) {
        interrupt();
        List<Road> roads = roads();
        selected = index >= 0 && index < roads.size() ? index : -1;
        point = selected >= 0 && nodeIndex < roads.get(selected).nodes().size() ? nodeIndex : -1;
        elevation.setEnabled(point >= 0 && roads.get(selected).structures().bridge() == null);
        profile.setEnabled(selected >= 0 && roads.get(selected).segmentCount() > 0);
        Road active = selected >= 0 ? roads.get(selected) : null;
        roadsidesButton.setEnabled(active != null && RoadStructures.isSurface(active) && active.structures().ramp() == null);
        entranceButton.setEnabled(active != null && RoadStructures.isSurface(active) && !active.loop()
                && active.motorway() == null && active.structures().ramp() == null && active.segmentCount() > 0);
        bendsButton.setEnabled(active != null && active.segmentCount() > 1);
        scheduleProfileUpdate();
        remove.setEnabled(selected >= 0);
        radiusButton.setEnabled(selected >= 0 && roads.get(selected).loop());
        boolean openRoad = selected >= 0 && !roads.get(selected).loop() && roads.get(selected).segmentCount() > 0;
        Road selectedRoad = selected >= 0 ? roads.get(selected) : null;
        boolean ordinary = selectedRoad != null && !selectedRoad.loop() && selectedRoad.motorway() == null
                && selectedRoad.tunnel() == null;
        approachesButton.setEnabled(openRoad && selectedRoad != null
                && (selectedRoad.tunnel() != null || selectedRoad.structures().bridge() != null));
        inspectionButton.setEnabled(selectedRoad != null && selectedRoad.segmentCount() > 0);
        boolean noStructure = selectedRoad == null || (selectedRoad.structures().bridge() == null && selectedRoad.structures().ramp() == null);
        tunnelButton.setEnabled(openRoad && selectedRoad.motorway() == null && noStructure);
        motorwayButton.setEnabled(selectedRoad == null || (!selectedRoad.loop() && selectedRoad.tunnel() == null && noStructure));
        bridgeButton.setEnabled(openRoad && ordinary && selectedRoad.structures().ramp() == null);
        rampButton.setEnabled(ordinary && selectedRoad.structures().bridge() == null);
        halfSteps.setEnabled(selectedRoad == null || RoadStructures.isSurface(selectedRoad));
        bridgeButton.setText(selectedRoad != null && selectedRoad.structures().bridge() != null ? "Bridge settings…" : "Bridge…");
        rampButton.setText(selectedRoad != null && selectedRoad.structures().ramp() != null ? "Ramp settings…" : "Ramp…");
        boolean motorway = selected >= 0 ? roads.get(selected).motorway() != null : draftMotorway != null;
        motorwayButton.setText(motorway ? "Motorway settings…" : "Motorway…");
        width.setToolTipText(motorway ? "Width of each carriageway, in blocks" : "Total road width, in blocks");
        lanes.setToolTipText(motorway ? "Number of lanes per direction" : "Number of lanes on this road");
        tunnelButton.setText(openRoad && roads.get(selected).tunnel() != null ? "Tunnel settings…" : "Tunnel…");
        segmentOnly.setEnabled(hasSegment());
        if (!hasSegment()) {
            segmentOnly.setSelected(false);
        }
        if (selected >= 0) {
            Road road = roads.get(selected);
            Road.Style style = segmentOnly.isSelected() && hasSegment() ? road.styleAt(point) : road.defaultStyle();
            updating = true;
            try {
                width.setValue(style.width());
                lanes.setValue(style.lanes());
                refreshPicker(surface, style.surface());
                refreshPicker(markingTerrain, style.markingTerrain());
                curved.setSelected(road.curved());
                edge.setSelectedItem(style.edge() != null ? style.edge() : NO_EDGE);
                markings.setSelected(style.markings());
                edgeWidth.setValue(style.edgeWidth());
                smooth.setSelected(road.smooth());
                slopes.setSelected(road.slopes());
                halfSteps.setSelected(road.structures().halfSteps());
            } finally {
                updating = false;
            }
        }
    }

    private Road.Style chosenStyle() {
        return new Road.Style((Integer) width.getValue(), (Terrain) surface.getSelectedItem(),
                edge.getSelectedItem() instanceof Terrain terrain ? terrain : null, markings.isSelected(), (Integer) edgeWidth.getValue(),
                (Integer) lanes.getValue(), (Terrain) markingTerrain.getSelectedItem());
    }

    private Road styled(List<Node> points, Road.Style style) {
        return new Road(points, style.width(), style.surface(), curved.isSelected(), style.edge(),
                style.markings(), smooth.isSelected(), slopes.isSelected(), style.edgeWidth(),
                selected >= 0 && roads().get(selected).loop(), style.lanes(), style.markingTerrain(),
                selected >= 0 ? roads().get(selected).tunnel() : null,
                selected >= 0 ? roads().get(selected).motorway() : draftMotorway,
                selected >= 0 ? roads().get(selected).structures() : new RoadStructures.Options(halfSteps.isSelected(), null, null),
                selected >= 0 ? roads().get(selected).design() : RoadDesign.Settings.DEFAULT);
    }

    private void updateStyle() {
        if (updating) {
            return;
        }
        int count = (Integer) lanes.getValue();
        int edges = edge.getSelectedItem() instanceof Terrain ? 2 * (Integer) edgeWidth.getValue() : 0;
        int minimumWidth = 2 * count + edges;
        if (count > 1 && (Integer) width.getValue() < minimumWidth) {
            updating = true;
            try {
                width.setValue(minimumWidth);
            } finally {
                updating = false;
            }
        }
        if (selected < 0 || selected >= roads().size()) {
            return;
        }
        Road road = roads().get(selected);
        Road.Style style = chosenStyle();
        List<Node> points = new ArrayList<>(road.nodes());
        if (segmentOnly.isSelected() && hasSegment()) {
            Node node = points.get(point);
            RoadDesign.Roadsides existing = node.style() == null ? null : node.style().roadsides();
            points.set(point, new Node(node.x(), node.y(), node.elevation(), node.junction(),
                    style.withRoadsides(existing), node.details()));
            style = road.defaultStyle();
        }
        replace(styled(points, style));
    }

    private void replacePoint(Node node) {
        Road road = roads().get(selected);
        List<Node> points = new ArrayList<>(road.nodes());
        points.set(point, node);
        replace(road.withNodes(points));
    }

    private void replace(Road road) {
        List<Road> edited = new ArrayList<>(roads());
        int index = selected;
        if (road == null) {
            edited.remove(index);
            index = -1;
        } else if (index < 0) {
            index = edited.size();
            edited.add(road);
        } else {
            edited.set(index, road);
        }
        commit(edited, index, point);
    }

    private void commit(List<Road> edited, int index, int nodeIndex) {
        Dimension dimension = getDimension();
        if (dimension == null) {
            return;
        }
        if (!edited.equals(roads())) {
            dimension.armSavePoint();
            dimension.setAttribute(ROADS, List.copyOf(edited), true);
            dimension.armSavePoint();
        }
        select(index, nodeIndex);
    }

    private void editElevation() {
        if (point < 0) {
            return;
        }
        Dimension dimension = getDimension();
        Road road = roads().get(selected);
        Node node = road.nodes().get(point);
        int min = dimension.getMinHeight(), max = dimension.getMaxHeight() - 1;
        int height = node.elevation() != null ? node.elevation() : Math.round(dimension.getHeightAt(node.x(), node.y()));
        JSpinner value = new JSpinner(new SpinnerNumberModel(Math.max(min, Math.min(max, height)), min, max, 1));
        Object[] options = {"Pin", "Automatic", "Cancel"};
        int answer = JOptionPane.showOptionDialog(panel, value, "Point elevation (Y)", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        if (answer == 0 || answer == 1) {
            Integer target = answer == 0 ? (Integer) value.getValue() : null;
            Node pinned = new Node(node.x(), node.y(), target, node.junction(), node.style(), node.details());
            changeLinked(road, pinned, point);
        }
    }

    private void changeLinked(Road road, Node replacement, int nodeIndex) {
        List<Node> points = new ArrayList<>(road.nodes());
        points.set(nodeIndex, replacement);
        commit(Road.replaceLinked(roads(), selected, road.withNodes(points)), selected, nodeIndex);
    }

    private void resizeRoundabout() {
        if (selected < 0 || !roads().get(selected).loop()) {
            return;
        }
        Road road = roads().get(selected);
        int current = Math.max(4, (int) Math.round(road.radius()));
        JSpinner radius = new JSpinner(new SpinnerNumberModel(current, 4, Math.max(current, 96), 1));
        if (JOptionPane.showConfirmDialog(panel, radius, "Roundabout radius (blocks)",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            int value = (Integer) radius.getValue();
            if (value != current) {
                commit(Road.replaceLinked(roads(), selected, road.resizeRoundabout(value)), selected, point);
            }
        }
    }

    private void insertPoint(Node clicked) {
        Snap snap = snap(clicked, -1, true);
        if (snap == null) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        List<Road> edited = new ArrayList<>(roads());
        Road road = edited.get(snap.road);
        Road inserted = road.insertPoint(snap.segment, snap.projection.fraction());
        if (inserted != road) {
            edited.set(snap.road, inserted);
            commit(edited, snap.road, snap.segment + 1);
        }
    }

    private void configureAutomaticRoute(boolean network) {
        JSpinner grade = new JSpinner(new SpinnerNumberModel(preferredGrade, 5, 40, 1));
        JCheckBox bends = new JCheckBox("Avoid long straights", avoidLongStraights);
        JPanel settings = new JPanel();
        settings.setLayout(new BoxLayout(settings, BoxLayout.Y_AXIS));
        settings.add(setting("Preferred maximum grade (%)", grade));
        settings.add(bends);
        settings.add(new JLabel(network
                ? "<html>Place at least two points, then click Preview.<br>Review links on the map before applying.</html>"
                : "<html>Click the start and finish on the map.<br>The search favours dry, gentle ground.</html>"));
        if (JOptionPane.showConfirmDialog(panel, settings, network ? "Automatic road network" : "Automatic road route",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            preferredGrade = (Integer) grade.getValue();
            avoidLongStraights = bends.isSelected();
            clearAutomaticRoute();
            networkEditor.reset();
            mode.setSelectedItem(network ? AUTO_NETWORK : AUTO_ROUTE);
        }
    }

    private RoadNetworkEditor.Configuration networkConfiguration() {
        Road existing = selected >= 0 ? roads().get(selected) : null;
        Road.Style style = existing != null ? existing.defaultStyle() : chosenStyle();
        RoadMotorway.Options motorway = existing != null ? existing.motorway() : draftMotorway;
        int totalWidth = motorway == null ? style.width() : 2 * style.width() + motorway.medianWidth();
        return new RoadNetworkEditor.Configuration(style, slopes.isSelected(), motorway,
                new RoadPlanner.Options(preferredGrade, avoidLongStraights, totalWidth));
    }

    private void addNetwork(List<Road> edited) {
        int last = edited.size() > roads().size() ? edited.size() - 1 : selected;
        mode.setSelectedItem(EDIT_ROAD);
        commit(edited, last, last >= 0 ? 0 : -1);
    }

    private void clearAutomaticRoute() {
        if (routeWorker != null) {
            routeWorker.cancel(true);
            routeWorker = null;
        }
        routeStart = null;
        routeFinish = null;
        switchbackPreview = null;
        routeStatus.setText("Click the start point");
        view.repaint();
    }

    private void autoRoutePoint(Node clicked) {
        if (routeWorker != null) {
            return;
        }
        if (routeStart == null) {
            routeStart = clicked;
            routeStatus.setText("Click the finish point");
            view.repaint();
            return;
        }
        if (routeStart.equals(clicked)) {
            return;
        }
        routeFinish = clicked;
        routeStatus.setText("Searching…");
        view.repaint();
        Dimension dimension = getDimension();
        long revision = dimension.getChangeNo();
        Dimension snapshot = dimension.getSnapshot();
        dimension.armSavePoint();

        Node start = routeStart;
        if (mode.getSelectedItem() == SWITCHBACKS) {
            searchSwitchbacks(dimension, snapshot, revision, start, clicked);
            return;
        }
        RoadNetworkEditor.Configuration settings = networkConfiguration();
        Road.Style style = settings.style();
        routeWorker = new SwingWorker<RoadPlanner.Result, Void>() {
            @Override protected RoadPlanner.Result doInBackground() {
                return RoadPlanner.plan(snapshot, start, clicked, settings.routing(), this::isCancelled);
            }

            @Override protected void done() {
                if (routeWorker != this) {
                    return;
                }
                routeWorker = null;
                routeFinish = null;
                view.repaint();
                if (getDimension() != dimension || dimension.getChangeNo() != revision) {
                    clearAutomaticRoute();
                    return;
                }
                try {
                    RoadPlanner.Result result = get();
                    if (result.points().isEmpty()) {
                        routeStatus.setText("No dry route found");
                        Toolkit.getDefaultToolkit().beep();
                        return;
                    }
                    Road road = new Road(result.points(), style.width(), style.surface(), result.curved(), style.edge(),
                            style.markings(), true, settings.slopes(), style.edgeWidth(), false, style.lanes(),
                            style.markingTerrain(), null, settings.motorway());
                    List<Road> edited = new ArrayList<>(roads());
                    edited.add(road);
                    mode.setSelectedItem(EDIT_ROAD);
                    commit(edited, edited.size() - 1, road.nodes().size() - 1);
                } catch (java.util.concurrent.CancellationException ignored) {
                    clearAutomaticRoute();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    clearAutomaticRoute();
                } catch (java.util.concurrent.ExecutionException e) {
                    org.slf4j.LoggerFactory.getLogger(RoadTool.class).error("Automatic route search failed", e.getCause());
                    routeStatus.setText("Route search failed");
                }
            }
        };
        routeWorker.execute();
    }

    private void configureSwitchbacks() {
        JSpinner grade = new JSpinner(new SpinnerNumberModel(switchbackOptions.gradePercent(), 3, 35, 1));
        JSpinner radius = new JSpinner(new SpinnerNumberModel(switchbackOptions.minimumRadius(), 4, 96, 1));
        JSpinner reach = new JSpinner(new SpinnerNumberModel(switchbackOptions.sidewaysReach(), 16, 512, 8));
        JPanel options = new JPanel(new GridLayout(0, 1, 0, 4));
        options.add(setting("Maximum grade (%)", grade));
        options.add(setting("Minimum bend radius (blocks)", radius));
        options.add(setting("Sideways search distance (blocks)", reach));
        options.add(new JLabel("Pick two ground points up to 4096 blocks apart."));
        if (JOptionPane.showConfirmDialog(panel, options, "Hill switchbacks",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            switchbackOptions = new RoadSwitchbacks.Options((Integer) grade.getValue(), (Integer) radius.getValue(),
                    (Integer) reach.getValue());
            clearAutomaticRoute();
            mode.setSelectedItem(SWITCHBACKS);
        }
    }

    private void searchSwitchbacks(Dimension dimension, Dimension snapshot, long revision, Node start, Node finish) {
        Road.Style style = chosenStyle();
        var options = switchbackOptions;
        routeWorker = new SwingWorker<RoadSwitchbacks.Result, Void>() {
            @Override
            protected RoadSwitchbacks.Result doInBackground() {
                return RoadSwitchbacks.plan(snapshot, start, finish, style, options, this::isCancelled);
            }

            @Override
            protected void done() {
                if (routeWorker != this) {
                    return;
                }
                routeWorker = null;
                if (getDimension() != dimension || dimension.getChangeNo() != revision) {
                    clearAutomaticRoute();
                    return;
                }
                try {
                    var result = get();
                    if (result == null) {
                        routeFinish = null;
                        routeStatus.setText("No route meets these limits. Choose another finish or change the settings.");
                        view.repaint();
                        return;
                    }
                    switchbackPreview = result;
                    view.repaint();
                    String radius = Double.isFinite(result.radius())
                            ? String.format(java.util.Locale.ROOT, "%.1f blocks", result.radius()) : "straight";
                    String summary = String.format(java.util.Locale.ROOT,
                            "<html>Length %.0f blocks · maximum grade %.2f%% · minimum radius %s<br>"
                                    + "Orange: cut up to %.1f blocks · blue: fill up to %.1f blocks</html>",
                            result.length(), result.gradePercent(), radius, result.cutDepth(), result.fillDepth());
                    int answer = JOptionPane.showConfirmDialog(panel, new JLabel(summary), "Review hill switchbacks",
                            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
                    clearAutomaticRoute();
                    if (answer == JOptionPane.OK_OPTION && getDimension() == dimension && dimension.getChangeNo() == revision) {
                        List<Road> edited = new ArrayList<>(roads());
                        edited.add(result.road());
                        mode.setSelectedItem(EDIT_ROAD);
                        commit(edited, edited.size() - 1, 0);
                    }
                } catch (java.util.concurrent.CancellationException ignored) {
                    clearAutomaticRoute();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    clearAutomaticRoute();
                } catch (java.util.concurrent.ExecutionException e) {
                    clearAutomaticRoute();
                    routeStatus.setText("Switchback search failed");
                    org.slf4j.LoggerFactory.getLogger(RoadTool.class).error("Switchback search failed", e.getCause());
                }
            }
        };
        routeWorker.execute();
    }

    private void configureMotorway() {
        Road road = selected >= 0 ? roads().get(selected) : null;
        if (road != null && (road.loop() || road.tunnel() != null)) {
            return;
        }
        RoadMotorway.Options existing = road != null ? road.motorway() : draftMotorway;
        Road.Style style = road != null ? road.defaultStyle() : chosenStyle();
        JCheckBox enabled = new JCheckBox("Dual carriageway", true);
        int startLanes = existing == null ? Math.max(2, style.lanes()) : style.lanes();
        int startWidth = existing == null ? Math.max(11, style.width()) : style.width();
        JSpinner perSide = new JSpinner(new SpinnerNumberModel(startLanes, 1, 8, 1));
        JSpinner sideWidth = new JSpinner(new SpinnerNumberModel(startWidth, 1, 64, 1));
        JSpinner medianWidth = new JSpinner(new SpinnerNumberModel(existing == null ? 5 : existing.medianWidth(), 1, 24, 1));
        JComboBox<Terrain> median = new JComboBox<>();
        configurePicker(median, existing == null ? Terrain.GRASS : existing.medianTerrain());
        median.setRenderer(new TerrainListCellRenderer(view.getColourScheme()));
        JCheckBox barrier = new JCheckBox("Central iron barrier", existing == null || existing.barrier());
        JPanel settings = new JPanel();
        settings.setLayout(new BoxLayout(settings, BoxLayout.Y_AXIS));
        settings.add(enabled);
        settings.add(setting("Lanes per direction", perSide));
        settings.add(setting("Width per carriageway", sideWidth));
        settings.add(setting("Median width", medianWidth));
        settings.add(setting("Median terrain", median));
        settings.add(barrier);
        if (JOptionPane.showConfirmDialog(panel, settings, "Motorway", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
            return;
        }

        boolean divided = enabled.isSelected();
        RoadMotorway.Options options = divided ? new RoadMotorway.Options(
                Math.max((Integer) medianWidth.getValue(), barrier.isSelected() ? 3 : 1),
                (Terrain) median.getSelectedItem(), barrier.isSelected()) : null;
        if (divided) {
            int laneCount = (Integer) perSide.getValue();
            Terrain shoulder = style.edge() != null || existing != null ? style.edge() : Terrain.GRAVEL;
            int minimum = 2 * laneCount + (shoulder != null ? 2 * style.edgeWidth() : 0);
            style = new Road.Style(Math.max((Integer) sideWidth.getValue(), minimum),
                    road == null && existing == null ? Terrain.GREY_STAINED_CLAY : style.surface(),
                    shoulder, existing == null || style.markings(), style.edgeWidth(), laneCount, style.markingTerrain());
        }
        mode.setSelectedItem(EDIT_ROAD);
        if (road != null) {
            replace(road.withMotorway(options, style));
        } else {
            draftMotorway = options;
            updating = true;
            try {
                width.setValue(style.width());
                lanes.setValue(style.lanes());
                refreshPicker(surface, style.surface());
                edge.setSelectedItem(style.edge() == null ? NO_EDGE : style.edge());
                markings.setSelected(style.markings());
            } finally {
                updating = false;
            }
            select(-1);
        }
    }

    private void configureApproaches() {
        if (selected < 0 || approachWorker != null) {
            return;
        }
        JSpinner grade = new JSpinner(new SpinnerNumberModel(10, 3, 35, 1));
        JSpinner length = new JSpinner(new SpinnerNumberModel(176, 16, 512, 8));
        JPanel options = new JPanel(new GridLayout(2, 1, 0, 3));
        options.add(setting("Maximum grade (%)", grade));
        options.add(setting("Search length (blocks)", length));
        if (JOptionPane.showConfirmDialog(panel, options, "Automatic road approaches", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
            return;
        }
        Dimension dimension = getDimension();
        long revision = dimension.getChangeNo();
        Dimension snapshot = dimension.getSnapshot();
        dimension.armSavePoint();
        List<Road> original = roads();
        int index = selected;
        var settings = new RoadApproaches.Options((Integer) grade.getValue(), (Integer) length.getValue());
        approachesButton.setEnabled(false);
        approachesButton.setText("Finding approaches…");
        approachWorker = new SwingWorker<>() {
            @Override protected List<RoadApproaches.Approach> doInBackground() {
                return RoadApproaches.plan(snapshot, original, index, settings);
            }

            @Override protected void done() {
                if (approachWorker != this) {
                    return;
                }
                approachWorker = null;
                approachesButton.setText("Auto approaches…");
                approachesButton.setEnabled(true);
                if (dimension != getDimension() || revision != dimension.getChangeNo() || index != selected) {
                    return;
                }
                try {
                    reviewApproaches(original, index, get());
                } catch (java.util.concurrent.ExecutionException e) {
                    org.slf4j.LoggerFactory.getLogger(RoadTool.class).error("Could not plan road approaches", e.getCause());
                    JOptionPane.showMessageDialog(panel, "Could not plan approaches for this road.");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (java.util.concurrent.CancellationException ignored) {
                    // The operation has been changed or cancelled.
                }
            }
        };
        approachWorker.execute();
    }

    private void reviewApproaches(List<Road> original, int index, List<RoadApproaches.Approach> result) {
        approachPreview = result.stream().filter(a -> a.status() == RoadApproaches.Status.READY).map(RoadApproaches.Approach::road).toList();
        view.repaint();
        JPanel review = new JPanel(new GridLayout(0, 1, 0, 3));
        List<JCheckBox> choices = new ArrayList<>();
        for (int i = 0; i < result.size(); i++) {
            var approach = result.get(i);
            String end = i == 0 ? "Start" : "Finish";
            String summary = switch (approach.status()) {
                case READY -> String.format(java.util.Locale.ROOT, "%s · %.0f blocks · %.1f%% grade%s", end,
                        approach.length(), approach.grade(), approach.destinationRoad() >= 0 ? " · joins a road" : "");
                case ALREADY_LINKED -> end + " already has a road connection";
                case UNREACHABLE -> end + " has no dry approach within these settings";
            };
            JCheckBox choice = new JCheckBox(summary, approach.status() == RoadApproaches.Status.READY);
            choice.setEnabled(approach.status() == RoadApproaches.Status.READY);
            choices.add(choice);
            review.add(choice);
        }
        try {
            if (JOptionPane.showConfirmDialog(panel, review, "Review road approaches", JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
                List<RoadApproaches.Approach> accepted = new ArrayList<>();
                for (int i = 0; i < choices.size(); i++) {
                    if (choices.get(i).isSelected()) {
                        accepted.add(result.get(i));
                    }
                }
                if (!accepted.isEmpty()) {
                    commit(RoadApproaches.apply(original, index, accepted), index, point);
                }
            }
        } finally {
            approachPreview = List.of();
            view.repaint();
        }
    }

    private void inspectRoad() {
        if (selected < 0 || roads().get(selected).segmentCount() == 0) {
            return;
        }
        Object[] positions = {"Start", "Middle", "Finish"};
        int answer = JOptionPane.showOptionDialog(panel, "Choose where to start the local 3D view.", "Road 3D preview",
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, positions, positions[1]);
        if (answer >= 0) {
            Dimension dimension = getDimension();
            Dimension snapshot = dimension.getSnapshot();
            dimension.armSavePoint();
            RoadInspection.open(view, snapshot, roads(), selected, answer / 2.0);
        }
    }

    private void configureBridge() {
        if (selected < 0) {
            return;
        }
        Dimension dimension = getDimension();
        Road road = roads().get(selected);
        RoadStructures.Bridge old = road.structures().bridge();
        int min = dimension.getMinHeight() + 1, max = dimension.getMaxHeight() - 2;
        Node first = road.nodes().get(0), last = road.nodeAt(road.segmentCount());
        int suggestion = Math.max(dimension.getIntHeightAt(first.x(), first.y()), dimension.getIntHeightAt(last.x(), last.y()));
        int proposed = old != null ? old.elevation() : suggestion <= min ? min : suggestion + 1;
        JSpinner elevation = new JSpinner(new SpinnerNumberModel(Math.max(min, Math.min(max, proposed)), min, max, 1));
        JSpinner spacing = new JSpinner(new SpinnerNumberModel(old != null && old.pierSpacing() > 0 ? old.pierSpacing() : 16, 6, 96, 1));
        JCheckBox enabled = new JCheckBox("Elevated bridge deck", true);
        JCheckBox rails = new JCheckBox("Stone railings", old == null || old.rails());
        JCheckBox piers = new JCheckBox("Support piers", old == null || old.pierSpacing() > 0);
        JPanel settings = new JPanel();
        settings.setLayout(new BoxLayout(settings, BoxLayout.Y_AXIS));
        settings.add(enabled);
        settings.add(setting("Deck block Y", elevation));
        settings.add(rails);
        settings.add(piers);
        settings.add(setting("Pier spacing", spacing));
        settings.add(new JLabel("<html>First and last points set the span.<br>Draw approach roads separately.</html>"));
        if (JOptionPane.showConfirmDialog(panel, settings, "Road bridge", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            var options = enabled.isSelected() ? new RoadStructures.Bridge((Integer) elevation.getValue(),
                    piers.isSelected() ? (Integer) spacing.getValue() : 0, rails.isSelected()) : null;
            Road edited = road.withStructures(new RoadStructures.Options(road.structures().halfSteps(), options, null));
            if (options != null) {
                List<Node> points = new ArrayList<>(edited.nodes());
                for (int end : new int[] {0, points.size() - 1}) {
                    Node node = points.get(end);
                    if (node.junction() != null) {
                        points.set(end, new Node(node.x(), node.y(), options.elevation(), node.junction(), node.style(), node.details()));
                    }
                }
                edited = edited.withNodes(points);
            }
            commit(Road.replaceLinked(roads(), selected, edited), selected, point);
        }
    }

    private void configureRamp() {
        if (selected < 0) {
            return;
        }
        Road road = roads().get(selected);
        RoadRamp.Options old = road.structures().ramp();
        JCheckBox enabled = new JCheckBox("Attach to motorway", true);
        JComboBox<String> kind = new JComboBox<>(new String[] {"Entry ramp", "Exit ramp"});
        kind.setSelectedIndex(old != null && !old.entry() ? 1 : 0);
        JSpinner length = new JSpinner(new SpinnerNumberModel(old == null ? 24 : old.taperLength(), 8, 64, 1));
        JPanel settings = new JPanel();
        settings.setLayout(new BoxLayout(settings, BoxLayout.Y_AXIS));
        settings.add(enabled);
        settings.add(kind);
        settings.add(setting("Taper length", length));
        settings.add(new JLabel("<html>Click the outside of the motorway on the ramp's side.<br>Traffic uses the right-hand carriageway.</html>"));
        if (JOptionPane.showConfirmDialog(panel, settings, "Motorway ramp", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
            return;
        }
        if (!enabled.isSelected()) {
            if (old != null && road.segmentCount() > 0) {
                Road approach = road.withNodes(road.nodes().subList(0, road.segmentCount()));
                replace(approach.withStructures(new RoadStructures.Options(road.structures().halfSteps(), null, null)));
            }
        } else {
            rampEntry = kind.getSelectedIndex() == 0;
            rampLength = (Integer) length.getValue();
            mode.setSelectedItem(ATTACH_RAMP);
        }
    }

    private void attachRamp(Node clicked) {
        if (selected < 0) {
            mode.setSelectedItem(EDIT_ROAD);
            return;
        }
        List<Road> edited = new ArrayList<>(roads());
        Snap snap = snap(clicked, selected, true, true);
        if (snap == null) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        Road motorway = edited.get(snap.road());
        Road original = edited.get(selected);
        if (original.loop() || original.motorway() != null || !RoadStructures.isSurface(original)
                || (original.structures().ramp() != null && original.segmentCount() == 0)) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        Road branch = original.structures().ramp() != null
                ? original.withNodes(original.nodes().subList(0, original.segmentCount())) : original;
        Node tail = branch.nodes().get(branch.nodes().size() - 1);
        var frame = snap.frame();
        double sideAtTail = (tail.y() + 0.5 - frame.y()) * frame.dx() - (tail.x() + 0.5 - frame.x()) * frame.dy();
        int side = snap.projection().side();
        if (sideAtTail * side < 0) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        Road split = motorway.insertPoint(snap.segment(), snap.projection().fraction());
        int x = (int) Math.floor(frame.x()), y = (int) Math.floor(frame.y());
        int index = snap.segment();
        if (split != motorway || split.nodes().get(index).x() != x || split.nodes().get(index).y() != y) {
            index++;
        }
        List<Node> target = new ArrayList<>(split.nodes());
        Node junction = target.get(index);
        UUID id = junction.junction() != null ? junction.junction() : UUID.randomUUID();
        target.set(index, new Node(junction.x(), junction.y(), junction.elevation(), id, junction.style(), junction.details()));
        List<Node> points = new ArrayList<>(branch.nodes());
        points.add(new Node(junction.x(), junction.y(), junction.elevation(), id, null));
        edited.set(snap.road(), split.withNodes(target));
        edited.set(selected, branch.withNodes(points).withStructures(new RoadStructures.Options(original.structures().halfSteps(),
                null, new RoadRamp.Options(side, rampEntry, rampLength))));
        if (!RoadRamp.layout(edited).tapers().containsKey(selected)) {
            JOptionPane.showMessageDialog(panel, "Choose a point with more room before the end of the motorway.");
            return;
        }
        mode.setSelectedItem(EDIT_ROAD);
        commit(edited, selected, points.size() - 1);
    }

    private void configureTunnel() {
        if (selected < 0 || roads().get(selected).loop() || roads().get(selected).motorway() != null
                || roads().get(selected).structures().bridge() != null || roads().get(selected).structures().ramp() != null
                || roads().get(selected).segmentCount() < 1) {
            return;
        }
        Road road = roads().get(selected);
        RoadTunnel.Options existing = road.tunnel();
        JCheckBox enabled = new JCheckBox("Underground road", true);
        JSpinner clearance = new JSpinner(new SpinnerNumberModel(existing == null ? 5 : existing.clearance(), 3, 12, 1));
        JComboBox<RoadTunnel.Lining> lining = new JComboBox<>(RoadTunnel.Lining.values());
        if (existing != null) {
            lining.setSelectedItem(existing.lining());
        }
        JCheckBox lighting = new JCheckBox("Recessed ceiling lights", existing == null || existing.lights());
        JPanel settings = new JPanel();
        settings.setLayout(new BoxLayout(settings, BoxLayout.Y_AXIS));
        settings.add(enabled);
        settings.add(setting("Clear height (blocks)", clearance));
        settings.add(setting("Wall and ceiling", lining));
        settings.add(lighting);
        settings.add(new JLabel("<html>The first and last points are the portals.<br>Use Point Y… to fix an elevation and Profile… to check cover.</html>"));
        if (JOptionPane.showConfirmDialog(panel, settings, "Road tunnel", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            var options = enabled.isSelected() ? new RoadTunnel.Options((Integer) clearance.getValue(),
                    (RoadTunnel.Lining) lining.getSelectedItem(), lighting.isSelected()) : null;
            replace(road.withTunnel(options));
        }
    }

    private record BandControls(JSpinner width, JComboBox<Terrain> material, int rise) {
        RoadDesign.Band value() {
            return new RoadDesign.Band((Integer) width.getValue(), (Terrain) material.getSelectedItem(), rise);
        }
    }

    private BandControls bandControls(JPanel panel, String label, RoadDesign.Band band) {
        JSpinner width = new JSpinner(new SpinnerNumberModel(band.width(), 0, 16, 1));
        JComboBox<Terrain> material = new JComboBox<>();
        configurePicker(material, band.terrain());
        panel.add(setting(label + " width", width));
        panel.add(setting(label + " material", material));
        return new BandControls(width, material, band.rise());
    }

    private record WallControls(JSpinner thickness, JComboBox<Terrain> material) {
        RoadDesign.Wall value() {
            int blocks = (Integer) thickness.getValue();
            return blocks > 0 ? new RoadDesign.Wall(blocks, (Terrain) material.getSelectedItem()) : null;
        }
    }

    private WallControls wallControls(JPanel panel, RoadDesign.Wall wall) {
        JSpinner thickness = new JSpinner(new SpinnerNumberModel(wall != null ? wall.width() : 0, 0, 4, 1));
        JComboBox<Terrain> material = new JComboBox<>();
        configurePicker(material, wall != null ? wall.terrain() : Terrain.COBBLESTONE);
        material.setEnabled(wall != null);
        thickness.addChangeListener(e -> material.setEnabled((Integer) thickness.getValue() > 0));
        panel.add(setting("Retaining wall thickness", thickness));
        panel.add(setting("Wall material", material));
        return new WallControls(thickness, material);
    }

    private void configureRoadsides() {
        Road road = roads().get(selected);
        boolean segment = segmentOnly.isSelected() && hasSegment();
        RoadDesign.Roadsides existing = segment ? road.styleAt(point).roadsides() : road.design().roadsides();
        if (existing == null) {
            existing = RoadDesign.Roadsides.NONE;
        }
        JPanel left = new JPanel(), right = new JPanel();
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        left.setBorder(BorderFactory.createTitledBorder("Left"));
        right.setBorder(BorderFactory.createTitledBorder("Right"));
        BandControls ls = bandControls(left, "Shoulder", existing.left().shoulder());
        BandControls lw = bandControls(left, "Sidewalk", existing.left().sidewalk());
        BandControls ld = bandControls(left, "Ditch", existing.left().ditch());
        BandControls rs = bandControls(right, "Shoulder", existing.right().shoulder());
        BandControls rw = bandControls(right, "Sidewalk", existing.right().sidewalk());
        BandControls rd = bandControls(right, "Ditch", existing.right().ditch());
        WallControls leftWall = wallControls(left, existing.left().wall());
        WallControls rightWall = wallControls(right, existing.right().wall());
        JPanel sides = new JPanel(new GridLayout(1, 2, 6, 0));
        sides.add(left);
        sides.add(right);
        JCheckBox blend = new JCheckBox("Blend roadside slopes on sides without walls", road.slopes());
        JPanel options = new JPanel(new BorderLayout(0, 5));
        options.add(sides);
        JPanel footer = new JPanel(new BorderLayout());
        footer.add(blend, BorderLayout.NORTH);
        footer.add(new JLabel("<html>Thickness 0 disables the wall. Use 3D preview… to see where it follows the height difference.</html>"),
                BorderLayout.SOUTH);
        options.add(footer, BorderLayout.SOUTH);
        if (JOptionPane.showConfirmDialog(panel, options, segment ? "Segment roadsides" : "Roadsides (from start to finish)",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            RoadDesign.Roadsides edited = new RoadDesign.Roadsides(new RoadDesign.Side(ls.value(), lw.value(), ld.value(), leftWall.value()),
                    new RoadDesign.Side(rs.value(), rw.value(), rd.value(), rightWall.value()));
            Road configured = road.withSlopes(blend.isSelected());
            if (segment) {
                List<Node> points = new ArrayList<>(road.nodes());
                Node node = road.nodeAt(point);
                points.set(point, new Node(node.x(), node.y(), node.elevation(), node.junction(),
                        road.styleAt(point).withRoadsides(edited), node.details()));
                replace(configured.withNodes(points));
            } else {
                var old = road.design();
                replace(configured.withDesign(new RoadDesign.Settings(edited, old.start(), old.finish(), old.radius())));
            }
        }
    }

    private record EntranceControls(JComboBox<RoadDesign.Priority> priority, JCheckBox crosswalk,
                                    List<JComboBox<RoadDesign.Direction>> directions) {
        RoadDesign.Entrance value() {
            return new RoadDesign.Entrance((RoadDesign.Priority) priority.getSelectedItem(), crosswalk.isSelected(),
                    directions.stream().map(picker -> (RoadDesign.Direction) picker.getSelectedItem()).toList());
        }
    }

    private EntranceControls entranceControls(JPanel panel, String label, RoadDesign.Entrance entrance, Road.Style style) {
        JPanel settings = new JPanel();
        settings.setLayout(new BoxLayout(settings, BoxLayout.Y_AXIS));
        settings.setBorder(BorderFactory.createTitledBorder(label));
        JComboBox<RoadDesign.Priority> priority = new JComboBox<>(RoadDesign.Priority.values());
        priority.setSelectedItem(entrance.priority());
        JCheckBox crossing = new JCheckBox("Pedestrian crossing", entrance.crosswalk());
        settings.add(setting("Priority", priority));
        settings.add(crossing);
        List<JComboBox<RoadDesign.Direction>> directions = new ArrayList<>();
        for (int lane = 0; lane < RoadDesign.incomingLanes(style); lane++) {
            JComboBox<RoadDesign.Direction> direction = new JComboBox<>(RoadDesign.Direction.values());
            direction.setSelectedItem(lane < entrance.directions().size() ? entrance.directions().get(lane) : RoadDesign.Direction.NONE);
            directions.add(direction);
            settings.add(setting("Lane " + (lane + 1) + " arrow", direction));
        }
        panel.add(settings);
        return new EntranceControls(priority, crossing, directions);
    }

    private void configureEntrance() {
        Road road = roads().get(selected);
        var old = road.design();
        JPanel ends = new JPanel(new GridLayout(1, 2, 6, 0));
        EntranceControls start = entranceControls(ends, "Start", old.start(), road.styleAt(0));
        EntranceControls finish = entranceControls(ends, "Finish", old.finish(), road.styleAt(road.segmentCount() - 1));
        JPanel options = new JPanel(new BorderLayout(0, 5));
        options.add(ends);
        options.add(new JLabel("Markings appear at ends linked to another road."), BorderLayout.SOUTH);
        if (JOptionPane.showConfirmDialog(panel, options, "Junction markings", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            replace(road.withDesign(new RoadDesign.Settings(old.roadsides(), start.value(), finish.value(), old.radius())));
        }
    }

    private void configureBends() {
        Road original = roads().get(selected);
        var old = original.design();
        JSpinner limit = new JSpinner(new SpinnerNumberModel(old.radius(), 0, 512, 1));
        JComboBox<String> preset = new JComboBox<>(new String[] {"Custom", "Street (12)", "Motorway (60)"});
        preset.addActionListener(e -> {
            if (preset.getSelectedIndex() > 0) {
                limit.setValue(preset.getSelectedIndex() == 1 ? 12 : 60);
            }
        });
        JPanel settings = new JPanel(new GridLayout(0, 1));
        settings.add(setting("Preset", preset));
        settings.add(setting("Minimum bend radius (blocks, 0 disables)", limit));
        Object[] actions = {"Set limit", "Suggest smoother route", "Cancel"};
        int answer = JOptionPane.showOptionDialog(panel, settings, "Bend radius", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, actions, actions[0]);
        if (answer != 0 && answer != 1) {
            return;
        }
        int radius = (Integer) limit.getValue();
        Road configured = original.withDesign(new RoadDesign.Settings(old.roadsides(), old.start(), old.finish(), radius));
        if (answer == 0) {
            replace(configured);
            return;
        }
        Road proposal = RoadDesign.soften(configured, radius);
        if (configured.equals(proposal)) {
            JOptionPane.showMessageDialog(panel, "No improved route found at this radius.");
            return;
        }
        List<Road> edited = new ArrayList<>(roads());
        edited.set(selected, proposal);
        preview = edited;
        previewPoint = point;
        bendComparison = original.path();
        getView().repaint();
        int remaining = RoadDesign.bends(proposal, radius).failingSegments();
        try {
            if (JOptionPane.showConfirmDialog(panel, remaining + " segment(s) still below the radius limit. Apply the preview?",
                    "Review bend correction", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
                replace(proposal);
            }
        } finally {
            preview = null;
            bendComparison = null;
            getView().repaint();
        }
    }

    private void showProfile() {
        if (selected < 0 || roads().get(selected).segmentCount() == 0) {
            return;
        }
        if (profileDialog != null) {
            profileDialog.toFront();
            return;
        }
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(panel), "Road elevation profile",
                Dialog.ModalityType.MODELESS);
        profileDialog = dialog;
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel contents = new JPanel(new BorderLayout());
        contents.add(liveProfile, BorderLayout.CENTER);
        contents.add(setting("Highlight grades above (%)", profileGradeLimit), BorderLayout.SOUTH);
        dialog.setContentPane(contents);
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                profileDialog = null;
                profileTimer.stop();
                steepSections.reset();
                getView().repaint();
            }
        });
        refreshProfile();
        dialog.pack();
        dialog.setLocationRelativeTo(panel);
        dialog.setVisible(true);
    }

    private void scheduleProfileUpdate() {
        if (profileDialog != null && !profileTimer.isRunning()) {
            profileTimer.setRepeats(false);
            profileTimer.start();
        }
    }

    private void refreshProfile() {
        if (profileDialog == null) {
            return;
        }
        List<Road> current = preview != null ? preview : roads();
        steepSections.reset();
        int limit = (Integer) profileGradeLimit.getValue();
        if (selected < 0 || selected >= current.size() || current.get(selected).segmentCount() == 0) {
            liveProfile.update(List.of(), false, null, false, limit);
        } else {
            Road road = current.get(selected);
            if (road.structures().ramp() != null) {
                road = RoadRamp.layout(current).roads().get(selected);
            }
            List<RoadGrade.Vertex> vertices = new RoadGrade(getDimension(), road).vertices();
            RoadStructures.Bridge bridge = road.structures().bridge();
            if (bridge != null) {
                vertices = vertices.stream().map(v -> new RoadGrade.Vertex(v.x(), v.y(), v.distance(),
                        v.terrain(), bridge.elevation())).toList();
            }
            boolean graded = road.graded() || bridge != null;
            for (int i = 1; i < vertices.size(); i++) {
                RoadGrade.Vertex v = vertices.get(i), previous = vertices.get(i - 1);
                if (v.gradeFrom(previous, graded) > limit) {
                    steepSections.moveTo(previous.x(), previous.y());
                    steepSections.lineTo(v.x(), v.y());
                }
            }
            liveProfile.update(vertices, graded, road.tunnel(), bridge != null, limit);
        }
        getView().repaint();
    }

    private record Snap(int road, int segment, RoadDetail.Projection projection, RoadDetail.Frame frame) {}

    private void connect(MouseEvent event) {
        Node clicked = position(event);
        List<Road> edited = new ArrayList<>(roads());
        Snap snap = snap(clicked, selected, false);
        if (snap == null || (selected >= 0 && edited.get(selected).loop())) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        Road other = edited.get(snap.road);
        if (!RoadStructures.isSurface(other)) {
            int x = (int) Math.floor(snap.frame.x()), y = (int) Math.floor(snap.frame.y());
            Node first = other.nodes().get(0), last = other.nodeAt(other.segmentCount());
            if ((first.x() != x || first.y() != y) && (last.x() != x || last.y() != y)) {
                Toolkit.getDefaultToolkit().beep();
                return;
            }
        }
        Road split = other.insertPoint(snap.segment, snap.projection.fraction());
        List<Node> target = new ArrayList<>(split.nodes());
        int index = snap.segment;
        int x = (int) Math.floor(snap.frame.x()), y = (int) Math.floor(snap.frame.y());
        if (split != other || target.get(index).x() != x || target.get(index).y() != y) {
            index = (index + 1) % target.size();
        }
        Node node = target.get(index);
        if (other.structures().bridge() != null) {
            node = new Node(node.x(), node.y(), other.structures().bridge().elevation(), node.junction(), node.style(), node.details());
        }
        UUID link = node.junction() != null ? node.junction() : UUID.randomUUID();
        target.set(index, new Node(x, y, node.elevation(), link, node.style(), node.details()));
        edited.set(snap.road, other.withNodes(target));
        Road current = selected >= 0 ? edited.get(selected) : null;
        List<Node> points = current == null ? new ArrayList<>() : new ArrayList<>(current.nodes());
        Node last = points.isEmpty() ? null : points.get(points.size() - 1);
        if (last != null && last.x() == x && last.y() == y) {
            points.set(points.size() - 1, new Node(x, y, node.elevation(), link, last.style(), last.details()));
        } else {
            points.add(new Node(x, y, node.elevation(), link, null));
        }
        int roadIndex = selected >= 0 ? selected : edited.size();
        if (current == null) {
            edited.add(styled(points, chosenStyle()));
        } else {
            edited.set(roadIndex, current.withNodes(points));
        }
        commit(edited, roadIndex, points.size() - 1);
    }

    private Snap snap(Node clicked, int excluded, boolean nearEdge) {
        return snap(clicked, excluded, nearEdge, false);
    }

    private Snap snap(Node clicked, int excluded, boolean nearEdge, boolean motorwayOnly) {
        double radius = Math.max(2, Math.min(20, Math.scalb(9.0, -getView().getZoom())));
        double best = Double.POSITIVE_INFINITY;
        Snap result = null;
        List<Road> roads = roads();
        for (int i = roads.size() - 1; i >= 0; i--) {
            if (i == excluded) {
                continue;
            }
            Road road = roads.get(i);
            if (motorwayOnly && road.motorway() == null) {
                continue;
            }
            for (int j = 0; j < road.segmentCount(); j++) {
                RoadDetail.Alignment alignment = new RoadDetail.Alignment(road.path(j, j + 1));
                RoadDetail.Projection projection = alignment.project(clicked.x() + 0.5, clicked.y() + 0.5);
                int width = road.styleAt(j).width();
                if (road.motorway() != null) {
                    width = width * 2 + road.motorway().medianWidth();
                }
                double tolerance = radius + (nearEdge ? width / 2.0 : 0);
                if (projection.distanceSquared() <= tolerance * tolerance && projection.distanceSquared() < best) {
                    best = projection.distanceSquared();
                    result = new Snap(i, j, projection, alignment.frame(projection.fraction()));
                }
            }
        }
        return result;
    }

    private void resetPlacementSize() {
        Object choice = mode.getSelectedItem();
        int initial = choice == ROUNDABOUT ? 12 : choice == RoadDetail.Kind.PARKING ? 4 : 6;
        int maximum = choice == ROUNDABOUT ? 96 : 16;
        detailSize.setModel(new SpinnerNumberModel(initial, choice == ROUNDABOUT ? 4 : 1, maximum, 1));
        detailSize.setEnabled(choice != EDIT_ROAD && choice != ATTACH_RAMP && choice != AUTO_ROUTE && choice != SWITCHBACKS && choice != AUTO_NETWORK && choice != RoadDetail.Kind.ARROW);
    }

    private void placeRoundabout(Node centre) {
        Road.Style style = chosenStyle();
        int radius = Math.max((Integer) detailSize.getValue(), (style.width() + 1) / 2 + 3);
        List<Road> edited = new ArrayList<>(roads());
        edited.add(Road.roundabout(centre.x(), centre.y(), radius, style, smooth.isSelected(), slopes.isSelected()));
        mode.setSelectedItem(EDIT_ROAD);
        commit(edited, edited.size() - 1, 0);
    }

    private void placeDetail(Node clicked, RoadDetail.Kind kind) {
        Snap snap = snap(clicked, -1, true);
        if (snap == null) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        List<Road> edited = new ArrayList<>(roads());
        Road road = edited.get(snap.road);
        if (road.motorway() != null
                || (!RoadStructures.isSurface(road) && (kind == RoadDetail.Kind.PARKING || kind == RoadDetail.Kind.ENTRANCE))) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        List<Node> points = new ArrayList<>(road.nodes());
        Node node = points.get(snap.segment);
        List<RoadDetail> details = new ArrayList<>(node.details());
        details.add(new RoadDetail(kind, snap.projection.fraction(), snap.projection.side(), (Integer) detailSize.getValue()));
        points.set(snap.segment, node.withDetails(details));
        edited.set(snap.road, road.withNodes(points));
        commit(edited, snap.road, snap.segment);
    }

    private void removeDetail(Node clicked) {
        List<Road> edited = new ArrayList<>(roads());
        double x = clicked.x() + 0.5, y = clicked.y() + 0.5;
        for (int i = edited.size() - 1; i >= 0; i--) {
            Road road = edited.get(i);
            List<Node> points = new ArrayList<>(road.nodes());
            for (int j = road.segmentCount() - 1; j >= 0; j--) {
                Node node = points.get(j);
                if (node.details().isEmpty()) {
                    continue;
                }
                RoadDetail.Alignment alignment = new RoadDetail.Alignment(road.path(j, j + 1));
                List<RoadDetail> details = new ArrayList<>(node.details());
                for (int k = details.size() - 1; k >= 0; k--) {
                    RoadDetail.Geometry geometry = details.get(k).geometry(alignment, road.styleAt(j));
                    if ((geometry.pavement() != null && geometry.pavement().contains(x, y))
                            || geometry.markings().intersects(x - 0.75, y - 0.75, 1.5, 1.5)) {
                        details.remove(k);
                        points.set(j, node.withDetails(details));
                        edited.set(i, road.withNodes(points));
                        commit(edited, i, j);
                        return;
                    }
                }
            }
        }
    }

    private Node position(MouseEvent event) {
        Point p = getView().viewToWorld(event.getPoint());
        return new Node(p.x, p.y);
    }

    private final MouseAdapter mouse = new MouseAdapter() {
        @Override public void mousePressed(MouseEvent e) {
            boolean left = SwingUtilities.isLeftMouseButton(e);
            if (getDimension() == null || (!left && !SwingUtilities.isRightMouseButton(e))) {
                return;
            }
            if (mode.getSelectedItem() == ATTACH_RAMP) {
                if (left) {
                    attachRamp(position(e));
                } else {
                    mode.setSelectedItem(EDIT_ROAD);
                }
                return;
            }
            if (mode.getSelectedItem() == AUTO_NETWORK) {
                networkEditor.press(position(e), left);
                return;
            }
            if (mode.getSelectedItem() == AUTO_ROUTE || mode.getSelectedItem() == SWITCHBACKS) {
                if (left) {
                    autoRoutePoint(position(e));
                } else {
                    clearAutomaticRoute();
                }
                return;
            }
            if (left && e.isControlDown() && e.isShiftDown() && mode.getSelectedItem() == EDIT_ROAD) {
                insertPoint(position(e));
                return;
            }
            if (left && (e.isControlDown() || e.isAltDown())) {
                connect(e);
                return;
            }
            if (mode.getSelectedItem() != EDIT_ROAD) {
                Node clicked = position(e);
                if (!left) {
                    removeDetail(clicked);
                } else if (mode.getSelectedItem() == ROUNDABOUT) {
                    placeRoundabout(clicked);
                } else if (mode.getSelectedItem() instanceof RoadDetail.Kind kind) {
                    placeDetail(clicked, kind);
                }
                return;
            }
            List<Road> roads = roads();
            if (left && e.isShiftDown()) {
                Node clicked = position(e);
                Snap ring = snap(clicked, -1, true);
                if (ring != null && roads.get(ring.road).loop()) {
                    select(ring.road, ring.segment);
                    dragging = ring.segment;
                    ringDragStart = clicked;
                    return;
                }
            }
            if (!e.isShiftDown()) {
                double best = 49;
                int roadIndex = -1, nodeIndex = -1;
                double half = Math.scalb(0.5, getView().getZoom());
                for (int i = roads.size() - 1; i >= 0; i--) {
                    List<Node> points = roads.get(i).nodes();
                    for (int j = 0; j < points.size(); j++) {
                        Node node = points.get(j);
                        Point p = getView().worldToView(node.x(), node.y());
                        double distance = e.getPoint().distanceSq(p.x + half, p.y + half);
                        if (distance < best) {
                            best = distance;
                            roadIndex = i;
                            nodeIndex = j;
                        }
                    }
                }
                if (roadIndex >= 0) {
                    select(roadIndex, nodeIndex);
                    if (left) {
                        dragging = nodeIndex;
                    } else {
                        List<Node> points = new ArrayList<>(roads.get(selected).nodes());
                        if (!roads.get(roadIndex).loop() || points.size() > 3) {
                            Road removedFrom = roads.get(roadIndex);
                            points.remove(nodeIndex);
                            Road edited = points.isEmpty() ? null : removedFrom.withNodes(points);
                            if (edited != null && edited.structures().ramp() != null && nodeIndex == points.size()) {
                                edited = edited.withStructures(new RoadStructures.Options(edited.structures().halfSteps(), null, null));
                            }
                            replace(edited);
                        }
                    }
                    return;
                }
            }
            if (left && (selected < 0 || (!roads.get(selected).loop() && roads.get(selected).structures().ramp() == null))) {
                List<Node> points = selected < 0 ? new ArrayList<>() : new ArrayList<>(roads.get(selected).nodes());
                Node node = position(e);
                if (points.isEmpty() || !points.get(points.size() - 1).equals(node)) {
                    points.add(node);
                    point = points.size() - 1;
                    replace(selected < 0 ? styled(points, chosenStyle()) : roads.get(selected).withNodes(points));
                }
            }
        }

        @Override public void mouseDragged(MouseEvent e) {
            if (mode.getSelectedItem() == AUTO_NETWORK) {
                networkEditor.drag(position(e));
                return;
            }
            if (dragging >= 0) {
                Road road = roads().get(selected);
                Node at = position(e);
                if (ringDragStart != null) {
                    preview = Road.replaceLinked(roads(), selected,
                            road.translate(at.x() - ringDragStart.x(), at.y() - ringDragStart.y()));
                } else {
                    Node handle = road.nodes().get(dragging);
                    preview = Road.slideRoundaboutEntrance(roads(), handle.junction(), at.x() + 0.5, at.y() + 0.5);
                    if (preview == null) {
                        List<Node> points = new ArrayList<>(road.nodes());
                        points.set(dragging, handle.at(at.x(), at.y()));
                        preview = Road.replaceLinked(roads(), selected, road.withNodes(points));
                    }
                    previewPoint = dragging;
                    if (road.loop() && handle.junction() != null) {
                        List<Node> updated = preview.get(selected).nodes();
                        for (int i = 0; i < updated.size(); i++) {
                            if (handle.junction().equals(updated.get(i).junction())) {
                                previewPoint = i;
                                break;
                            }
                        }
                    }
                }
                scheduleProfileUpdate();
                getView().repaint();
            }
        }

        @Override public void mouseReleased(MouseEvent e) {
            if (mode.getSelectedItem() == AUTO_NETWORK) {
                if (SwingUtilities.isLeftMouseButton(e)) {
                    networkEditor.release(position(e));
                }
                return;
            }
            if (dragging >= 0 && SwingUtilities.isLeftMouseButton(e)) {
                if (preview != null && !preview.equals(roads())) {
                    commit(preview, selected, ringDragStart == null ? previewPoint : dragging);
                } else {
                    interrupt();
                }
            }
        }
    };

    void paint(Graphics2D graphics, float scale) {
        List<Road> roads = roads();
        if (roads.isEmpty() && routeStart == null && !networkEditor.hasPreview()) {
            return;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            List<Road> drawn = preview != null ? preview : roads;
            RoadRamp.Layout layout = RoadRamp.layout(drawn);
            List<List<Road.Section>> sections = layout.sections();
            List<Area> crossings = layout.crossings();
            paintRoadsides(g, sections, layout.roads());
            for (int i = 0; i < sections.size(); i++) {
                if (drawn.get(i).tunnel() != null) {
                    paintTunnel(g, drawn.get(i), scale);
                } else {
                    paintSections(g, sections.get(i), crossings.get(i));
                }
            }
            for (int i = 0; i < drawn.size(); i++) {
                Road road = drawn.get(i);
                if (road.motorway() != null && road.motorway().barrier()) {
                    Area rail = new Area(RoadMotorway.barrierShape(road));
                    rail.subtract(crossings.get(i));
                    g.setColor(new Color(0xa6a7ae));
                    g.fill(rail);
                }
                if (road.tunnel() != null) {
                    continue;
                }
                if (road.structures().bridge() != null) {
                    paintSections(g, road.sections(), new Area());
                    g.setColor(new Color(0x9fe0ee));
                    g.setStroke(new BasicStroke(1.2f / scale));
                    road.sections().forEach(section -> g.draw(section.outer()));
                }
                List<RoadDetail.Geometry> details = layout.roads().get(i).detailGeometry();
                details.addAll(RoadDesign.markings(layout, i));
                for (RoadDetail.Geometry detail : details) {
                    if (road.structures().bridge() != null && detail.pavement() != null) {
                        continue;
                    }
                    if (detail.pavement() != null) {
                        g.setColor(terrainColour(detail.surface()));
                        g.fill(detail.pavement());
                    }
                    g.setColor(terrainColour(detail.markingTerrain()));
                    g.fill(detail.markings());
                }
            }
            if (isActive() && selected >= 0 && selected < drawn.size()) {
                Road road = drawn.get(selected);
                if (bendComparison != null) {
                    g.setColor(Color.WHITE);
                    g.setStroke(new BasicStroke(1.5f / scale, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
                            10, new float[] {5 / scale, 4 / scale}, 0));
                    g.draw(bendComparison);
                }
                if (road.design().radius() > 0) {
                    if (road != checkedBendRoad) {
                        checkedBendRoad = road;
                        bendWarnings = RoadDesign.bends(road, road.design().radius()).warnings();
                    }
                    g.setColor(new Color(0xeb76e2));
                    g.setStroke(new BasicStroke(3 / scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.draw(bendWarnings);
                }
            }
            if (isActive() && profileDialog != null) {
                g.setStroke(new BasicStroke(3 / scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(RoadProfile.STEEP_COLOUR);
                g.draw(steepSections);
            }
            if (isActive()) {
                g.setStroke(new BasicStroke(1.5f / scale));
                double radius = 5 / scale;
                for (int i = 0; i < roads.size(); i++) {
                    Road road = drawn.get(i);
                    for (int j = 0; j < road.nodes().size(); j++) {
                        Node node = road.nodes().get(j);
                        Shape handle = new Ellipse2D.Double(node.x() + 0.5 - radius, node.y() + 0.5 - radius, 2 * radius, 2 * radius);
                        g.setColor(i == selected && j == (preview != null && ringDragStart == null ? previewPoint : point) ? new Color(0xffbf47)
                                : node.junction() != null ? Color.CYAN : node.elevation() != null ? new Color(0xb9a1f0) : Color.WHITE);
                        g.fill(handle);
                        g.setColor(Color.BLACK);
                        g.draw(handle);
                    }
                }
            }
            if (switchbackPreview != null) {
                g.setStroke(new BasicStroke(3 / scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(new Color(0x61e3ba));
                g.draw(switchbackPreview.road().path());
                g.setStroke(new BasicStroke(2 / scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(new Color(0xff984d));
                g.draw(switchbackPreview.cut());
                g.setColor(new Color(0x55bfff));
                g.draw(switchbackPreview.fill());
            }
            if (!approachPreview.isEmpty()) {
                g.setStroke(new BasicStroke(2 / scale, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
                        10, new float[] {5 / scale, 4 / scale}, 0));
                g.setColor(new Color(0x66f5ce));
                for (Road approach : approachPreview) {
                    g.draw(approach.path());
                }
            }
            networkEditor.paint(g, scale);
            if (routeStart != null) {
                paintRouteAnchor(g, routeStart, scale, new Color(0x43f2be));
                if (routeFinish != null) {
                    paintRouteAnchor(g, routeFinish, scale, new Color(0xffbf47));
                }
            }
        } finally {
            g.dispose();
        }
    }

    private void paintRoadsides(Graphics2D g, List<List<Road.Section>> sections, List<Road> roads) {
        List<RoadDesign.Strip> strips = new ArrayList<>();
        List<RoadDesign.WallRun> walls = new ArrayList<>();
        for (int i = 0; i < sections.size(); i++) {
            if (RoadDesign.supportsWalls(roads.get(i))) {
                strips.addAll(RoadDesign.strips(sections.get(i)));
                walls.addAll(RoadDesign.walls(sections.get(i)));
            }
        }
        if (strips.isEmpty() && walls.isEmpty()) {
            return;
        }
        Area occupied = new Area();
        for (List<Road.Section> route : sections) {
            for (Road.Section section : route) {
                occupied.add(new Area(section.outer()));
            }
        }
        for (RoadDesign.Strip strip : strips) {
            Area shape = new Area(strip.shape());
            shape.subtract(occupied);
            g.setColor(terrainColour(strip.band().terrain()));
            g.fill(shape);
            occupied.add(shape);
        }
        if (!walls.isEmpty()) {
            for (Road road : roads) {
                if (RoadStructures.isSurface(road)) {
                    for (RoadDetail.Geometry detail : road.detailGeometry()) {
                        if (detail.pavement() != null) {
                            occupied.add(new Area(detail.pavement()));
                        }
                    }
                }
            }
            for (RoadDesign.WallRun wall : walls) {
                Area shape = new Area(wall.shape());
                shape.subtract(occupied);
                g.setColor(terrainColour(wall.wall().terrain()));
                g.fill(shape);
                occupied.add(shape);
            }
        }
    }

    private void paintSections(Graphics2D g, List<Road.Section> sections, Area overlap) {
        for (Road.Section section : sections) {
            Area surface = new Area(section.inner());
            Area crossing = new Area(section.outer());
            crossing.intersect(overlap);
            surface.add(crossing);
            if (section.style().edge() != null && section.outer() != section.inner()) {
                g.setColor(terrainColour(section.style().edge()));
                g.fill(section.outer());
            }
            g.setColor(terrainColour(section.style().surface()));
            g.fill(surface);
            if (section.median() != null) {
                Area median = new Area(section.median());
                median.subtract(crossing);
                g.setColor(terrainColour(section.medianTerrain()));
                g.fill(median);
            }
            if (section.centre() != null) {
                Area stripes = new Area(section.centre());
                stripes.intersect(new Area(section.inner()));
                stripes.subtract(crossing);
                g.setColor(terrainColour(section.style().markingTerrain()));
                g.fill(stripes);
            }
        }
    }

    private static void paintRouteAnchor(Graphics2D g, Node node, float scale, Color colour) {
        double radius = 6 / scale;
        Shape shape = new Ellipse2D.Double(node.x() + 0.5 - radius, node.y() + 0.5 - radius, 2 * radius, 2 * radius);
        g.setColor(colour);
        g.fill(shape);
        g.setColor(Color.BLACK);
        g.setStroke(new BasicStroke(1.5f / scale));
        g.draw(shape);
    }

    private static void paintTunnel(Graphics2D graphics, Road road, float scale) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setColor(new Color(0x706057ac, true));
            road.sections().forEach(section -> g.fill(section.outer()));
            g.setColor(new Color(0xe4ddff));
            g.setStroke(new BasicStroke(1.5f / scale, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
                    10, new float[] {5 / scale, 4 / scale}, 0));
            g.draw(road.path());
            g.setStroke(new BasicStroke(2 / scale));
            int last = road.segmentCount() - 1;
            paintPortal(g, new RoadDetail.Alignment(road.path(0, 1)).frame(0), road.styleAt(0).width());
            paintPortal(g, new RoadDetail.Alignment(road.path(last, last + 1)).frame(1), road.styleAt(last).width());
        } finally {
            g.dispose();
        }
    }

    private static void paintPortal(Graphics2D g, RoadDetail.Frame frame, int width) {
        double half = width / 2.0 + 1;
        g.draw(new java.awt.geom.Line2D.Double(frame.x() - frame.dy() * half, frame.y() + frame.dx() * half,
                frame.x() + frame.dy() * half, frame.y() - frame.dx() * half));
    }

    private Color terrainColour(Terrain terrain) {
        return switch (terrain) {
            case GRAVEL -> new Color(0x9a908d);
            case GRASS_PATH -> new Color(0xb3945c);
            case SANDSTONE -> new Color(0xdac99b);
            case ANDESITE -> new Color(0x8c8e8d);
            case DIORITE -> new Color(0xe4e3df);
            case GREY_STAINED_CLAY -> new Color(0x403a37);
            case COBBLESTONE -> new Color(0x686b70);
            default -> terrain.isConfigured() && getDimension() != null
                    ? new Color(terrain.getColour(0, 0, 0, 64, 64, getDimension().getWorld().getPlatform(), view.getColourScheme()))
                    : new Color(0x686b70);
        };
    }

    private final WorldPainter view;
    private final RoadNetworkEditor networkEditor;

    private static final String NO_EDGE = "None";

    private static final String EDIT_ROAD = "Edit road";
    private static final String ATTACH_RAMP = "Attach ramp";
    private static final String AUTO_NETWORK = "Auto network";
    private static final String SWITCHBACKS = "Switchbacks";
    private static final String AUTO_ROUTE = "Auto route";
    private static final String ROUNDABOUT = "Roundabout";

    private final JComboBox<Object> mode = new JComboBox<>(new Object[] {
            EDIT_ROAD, AUTO_ROUTE, AUTO_NETWORK, SWITCHBACKS, ATTACH_RAMP, RoadDetail.Kind.CROSSWALK, RoadDetail.Kind.STOP, RoadDetail.Kind.ARROW,
            RoadDetail.Kind.PARKING, RoadDetail.Kind.ENTRANCE, ROUNDABOUT
    });
    private final JLabel routeStatus = new JLabel("Click the start point");
    private Node routeStart, routeFinish;
    private SwingWorker<?, Void> routeWorker;
    private RoadSwitchbacks.Options switchbackOptions = new RoadSwitchbacks.Options(10, 12, 160);
    private RoadSwitchbacks.Result switchbackPreview;
    private int preferredGrade = 15;
    private boolean avoidLongStraights = true;
    private final JSpinner detailSize = new JSpinner();

    private final JPanel panel = new JPanel();
    private final JSpinner width = new JSpinner(new SpinnerNumberModel(5, 1, 64, 1));
    private final JSpinner lanes = new JSpinner(new SpinnerNumberModel(1, 1, 8, 1));
    private final JComboBox<Terrain> surface = new JComboBox<>();
    private final JComboBox<Terrain> markingTerrain = new JComboBox<>();
    private final JSpinner edgeWidth = new JSpinner(new SpinnerNumberModel(1, 1, 8, 1));
    private final JComboBox<Object> edge = new JComboBox<>(new Object[] {
            NO_EDGE, Terrain.ANDESITE, Terrain.DIORITE, Terrain.GRAVEL, Terrain.COBBLESTONE, Terrain.SANDSTONE
    });
    private final JCheckBox markings = new JCheckBox("Dashed lane separators");
    private final JCheckBox smooth = new JCheckBox("Smooth roadbed");
    private final JCheckBox curved = new JCheckBox("Curved");
    private final JButton remove = new JButton("Delete");
    private final JCheckBox segmentOnly = new JCheckBox("Selected segment only");
    private final JCheckBox slopes = new JCheckBox("Blend roadside slopes");
    private final JButton elevation = new JButton("Point Y…");
    private final JButton profile = new JButton("Profile…");
    private final JButton roadsidesButton = new JButton("Roadsides…");
    private final JButton entranceButton = new JButton("Junction…");
    private final JButton bendsButton = new JButton("Bends…");
    private Shape bendComparison, bendWarnings;
    private Road checkedBendRoad;
    private final RoadProfile liveProfile = new RoadProfile();
    private final JSpinner profileGradeLimit = new JSpinner(new SpinnerNumberModel(10, 1, 100, 1));
    private final Timer profileTimer = new Timer(70, e -> refreshProfile());
    private final Path2D steepSections = new Path2D.Double();
    private JDialog profileDialog;
    private int selected = -1, dragging = -1, point = -1;
    private final JButton motorwayButton = new JButton("Motorway…");
    private RoadMotorway.Options draftMotorway;
    private final JButton approachesButton = new JButton("Auto approaches…");
    private final JButton inspectionButton = new JButton("3D preview…");
    private SwingWorker<List<RoadApproaches.Approach>, Void> approachWorker;
    private List<Road> approachPreview = List.of();
    private final JButton bridgeButton = new JButton("Bridge…");
    private final JButton rampButton = new JButton("Ramp…");
    private final JCheckBox halfSteps = new JCheckBox("Half-block steps");
    private boolean rampEntry = true;
    private int rampLength = 24;
    private final JButton tunnelButton = new JButton("Tunnel…");
    private final JButton radiusButton = new JButton("Roundabout radius…");
    private Node ringDragStart;
    private List<Road> preview;
    private int previewPoint;
    private boolean updating;
}
